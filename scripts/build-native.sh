#!/bin/sh
set -eu
# Consume independent v2.0.0 processor releases via their public C ABI; no sibling Cargo dependencies.
# Core APK build (ADR 0024): 100% permissive MIT/Apache-2.0 by default (no GPL Piper, no proprietary QAIRT).
# Pass --qairt or --piper only when building separate optional plugin APKs.
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
SDK=${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}
export RUSTUP_HOME="$ROOT/.toolchain/rustup"
if [ -d "$ROOT/.toolchain/cargo/bin" ]; then
  export PATH="$ROOT/.toolchain/cargo/bin:$PATH"
fi
NDK="$SDK/ndk/27.1.12297006/toolchains/llvm/prebuilt/darwin-x86_64/bin"
# 16 KB pages, and a GNU build ID that ties a crash to the symbol tables a release bundle carries for Play.
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384 -C link-arg=-Wl,--build-id=sha1"
# Release libraries keep their symbol table, whatever a crate's own profile says.
export CARGO_PROFILE_RELEASE_STRIP=debuginfo
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK/aarch64-linux-android26-clang"
export CC_aarch64_linux_android="$NDK/aarch64-linux-android26-clang"
export CXX_aarch64_linux_android="$NDK/aarch64-linux-android26-clang++"
export AR_aarch64_linux_android="$NDK/llvm-ar"
export ANDROID_NDK_HOME="$SDK/ndk/27.1.12297006"
export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
export ANDROID_API_LEVEL=26
export LIBCLANG_PATH=${LIBCLANG_PATH:-/Library/Developer/CommandLineTools/usr/lib}

ENABLE_QAIRT=0
ENABLE_PIPER=0
for arg in "$@"; do
  case "$arg" in
    --qairt) ENABLE_QAIRT=1 ;;
    --piper) ENABLE_PIPER=1 ;;
    *) echo "Unknown flag: $arg" >&2; exit 2 ;;
  esac
done

mkdir -p "$ROOT/app/src/main/jniLibs/arm64-v8a"
for module in document cast voice conductor; do
  manifest=${WHISPERBOOK_RELEASE_ROOT:-"$ROOT/.."}/whisperbook-$module/Cargo.toml
  library="$ROOT/build/native/$module/aarch64-linux-android/release/libwhisperbook_$module.so"
  if [ "$module" = cast ] && [ "$ENABLE_QAIRT" = 1 ]; then
    QNN_SDK=${WHISPERBOOK_QNN_SDK:-$HOME/qairt/2.52.0.261104}
    if [ ! -f "$QNN_SDK/include/QNN/QnnInterface.h" ]; then
      echo "build-native.sh: no QNN headers under $QNN_SDK; set WHISPERBOOK_QNN_SDK for --qairt" >&2
      exit 1
    fi
    QNN_SDK_ROOT="$QNN_SDK" CARGO_TARGET_DIR="$ROOT/build/native/$module" cargo build --locked --release --target aarch64-linux-android --lib --features htp,gpu --manifest-path "$manifest"
  elif [ "$module" = voice ] && [ "$ENABLE_PIPER" = 1 ]; then
    CARGO_TARGET_DIR="$ROOT/build/native/$module" cargo build --locked --release --target aarch64-linux-android --lib --features piper --manifest-path "$manifest"
  else
    CARGO_TARGET_DIR="$ROOT/build/native/$module" cargo build --locked --release --target aarch64-linux-android --lib --manifest-path "$manifest"
  fi
  cp "$library" "$ROOT/app/src/main/jniLibs/arm64-v8a/"
done
