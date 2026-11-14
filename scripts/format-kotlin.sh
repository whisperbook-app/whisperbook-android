#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
JAR="$ROOT/.toolchain/format/ktfmt.jar"
mkdir -p "$(dirname "$JAR")"
if [ ! -f "$JAR" ]; then
  curl -fsSL https://repo.maven.apache.org/maven2/com/facebook/ktfmt/0.54/ktfmt-0.54-jar-with-dependencies.jar -o "$JAR"
fi
ACTUAL=$(shasum -a 256 "$JAR" | cut -d ' ' -f 1)
[ "$ACTUAL" = 5e7eb28a0b2006d1cefbc9213bfc73a8191ec2f85d639ec4fc4ec0cd04212e82 ] || { echo 'Formatter checksum mismatch' >&2; exit 1; }
cd "$ROOT"
rg --files app/src -g '*.kt' | xargs "${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}/bin/java" -jar "$JAR" --kotlinlang-style "$@"
