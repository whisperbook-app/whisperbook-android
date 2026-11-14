#!/bin/sh
set -eu
# Consume independent processor releases via their public C ABI; no sibling Cargo dependencies.
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
SDK=${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}
export RUSTUP_HOME="$ROOT/.toolchain/rustup"
export CARGO_HOME="$ROOT/.toolchain/cargo"
export PATH="$CARGO_HOME/bin:$PATH"
NDK="$SDK/ndk/27.1.12297006/toolchains/llvm/prebuilt/darwin-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-z,common-page-size=16384"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$NDK/aarch64-linux-android26-clang"
export CC_aarch64_linux_android="$NDK/aarch64-linux-android26-clang"
export CXX_aarch64_linux_android="$NDK/aarch64-linux-android26-clang++"
export AR_aarch64_linux_android="$NDK/llvm-ar"
export ANDROID_NDK_HOME="$SDK/ndk/27.1.12297006"
export ANDROID_NDK_ROOT="$ANDROID_NDK_HOME"
export ANDROID_API_LEVEL=26
export LIBCLANG_PATH=${LIBCLANG_PATH:-/Library/Developer/CommandLineTools/usr/lib}
mkdir -p "$ROOT/app/src/main/jniLibs/arm64-v8a"
for module in document cast voice conductor; do
  manifest=${WHISPERBOOK_RELEASE_ROOT:-"$ROOT/.."}/whisperbook-$module/Cargo.toml
  CARGO_TARGET_DIR="$ROOT/build/native/$module" cargo build --locked --release --target aarch64-linux-android --lib --manifest-path "$manifest"
  cp "$ROOT/build/native/$module/aarch64-linux-android/release/libwhisperbook_$module.so" "$ROOT/app/src/main/jniLibs/arm64-v8a/"
done
