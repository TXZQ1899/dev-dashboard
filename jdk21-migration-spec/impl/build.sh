#!/bin/bash
# Build JDK21 capability patch classes for theone-web (target: Java 7 / class major 51)
set -u
ROOT="$(cd "$(dirname "$0")" && pwd)"
WAR="/Users/vian/Workspace/theone-devops/theone-web"
CP="$WAR/WEB-INF/classes:$WAR/WEB-INF/lib/*:/tmp/jdk21work/servlet-api-3.0.1.jar"
JAVAC="/Users/vian/.jenv/versions/1.8/bin/javac"
OUT="$ROOT/build/classes"
LOG="$ROOT/build/logs/javac.log"
rm -rf "$OUT"
mkdir -p "$OUT"

find "$ROOT/src" "$ROOT/patched" -name '*.java' > "$ROOT/build/sources.txt"
"$JAVAC" -encoding UTF-8 -source 1.7 -target 1.7 -g -nowarn -Xlint:-options \
  -cp "$CP" -d "$OUT" @"$ROOT/build/sources.txt" 2>&1 | tee "$LOG"
rc=${PIPESTATUS[0]}
echo "javac rc=$rc"
exit $rc
