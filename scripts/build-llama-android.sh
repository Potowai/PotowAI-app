#!/usr/bin/env bash
# Rebuild the embedded llama.cpp engine for PotowAI (arm64-v8a) and install
# libpotowai_llama.so into app/src/main/jniLibs/arm64-v8a/.
#
# Method (as used for the committed .so): llama.cpp objects are compiled
# with the host aarch64 gcc (fast, native) as static archives, then linked
# against Android bionic with the NDK linker (lld) into ONE shared library
# exporting only the JNI entry point. app/src/main/cpp/glibc_stubs.c covers
# the handful of glibc-only symbols libstdc++ references.
# IMPORTANT: -ftls-model=global-dynamic is mandatory on every object — the
# default initial-exec TLS model makes Android's linker refuse dlopen with
# 'TLS symbol "(null)" ... using IE access model' (seen on device v1.1.0).
#
# Requires: host gcc/g++ (aarch64 Linux), cmake, ninja, Android NDK r27.
# The committed .so means normal APK builds do NOT need this script.
set -euo pipefail

NDK="${ANDROID_NDK_HOME:-/opt/android-sdk/ndk/27.0.12077973}"
SYSROOT="$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot"
CXX="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang++"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BUILD="${LLAMA_BUILD_DIR:-/tmp/opencode/llama.cpp}"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT" "$(dirname "$BUILD")"

if [ ! -d "$BUILD/.git" ]; then
  git clone --depth 1 https://github.com/ggml-org/llama.cpp "$BUILD"
fi

cmake -G Ninja -S "$BUILD" -B "$BUILD/build-static" \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
  -DCMAKE_C_FLAGS="-ftls-model=global-dynamic" \
  -DCMAKE_CXX_FLAGS="-ftls-model=global-dynamic" \
  -DBUILD_SHARED_LIBS=OFF \
  -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF \
  -DLLAMA_BUILD_TOOLS=OFF -DGGML_NATIVE=OFF -DGGML_CPU=ON -DGGML_OPENMP=OFF \
  -DGGML_BACKEND_DL=OFF
cmake --build "$BUILD/build-static" --target llama -j2

WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
printf '{\n  global:\n    Java_*;\n  local:\n    *;\n};\n' > "$WORK/hide.map"

JH="$(dirname "$(dirname "$(readlink -f "$(which javac)")")")/include"
g++ -O2 -std=c++17 -fPIC -ftls-model=global-dynamic -fvisibility=hidden -Wno-deprecated-declarations \
  -I"$JH" -I"$JH/linux" -I"$BUILD/include" -I"$BUILD/ggml/include" \
  -c "$ROOT/app/src/main/cpp/jni_bridge.cpp" -o "$WORK/jni_bridge.o"
gcc -O2 -U_FORTIFY_SOURCE -D_FORTIFY_SOURCE=0 -fPIC -ftls-model=global-dynamic \
  -c "$ROOT/app/src/main/cpp/glibc_stubs.c" -o "$WORK/glibc_stubs.o"

LIBSTDCXX="$(gcc -print-file-name=libstdc++.a)"
LIBGCC_EH="$(gcc -print-file-name=libgcc_eh.a)"
LIBGCC="$(gcc -print-file-name=libgcc.a)"
B="$BUILD/build-static"
"$CXX" -nostdlib -shared -fPIC -o "$OUT/libpotowai_llama.so" \
  "$WORK/jni_bridge.o" "$WORK/glibc_stubs.o" \
  "$SYSROOT/usr/lib/aarch64-linux-android/26/crtbegin_so.o" \
  -Wl,--whole-archive \
    "$B/src/libllama.a" "$B/ggml/src/libggml.a" \
    "$B/ggml/src/libggml-cpu.a" "$B/ggml/src/libggml-base.a" \
  -Wl,--no-whole-archive \
    "$LIBSTDCXX" "$LIBGCC_EH" "$LIBGCC" \
  -L"$SYSROOT/usr/lib/aarch64-linux-android/26" -lc -lm -ldl -llog \
  "$SYSROOT/usr/lib/aarch64-linux-android/26/crtend_so.o" \
  -Wl,--version-script,"$WORK/hide.map" -Wl,--no-undefined \
  -Wl,-soname,libpotowai_llama.so

strip "$OUT/libpotowai_llama.so" || true
echo "Installed $OUT/libpotowai_llama.so:"
ls -lh "$OUT"
readelf -d "$OUT/libpotowai_llama.so" | grep NEEDED || true
