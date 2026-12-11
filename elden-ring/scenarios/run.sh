#!/bin/bash
# Compiles and runs the scenario checks against the dev build (run ../run-forge.sh once before, it builds Forge).
# Usage: ./run.sh [scenario ...]
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$(dirname "$HERE")")"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 17)}"
DESKTOP="$ROOT/forge-gui-desktop"
[ -d "$DESKTOP/target/test-classes/forge/ai" ] || (cd "$ROOT" && mvn -B -q -DskipTests -Dcheckstyle.skip test-compile -pl forge-gui-desktop)
CP="$DESKTOP/target/test-classes:$DESKTOP/target/classes:$(cat "$DESKTOP/target/dev-classpath.txt")"
OUT="$HERE/out"
mkdir -p "$OUT"
"$JAVA_HOME/bin/javac" -nowarn -cp "$CP" -d "$OUT" "$HERE/ElrScenarios.java"
"$(dirname "$HERE")/install.sh" > /dev/null
cd "$DESKTOP"
exec "$JAVA_HOME/bin/java" -Xms768m -XX:+UseParallelGC -Djava.awt.headless=true \
  --add-opens java.base/java.util=ALL-UNNAMED --add-opens java.base/java.lang=ALL-UNNAMED \
  --add-opens java.base/java.lang.reflect=ALL-UNNAMED --add-opens java.base/java.text=ALL-UNNAMED \
  --add-opens java.desktop/java.awt.font=ALL-UNNAMED --add-opens java.base/jdk.internal.misc=ALL-UNNAMED \
  --add-opens java.base/sun.nio.ch=ALL-UNNAMED --add-opens java.base/java.nio=ALL-UNNAMED \
  --add-opens java.base/java.math=ALL-UNNAMED --add-opens java.base/java.util.concurrent=ALL-UNNAMED \
  --add-opens java.desktop/java.awt=ALL-UNNAMED --add-opens java.base/java.net=ALL-UNNAMED \
  --add-opens java.desktop/javax.swing=ALL-UNNAMED --add-opens java.desktop/java.beans=ALL-UNNAMED \
  --add-opens java.desktop/javax.swing.border=ALL-UNNAMED \
  -cp "$OUT:$CP" ElrScenarios "$@"
