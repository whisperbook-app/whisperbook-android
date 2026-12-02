#!/bin/sh
set -eu
# Consume independent processor releases via their public C ABI; no sibling Cargo dependencies.
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
SDK=${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}
export RUSTUP_HOME="$ROOT/.toolchain/rustup"
export CARGO_HOME="$ROOT/.toolchain/cargo"
export PATH="$CARGO_HOME/bin:$PATH"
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
# Cast's English speaker ranker has an NPU path (Cargo feature htp) and a GPU path (feature gpu). The app ships
# both, and a phone set to either refuses a library without it at import. Both compile against a QAIRT SDK's
# QNN headers; nothing from the SDK is linked. The SDK is WHISPERBOOK_QNN_SDK (QAIRT 2.52 by default). A
# shell's QNN_SDK_ROOT is not used, because it may name another SDK.
QNN_SDK=${WHISPERBOOK_QNN_SDK:-$HOME/qairt/2.52.0.261104}
if [ ! -f "$QNN_SDK/include/QNN/QnnInterface.h" ]; then
  echo "build-native.sh: no QNN headers under $QNN_SDK; set WHISPERBOOK_QNN_SDK to a QAIRT SDK (2.52.0.261104)" >&2
  exit 1
fi
mkdir -p "$ROOT/app/src/main/jniLibs/arm64-v8a"
for module in document cast voice conductor; do
  manifest=${WHISPERBOOK_RELEASE_ROOT:-"$ROOT/.."}/whisperbook-$module/Cargo.toml
  library="$ROOT/build/native/$module/aarch64-linux-android/release/libwhisperbook_$module.so"
  if [ "$module" = cast ]; then
    QNN_SDK_ROOT="$QNN_SDK" CARGO_TARGET_DIR="$ROOT/build/native/$module" cargo build --locked --release --target aarch64-linux-android --lib --features htp,gpu --manifest-path "$manifest"
    # A path left out still compiles; Cast then carries its own refusal text for that path.
    for unit in NPU GPU; do
      if LC_ALL=C grep -a -q "this build of Cast has no $unit path" "$library"; then
        echo "build-native.sh: $library has no $unit path; the bundled Cast library is left as it was" >&2
        exit 1
      fi
    done
  else
    CARGO_TARGET_DIR="$ROOT/build/native/$module" cargo build --locked --release --target aarch64-linux-android --lib --manifest-path "$manifest"
  fi
  cp "$library" "$ROOT/app/src/main/jniLibs/arm64-v8a/"
done
