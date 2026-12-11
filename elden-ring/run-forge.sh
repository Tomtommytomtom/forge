#!/bin/bash
# Builds (if needed) and starts the Forge desktop dev build from this checkout.
# Usage: ./run-forge.sh [--rebuild] [forge args, e.g. sim -d deck1.dck deck2.dck -n 1]
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$HERE")"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21 2>/dev/null || /usr/libexec/java_home -v 17)}"
DESKTOP="$ROOT/forge-gui-desktop"
CP_FILE="$DESKTOP/target/dev-classpath.txt"

cd "$ROOT"
REBUILD=0
if [ "${1:-}" = "--rebuild" ]; then REBUILD=1; shift; fi
if [ "$REBUILD" = 1 ] || [ ! -d "$DESKTOP/target/classes" ]; then
  # launch4j (Windows .exe wrapper) cannot run on Apple Silicon, so stop at "compile".
  mvn -B -q -DskipTests -Dcheckstyle.skip install -pl forge-gui -am
  # -am: the parent pom uses ${revision}, so the desktop module only resolves inside the reactor
  mvn -B -q -DskipTests -Dcheckstyle.skip compile -pl forge-gui-desktop -am
  rm -f "$CP_FILE"
fi
if [ ! -f "$CP_FILE" ]; then
  mvn -B -q dependency:build-classpath -Dmdep.outputFile="$CP_FILE" -pl forge-gui-desktop -am
fi

"$HERE/install.sh"

cd "$DESKTOP"
exec "$JAVA_HOME/bin/java" -Xms768m -XX:+UseParallelGC \
  --add-opens java.base/java.util=ALL-UNNAMED --add-opens java.base/java.lang=ALL-UNNAMED \
  --add-opens java.base/java.lang.reflect=ALL-UNNAMED --add-opens java.base/java.text=ALL-UNNAMED \
  --add-opens java.desktop/java.awt.font=ALL-UNNAMED --add-opens java.base/jdk.internal.misc=ALL-UNNAMED \
  --add-opens java.base/sun.nio.ch=ALL-UNNAMED --add-opens java.base/java.nio=ALL-UNNAMED \
  --add-opens java.base/java.math=ALL-UNNAMED --add-opens java.base/java.util.concurrent=ALL-UNNAMED \
  --add-opens java.desktop/java.awt=ALL-UNNAMED --add-opens java.base/java.net=ALL-UNNAMED \
  --add-opens java.desktop/javax.swing=ALL-UNNAMED --add-opens java.desktop/java.beans=ALL-UNNAMED \
  --add-opens java.desktop/javax.swing.border=ALL-UNNAMED -Dio.netty.tryReflectionSetAccessible=true \
  -cp "$DESKTOP/target/classes:$(cat "$CP_FILE")" forge.view.Main "$@"
