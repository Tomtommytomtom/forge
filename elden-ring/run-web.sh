#!/bin/bash
# Builds (if needed) and starts the Forge web UI (forge-gui-web) from this checkout, with the ELR content installed.
# Usage: ./run-web.sh [--rebuild] [java options, e.g. -Dforge.web.port=36744]
# The server prints a link with a token; open it in the browser. It shares the Forge user folder with desktop Forge.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$HERE")"
if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/libexec/java_home ]; then
  export JAVA_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null || /usr/libexec/java_home -v 17)"
fi
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
TARGET="$ROOT/forge-gui-web/target"

cd "$ROOT"
REBUILD=0
if [ "${1:-}" = "--rebuild" ]; then REBUILD=1; shift; fi
find_jar() { ls "$TARGET"/forge-gui-web-*-jar-with-dependencies.jar 2>/dev/null | head -1; }
if [ "$REBUILD" = 1 ] || [ -z "$(find_jar)" ]; then
  # -Pweb: the default build leaves the web module out. Maven downloads its own Node for the browser client.
  # launch4j (Windows .exe wrapper) cannot run on Apple Silicon, so it is skipped.
  mvn -B -q -Pweb -DskipTests -Dcheckstyle.skip -DskipLaunch4j install -pl forge-gui-web -am
fi

"$HERE/install.sh"

# The jar looks for Forge's res folder in the folders above where it runs.
cd "$TARGET"
exec "$JAVA" -Xms768m -XX:+UseParallelGC "$@" -jar "$(find_jar)"
