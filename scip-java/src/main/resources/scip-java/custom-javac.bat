@echo off
setlocal enabledelayedexpansion
rem Windows port of custom-javac.sh. Maven/Gradle invoke this as the compiler executable
rem (-Dmaven.compiler.executable), so it must accept javac's argv and forward it unchanged.
rem
rem Behaviour mirrors the bash version exactly:
rem   1. split SCIP_JAVAC_LAUNCHER_JVM_OPTIONS (newline-separated) into JAVAC_JVM_OPTIONS
rem   2. collect any -J* argument into LAUNCHER_ARGS
rem   3. run InjectScipOptions to write an augmented javac argfile
rem   4. run the real javac with that argfile
rem
rem cmd.exe has no arrays, so the two option lists are accumulated as space-joined strings. That
rem is safe here because both hold JVM flags (-Xmx…, -J…), which never contain spaces; the paths
rem that DO contain spaces are passed as quoted -D properties instead.

rem VERSION PROBE PASSTHROUGH (Windows live test, 2026-08-11).
rem
rem maven-compiler-plugin runs the configured compiler executable with `-version` BEFORE any
rem compilation, to record the compiler version. This shim used to fall straight through to the
rem SCIP injection pipeline for that call, which needs the SCIP_* variables the plugin has not
rem set yet — so the probe died and took the whole Maven build with it:
rem
rem   Failed to execute goal maven-compiler-plugin:3.15.0:compile (default-compile):
rem   Fatal error compiling: Could not retrieve version from ...\bin\javac.bat.
rem   Exit code 255, Output: , Error: The syntax of the command is incorrect.
rem
rem A version probe is not a compilation: forward it to the real javac and exit. This must come
rem BEFORE the SCIP_* guards below, because the probe legitimately runs without them set.
rem
rem -version and --version are both matched: javac accepts either, and which one the plugin uses
rem depends on its version. The whole argv is forwarded rather than just the flag, so a probe
rem carrying extra arguments still behaves exactly like a bare javac.
for %%A in (%*) do (
  if /I "%%~A"=="-version" ( javac %* & exit /b !ERRORLEVEL! )
  if /I "%%~A"=="--version" ( javac %* & exit /b !ERRORLEVEL! )
  if /I "%%~A"=="-fullversion" ( javac %* & exit /b !ERRORLEVEL! )
)

if "%SCIP_ERRORPATH%"=="" ( echo custom-javac: SCIP_ERRORPATH is unset & exit /b 1 )
if "%SCIP_JAVAC_OPTIONS_PREFIX%"=="" ( echo custom-javac: SCIP_JAVAC_OPTIONS_PREFIX is unset & exit /b 1 )
if "%SCIP_OLD_JAVAC_OPTS%"=="" ( echo custom-javac: SCIP_OLD_JAVAC_OPTS is unset & exit /b 1 )
if "%SCIP_PLUGINPATH%"=="" ( echo custom-javac: SCIP_PLUGINPATH is unset & exit /b 1 )
if "%SCIP_SOURCEROOT%"=="" ( echo custom-javac: SCIP_SOURCEROOT is unset & exit /b 1 )
if "%SCIP_TARGETROOT%"=="" ( echo custom-javac: SCIP_TARGETROOT is unset & exit /b 1 )

rem The bash version uses $RANDOM for a unique argfile per invocation; %RANDOM% is the cmd.exe
rem equivalent. Concurrent javac invocations must not share an argfile.
set "NEW_JAVAC_OPTS=%SCIP_JAVAC_OPTIONS_PREFIX%-%RANDOM%"

rem Split the newline-separated launcher JVM options. Environment variables cannot hold real
rem newlines in cmd.exe, so the Kotlin side joins them with the platform separator; iterate
rem whatever arrived, tolerating an empty value.
set "JAVAC_JVM_OPTIONS="
if not "%SCIP_JAVAC_LAUNCHER_JVM_OPTIONS%"=="" (
  for %%O in (%SCIP_JAVAC_LAUNCHER_JVM_OPTIONS%) do (
    if not "%%~O"=="" set "JAVAC_JVM_OPTIONS=!JAVAC_JVM_OPTIONS! %%~O"
  )
)

rem Collect -J* arguments for the second javac call, exactly as the bash loop does.
set "LAUNCHER_ARGS="
for %%A in (%*) do (
  set "ARG=%%~A"
  if "!ARG:~0,2!"=="-J" set "LAUNCHER_ARGS=!LAUNCHER_ARGS! %%A"
)

java ^
  "-Dscip.errorpath=%SCIP_ERRORPATH%" ^
  "-Dscip.pluginpath=%SCIP_PLUGINPATH%" ^
  "-Dscip.sourceroot=%SCIP_SOURCEROOT%" ^
  "-Dscip.targetroot=%SCIP_TARGETROOT%" ^
  "-Dscip.output=%NEW_JAVAC_OPTS%" ^
  "-Dscip.old-output=%SCIP_OLD_JAVAC_OPTS%" ^
  -classpath "%SCIP_PLUGINPATH%" ^
  org.scip_code.scip_java.javac.InjectScipOptions ^
  %*
if errorlevel 1 exit /b %ERRORLEVEL%

javac %JAVAC_JVM_OPTIONS% "@%NEW_JAVAC_OPTS%" %LAUNCHER_ARGS%
exit /b %ERRORLEVEL%
