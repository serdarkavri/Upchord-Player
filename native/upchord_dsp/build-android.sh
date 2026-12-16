#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
CRATE_DIR="$ROOT_DIR/native/upchord_dsp"
JNILIBS_DIR="$ROOT_DIR/app/src/main/jniLibs"
API_LEVEL=26

# Locate the Android NDK
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${ANDROID_NDK:-}}}"
if [ -z "$NDK" ] && [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/ndk" ]; then
  NDK="$(find "$ANDROID_HOME/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
  echo "Android NDK not found (checked ANDROID_NDK_HOME, ANDROID_NDK_ROOT, ANDROID_HOME/ndk)" >&2
  exit 1
fi

HOST_TAG="$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
if [ ! -d "$TOOLCHAIN" ]; then
  TOOLCHAIN="$(find "$NDK/toolchains/llvm/prebuilt" -mindepth 1 -maxdepth 1 -type d | head -n 1)"
fi

echo "Building upchord_dsp with NDK toolchain: $TOOLCHAIN"

rustup target add \
  aarch64-linux-android \
  armv7-linux-androideabi \
  x86_64-linux-android

build_abi() {
  local target="$1"
  local abi="$2"
  local clang_prefix="$3"
  local linker="$TOOLCHAIN/bin/${clang_prefix}${API_LEVEL}-clang"
  local target_upper
  target_upper="$(echo "$target" | tr '[:lower:]-' '[:upper:]_')"

  echo "  -> $abi ($target)"
  env \
    "CARGO_TARGET_${target_upper}_LINKER=$linker" \
    "CARGO_TARGET_${target_upper}_RUSTFLAGS=-C link-arg=-Wl,-z,max-page-size=16384" \
    cargo build --manifest-path "$CRATE_DIR/Cargo.toml" --release --target "$target"

  mkdir -p "$JNILIBS_DIR/$abi"
  cp "$CRATE_DIR/target/$target/release/libupchord_dsp.so" "$JNILIBS_DIR/$abi/libupchord_dsp.so"
}

build_abi "aarch64-linux-android" "arm64-v8a" "aarch64-linux-android"
build_abi "armv7-linux-androideabi" "armeabi-v7a" "armv7a-linux-androideabi"
build_abi "x86_64-linux-android" "x86_64" "x86_64-linux-android"

ls -lh "$JNILIBS_DIR"/*/libupchord_dsp.so
