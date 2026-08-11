package org.scip_code.scip_java.buildtools

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.scip_code.scip_java.Embedded
import org.scip_code.scip_java.commands.IndexCommand

class GradleBuildTool(index: IndexCommand) : BuildTool("Gradle", index) {

    override fun usedInCurrentDirectory(): Boolean {
        val gradleFiles = listOf("settings.gradle", "gradlew", "build.gradle", "build.gradle.kts")
        return gradleFiles.any { name -> Files.isRegularFile(index.workingDirectory.resolve(name)) }
    }

    override fun generateScip(): Int {
        val gradleResult = runBuild()
        if (gradleResult.exitCode == 0) {
            val missing = reportMissingScipOutput()
            if (missing != 0) return missing
        }
        return generateScipFromTargetroot(gradleResult, targetroot(), index)
    }

    /**
     * Diagnose the case where Gradle finished successfully but our SCIP compiler plugin never
     * produced any `.scip` shards, surfacing a clear error pointing at the two known causes.
     * Returns a non-zero exit code when it reports the error so the failure propagates as a return
     * value.
     */
    private fun reportMissingScipOutput(): Int {
        if (containsFileWithSuffix(targetroot(), ".scip")) return 0
        if (!containsFileWithSuffix(index.workingDirectory, ".class")) {
            // Project produced no compiled JVM output — nothing to index, stay quiet.
            return 0
        }
        index.app.reporter.error(
            """scip-java: Gradle finished successfully but produced no SCIP shards in ${targetroot()}.

This means our SCIP compiler plugin was not attached to one or more JavaCompile tasks. Two known causes:

  1. The 'compileOnly' configuration was already resolved before our init script ran.
     Check the Gradle output above for warnings of the form:
       "scip-java: failed to attach SCIP compiler plugin to project '<name>'"
     Workaround: apply the SCIP plugin earlier (e.g. via a settings plugin),
     or restructure the build so that 'compileOnly' is not resolved at evaluation time.

  2. Another Gradle plugin is replacing the compiler arguments we add (rather than appending).
     Verify with:  ./gradlew compileJava --info | grep -- '-Xplugin:scip'
     If '-Xplugin:scip' is missing from the printed javac command, another plugin
     is overwriting JavaCompile.options.compilerArgs.
"""
        )
        return 1
    }

    private fun containsFileWithSuffix(root: Path, suffix: String): Boolean {
        if (!Files.isDirectory(root)) return false
        return try {
            Files.find(
                    root,
                    Integer.MAX_VALUE,
                    { p, attrs -> attrs.isRegularFile && p.fileName.toString().endsWith(suffix) },
                )
                .use { stream -> stream.findFirst().isPresent }
        } catch (_: Exception) {
            false
        }
    }

    fun targetroot(): Path = index.finalTargetroot(defaultTargetroot)

    private val defaultTargetroot: Path = Paths.get("build", "scip-targetroot")

    private fun runBuild(): ProcessResult {
        val gradleCommand = resolveGradleCommand()
        return TemporaryFiles.withDirectory(index) { tmp -> runCompileCommand(tmp, gradleCommand) }
    }

    /**
     * Resolves the Gradle executable, preferring the platform-appropriate wrapper.
     *
     * WINDOWS FIX, mirroring MavenBuildTool.resolveMavenScript(). `gradlew` is the POSIX shell
     * script; Windows needs `gradlew.bat`. `Files.isExecutable()` returns true for a text file on
     * NTFS, so the old guard did not divert to the fallback.
     *
     * POSIX behaviour is unchanged: `gradlew` (regular AND executable) then `gradle`.
     */
    private fun resolveGradleCommand(): String {
        val wrapperBat = index.workingDirectory.resolve("gradlew.bat")
        val wrapper = index.workingDirectory.resolve("gradlew")
        return when {
            isWindows && Files.isRegularFile(wrapperBat) -> wrapperBat.toString()
            Files.isRegularFile(wrapper) && Files.isExecutable(wrapper) -> wrapper.toString()
            isWindows -> "gradle.bat"
            else -> "gradle"
        }
    }

    private fun runCompileCommand(tmp: Path, gradleCommand: String): ProcessResult {
        val script = initScript(tmp).toString()
        val cmd = mutableListOf<String>()
        cmd += gradleCommand
        cmd += "--no-daemon"
        cmd += "--init-script"
        cmd += script
        cmd += "-Pkotlin.compiler.execution.strategy=in-process"
        cmd += "-Dscip.targetroot=${targetroot()}"
        cmd += index.finalBuildCommand(listOf("clean", "scipPrintDependencies", "scipCompileAll"))

        targetroot().toFile().deleteRecursively()
        val result = index.app.runProcess(cmd, env = mapOf("TERM" to "dumb"))
        return Embedded.reportUnexpectedJavacErrors(index.app.reporter, tmp) ?: result
    }

    private fun initScript(tmp: Path): Path {
        val pluginpath = Embedded.scipJar(tmp)
        val gradlePluginPath = Embedded.gradlePluginJar(tmp)
        val scipKotlincPath = Embedded.scipKotlincJar(tmp)
        val dependenciesPath = targetroot().resolve("dependencies.txt")
        Files.deleteIfExists(dependenciesPath)

        // WINDOWS FIX — every path below is interpolated into a GROOVY double-quoted string, where
        // a backslash starts an escape sequence. A Windows temp path such as
        // C:\Users\me\AppData\Local\Temp\scip-java-…\gradle-plugin.jar contains `\U` and `\A`,
        // neither of which is a valid Groovy escape, so the generated init script fails to parse:
        //
        //     init-script.gradle: 3: Unexpected character: '"' @ line 3, column 26.
        //
        // and the build never starts. Worse than the hard error: a path segment beginning with
        // b/n/t/f/r (e.g. \build, \net, \temp) IS a valid escape and would silently corrupt the
        // path instead of failing.
        //
        // ALL FIVE interpolations need this, not just the one that reports the error — the parse
        // aborts at the first, so fixing only that surfaces the next. Groovy accepts forward
        // slashes in paths on Windows, so normalising is sufficient and needs no escaping logic.
        // On POSIX toGroovyPath() is an identity transform.
        val script =
            """
             initscript {
                 dependencies{
                     classpath(files("${gradlePluginPath.toGroovyPath()}"))
                 }
             }

             import org.scip_code.scip_java.gradle.ScipGradlePlugin

             allprojects {
               project.ext["scipTarget"] = "${targetroot().toGroovyPath()}"
               project.ext["javacPluginJar"] = "${pluginpath.toGroovyPath()}"
               project.ext["dependenciesOut"] = "${dependenciesPath.toGroovyPath()}"
               project.ext["scipKotlincJar"] = "${scipKotlincPath.toGroovyPath()}"
               apply plugin: ScipGradlePlugin
             }
            """
                .trimIndent()

        val out = tmp.resolve("init-script.gradle")
        Files.write(out, script.toByteArray(StandardCharsets.UTF_8))
        return out
    }
}

/**
 * Renders a path for safe interpolation into a Groovy double-quoted string.
 *
 * Groovy treats `\` as an escape character, so a raw Windows path either fails to parse (`\U`,
 * `\A` — invalid escapes) or is silently corrupted (`\b`, `\n`, `\t` — valid escapes that consume
 * the following character). Gradle accepts forward slashes in paths on Windows, so normalising the
 * separator sidesteps escaping entirely.
 *
 * Identity transform on POSIX, where paths contain no backslashes.
 */
private fun Path.toGroovyPath(): String = toString().replace('\\', '/')
