package org.scip_code.scip_java.buildtools

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.scip_code.scip_java.Embedded
import org.scip_code.scip_java.commands.IndexCommand

class MavenBuildTool(index: IndexCommand) : BuildTool("Maven", index) {

    override fun usedInCurrentDirectory(): Boolean =
        Files.isRegularFile(index.workingDirectory.resolve("pom.xml"))

    override fun generateScip(): Int {
        val result = runBuild()
        return generateScipFromTargetroot(result, index.finalTargetroot(defaultTargetroot), index)
    }

    private val defaultTargetroot: Path = Paths.get("target", "scip-targetroot")

    /**
     * Resolves the Maven executable, preferring the platform-appropriate wrapper.
     *
     * WINDOWS FIX. The previous implementation probed only for a file named `mvnw`, which on
     * Windows is the POSIX shell script — it has no PE header, so `ProcessBuilder.start()` fails
     * with `CreateProcess error=193, %1 is not a valid Win32 application` and `scip-java index`
     * cannot run at all on any Maven-wrapper project.
     *
     * Two subtleties that made the old code look correct:
     *  - `Files.isExecutable(mvnw)` returns TRUE on Windows for a plain text file (NTFS has no
     *    execute bit and the JDK reports read access), so the guard did not divert to the `mvn`
     *    fallback.
     *  - the fallback is only reached when `mvnw` is ABSENT, but a standard wrapper checkout
     *    always contains it — so Windows took the broken branch precisely when a wrapper existed.
     *
     * A bare `mvn` on Windows PATH is typically `mvn.cmd`, so the non-wrapper fallback is
     * platform-aware too. POSIX behaviour is unchanged: `mvnw` (when regular AND executable) then
     * `mvn`.
     */
    private fun resolveMavenScript(): String {
        val mvnwCmd = index.workingDirectory.resolve("mvnw.cmd")
        val mvnw = index.workingDirectory.resolve("mvnw")
        return when {
            isWindows && Files.isRegularFile(mvnwCmd) -> mvnwCmd.toString()
            Files.isRegularFile(mvnw) && Files.isExecutable(mvnw) -> mvnw.toString()
            isWindows -> "mvn.cmd"
            else -> "mvn"
        }
    }

    private fun runBuild(): ProcessResult =
        TemporaryFiles.withDirectory(index) { tmp ->
            val mavenScript = resolveMavenScript()
            val javac =
                Embedded.customJavac(
                    index.workingDirectory,
                    index.finalTargetroot(defaultTargetroot),
                    tmp,
                )
            val command = mutableListOf<String>()
            command += mavenScript
            command += "-Dmaven.compiler.useIncrementalCompilation=false"
            // NOTE(olafur): the square/javapoet repo sets compilerId to
            // 'javac-with-javac', which appears to override the
            // '-Dmaven.compiler.executable' setting. Forcing the compilerId to
            // 'javac' fixes the issue for this repo.
            command += "-Dmaven.compiler.compilerId=javac"
            command += "-Dmaven.compiler.executable=${javac.executable}"
            command += "-Dmaven.compiler.fork=true"
            command +=
                index.finalBuildCommand(
                    listOf(
                        "--batch-mode",
                        "clean",
                        // Default to the "verify" command, as recommended by the official docs
                        // https://maven.apache.org/guides/introduction/introduction-to-the-lifecycle.html#usual-command-line-calls
                        "verify",
                        "-DskipTests",
                    )
                )

            val exit = index.app.runProcess(command, env = javac.environment)
            Embedded.reportUnexpectedJavacErrors(index.app.reporter, tmp) ?: exit
        }
}
