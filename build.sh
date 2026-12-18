#!/usr/bin/env bash
# Sandbox-friendly build: curl Maven resolver + javac + ASM shade-relocate.
# In a normal environment `./gradlew build` does the same via Shadow.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk21}"
JAVAC="$JAVA_HOME/bin/javac"; JAVA="$JAVA_HOME/bin/java"; JAR="$JAVA_HOME/bin/jar"
[ -f build/classpath.txt ] || python3 tools/resolve_deps.py
CP=$(paste -sd: build/classpath.txt)
rm -rf build/classes build/test-classes build/shaded build/jarroot
mkdir -p build/classes build/test-classes build/libs
find src/main/java -name '*.java' > build/sources.txt
"$JAVAC" -cp "$CP" -d build/classes @build/sources.txt
echo "main compile OK"
find src/test/java -name '*.java' > build/test-sources.txt
"$JAVAC" -cp "$CP:build/classes" -d build/test-classes @build/test-sources.txt
"$JAVA" -jar build/deps/junit-platform-console-standalone-1.11.4.jar execute \
  --class-path "build/classes:build/test-classes:$CP" --scan-class-path=build/test-classes \
  --details=summary --fail-if-no-tests
echo "tests OK"
ASM_CP="build/deps/asm-9.7.1.jar:build/deps/asm-commons-9.7.1.jar:build/deps/asm-tree-9.7.1.jar"
"$JAVAC" -cp "$ASM_CP" -d build/tools tools/Relocate.java
"$JAVA" -cp "build/tools:$ASM_CP" Relocate build/shaded \
  build/deps/packetevents-api-2.15.1.jar \
  build/deps/packetevents-spigot-2.15.1.jar \
  build/deps/packetevents-netty-common-2.15.1.jar \
  build/deps/adventure-nbt-4.26.1.jar \
  build/deps/sparrow-ui-beta.39.jar
mkdir -p build/jarroot
"$JAR" --create --file build/classes.jar -C build/classes .
"$JAVA" -cp "build/tools:$ASM_CP" Relocate build/jarroot build/classes.jar
cp -r build/shaded/* build/jarroot/
sed 's/${version}/0.3.0/' src/main/resources/plugin.yml > build/jarroot/plugin.yml
cp src/main/resources/config.yml build/jarroot/config.yml
"$JAR" --create --file build/libs/ac130-0.3.0.jar -C build/jarroot .
ls -lh build/libs/ac130-0.3.0.jar
