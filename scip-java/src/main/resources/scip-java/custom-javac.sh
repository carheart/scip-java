#!/usr/bin/env bash
set -eu

# VERSION PROBE PASSTHROUGH (Windows live test 2026-08-11; the same gap exists here).
#
# maven-compiler-plugin runs the configured compiler executable with `-version` BEFORE any
# compilation. That probe reaches this script with none of the SCIP_* variables set, so the
# `:?` guards below abort it — and maven reports "Could not retrieve version from …", failing
# the build before a single file is compiled.
#
# A version probe is not a compilation: forward it to the real javac and exit. This must come
# BEFORE the guards, because the probe legitimately runs without them.
#
# Kept in sync with custom-javac.bat. Not Windows-specific — maven probes the same way on every
# platform; it surfaced on Windows only because that is where the Maven path was first exercised.
for arg in "$@"; do
  case "$arg" in
    -version|--version|-fullversion)
      exec javac "$@"
      ;;
  esac
done

: "${SCIP_ERRORPATH:?}"
: "${SCIP_JAVAC_LAUNCHER_JVM_OPTIONS:?}"
: "${SCIP_JAVAC_OPTIONS_PREFIX:?}"
: "${SCIP_OLD_JAVAC_OPTS:?}"
: "${SCIP_PLUGINPATH:?}"
: "${SCIP_SOURCEROOT:?}"
: "${SCIP_TARGETROOT:?}"

LAUNCHER_ARGS=()
JAVAC_JVM_OPTIONS=()
while IFS= read -r option; do
  if [[ -n "$option" ]]; then
    JAVAC_JVM_OPTIONS+=("$option")
  fi
done <<< "$SCIP_JAVAC_LAUNCHER_JVM_OPTIONS"
NEW_JAVAC_OPTS="$SCIP_JAVAC_OPTIONS_PREFIX-$RANDOM"

for arg in "$@"; do
  if [[ $arg == -J* ]]; then
    LAUNCHER_ARGS+=("$arg")
  fi
done

java \
  "-Dscip.errorpath=$SCIP_ERRORPATH" \
  "-Dscip.pluginpath=$SCIP_PLUGINPATH" \
  "-Dscip.sourceroot=$SCIP_SOURCEROOT" \
  "-Dscip.targetroot=$SCIP_TARGETROOT" \
  -Dscip.output="$NEW_JAVAC_OPTS" \
  "-Dscip.old-output=$SCIP_OLD_JAVAC_OPTS" \
  -classpath "$SCIP_PLUGINPATH" \
  org.scip_code.scip_java.javac.InjectScipOptions \
  "$@"

javac "${JAVAC_JVM_OPTIONS[@]}" "@$NEW_JAVAC_OPTS" "${LAUNCHER_ARGS[@]}"
