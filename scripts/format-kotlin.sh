#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
JAR="$ROOT/.toolchain/format/ktfmt.jar"
mkdir -p "$(dirname "$JAR")"
if [ ! -f "$JAR" ]; then
  TMP_JAR="$JAR.tmp.$$"
  trap 'rm -f "$TMP_JAR"' EXIT
  curl -fsSL https://repo.maven.apache.org/maven2/com/facebook/ktfmt/0.54/ktfmt-0.54-jar-with-dependencies.jar -o "$TMP_JAR"
  if command -v sha256sum >/dev/null 2>&1; then
    ACTUAL=$(sha256sum "$TMP_JAR" | cut -d ' ' -f 1)
  else
    ACTUAL=$(shasum -a 256 "$TMP_JAR" | cut -d ' ' -f 1)
  fi
  [ "$ACTUAL" = 5e7eb28a0b2006d1cefbc9213bfc73a8191ec2f85d639ec4fc4ec0cd04212e82 ] || { echo 'Formatter checksum mismatch' >&2; exit 1; }
  mv -f "$TMP_JAR" "$JAR"
  trap - EXIT
fi
if command -v sha256sum >/dev/null 2>&1; then
  ACTUAL=$(sha256sum "$JAR" | cut -d ' ' -f 1)
else
  ACTUAL=$(shasum -a 256 "$JAR" | cut -d ' ' -f 1)
fi
[ "$ACTUAL" = 5e7eb28a0b2006d1cefbc9213bfc73a8191ec2f85d639ec4fc4ec0cd04212e82 ] || { echo 'Formatter checksum mismatch' >&2; exit 1; }
if [ -n "${JAVA_HOME:-}" ]; then
  JAVA="$JAVA_HOME/bin/java"
elif [ -x /opt/homebrew/opt/openjdk@17/bin/java ]; then
  JAVA=/opt/homebrew/opt/openjdk@17/bin/java
else
  JAVA=java
fi
cd "$ROOT"
find app/src -name '*.kt' -type f -print0 | xargs -0 "$JAVA" -jar "$JAR" --kotlinlang-style "$@"
