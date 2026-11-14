#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
export JAVA_HOME=${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}
export GRADLE_USER_HOME=${GRADLE_USER_HOME:-"$ROOT/.toolchain/gradle"}
export ANDROID_USER_HOME=${ANDROID_USER_HOME:-"$ROOT/.toolchain/android"}
cd "$ROOT"
exec ./gradlew "$@" --console=plain
