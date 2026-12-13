set -eu
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
"$JAVA_HOME/bin/javac" -d "$out" src/main/java/se/folkidentitet/tjipp/{Demo,PassportMRZ,DeviceProof,ChipSession}.java Test.java
"$JAVA_HOME/bin/java" -ea -cp "$out" se.folkidentitet.tjipp.Test
