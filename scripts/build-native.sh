#!/usr/bin/env bash
set -euo pipefail

# Reproducibly compiles Pocket Droid's 4 arm64-v8a native binaries from pinned upstream sources:
#   - libandroid-shmem.so (termux/libandroid-shmem v0.7, BSD-3-Clause)
#   - libtalloc.so        (Samba talloc 2.5.0, LGPL-3.0-or-later, SONAME=libtalloc.so)
#   - libproot.so         (termux/proot v5.1.107.102, GPL-2.0-or-later)
#   - libproot-loader.so  (termux/proot v5.1.107.102 unbundled loader)

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"

NDK_HOME="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "${NDK_HOME}" ]; then
  echo "ERROR: ANDROID_NDK_HOME is not set (expected Android NDK r27c / 27.2.12479018)." >&2
  exit 1
fi

HOST_OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
case "${HOST_OS}" in
  linux*) HOST_TAG="linux-x86_64" ;;
  darwin*) HOST_TAG="darwin-x86_64" ;;
  *)
    echo "ERROR: Unsupported host OS '${HOST_OS}'. Run on Linux/macOS or WSL2." >&2
    exit 1
    ;;
esac

TOOLCHAIN="${NDK_HOME}/toolchains/llvm/prebuilt/${HOST_TAG}"
if [ ! -d "${TOOLCHAIN}/bin" ]; then
  echo "ERROR: NDK toolchain not found at ${TOOLCHAIN}/bin" >&2
  exit 1
fi

API_LEVEL="${ANDROID_API_LEVEL:-29}"
CC="${TOOLCHAIN}/bin/aarch64-linux-android${API_LEVEL}-clang"
STRIP="${TOOLCHAIN}/bin/llvm-strip"
OBJCOPY="${TOOLCHAIN}/bin/llvm-objcopy"
OBJDUMP="${TOOLCHAIN}/bin/llvm-objdump"
READELF="${TOOLCHAIN}/bin/llvm-readelf"

export SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:-1700000000}"

OUT_DIR="${NATIVE_OUT_DIR:-${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a}"
BUILD_DIR="${NATIVE_BUILD_DIR:-${ROOT_DIR}/build/native-arm64-v8a}"
STAGE_INC="${BUILD_DIR}/include"
STAGE_LIB="${BUILD_DIR}/lib"
PROOT_BUILD="${BUILD_DIR}/proot"

rm -rf "${BUILD_DIR}"
mkdir -p "${OUT_DIR}" "${STAGE_INC}/sys" "${STAGE_LIB}" "${PROOT_BUILD}"

REPRO_FLAGS="-ffile-prefix-map=${ROOT_DIR}=."
PAGE_ALIGN_LDFLAGS="-Wl,-z,max-page-size=16384 -Wl,--build-id=none"

echo "==> [1/4] Building libandroid-shmem.so (v0.7)"
SHMEM_SRC="${ROOT_DIR}/third_party/libandroid-shmem"
cp "${SHMEM_SRC}/shm.h" "${STAGE_INC}/sys/shm.h"
"${CC}" -O2 -fPIC -std=c11 -Wall -Wextra ${REPRO_FLAGS} \
  -D_PATH_TMP="\"/data/data/io.github.rithubaran1995_eng.pocketdroid/files/proot-tmp/\"" \
  -I"${SHMEM_SRC}" \
  -c "${SHMEM_SRC}/shmem.c" \
  -o "${BUILD_DIR}/shmem.o"
"${CC}" -shared -o "${STAGE_LIB}/libandroid-shmem.so" \
  "${BUILD_DIR}/shmem.o" \
  -Wl,-soname,libandroid-shmem.so \
  -Wl,--version-script="${SHMEM_SRC}/exports.txt" \
  ${PAGE_ALIGN_LDFLAGS} \
  -llog -landroid

echo "==> [2/4] Building libtalloc.so (2.5.0, SONAME=libtalloc.so)"
TALLOC_SRC="${ROOT_DIR}/third_party/talloc"
cp "${TALLOC_SRC}/talloc.h" "${STAGE_INC}/talloc.h"
"${CC}" -O2 -fPIC -Wall -Wextra ${REPRO_FLAGS} \
  -I"${TALLOC_SRC}" \
  -c "${TALLOC_SRC}/talloc.c" \
  -o "${BUILD_DIR}/talloc.o"
"${CC}" -shared -o "${STAGE_LIB}/libtalloc.so" \
  "${BUILD_DIR}/talloc.o" \
  -Wl,-soname,libtalloc.so \
  ${PAGE_ALIGN_LDFLAGS}

echo "==> [3/4] Building proot + unbundled loader (v5.1.107.102)"
PROOT_SRC="${ROOT_DIR}/third_party/proot/src"
cp -a "${PROOT_SRC}/." "${PROOT_BUILD}/"
# NDK r27c Clang treats implicit strcmp/memset declarations as errors; ashmem_memfd.c omits <string.h>.
{ printf '#include <string.h>\n'; cat "${PROOT_BUILD}/extension/ashmem_memfd/ashmem_memfd.c"; } > "${PROOT_BUILD}/extension/ashmem_memfd/ashmem_memfd.c.tmp"
mv "${PROOT_BUILD}/extension/ashmem_memfd/ashmem_memfd.c.tmp" "${PROOT_BUILD}/extension/ashmem_memfd/ashmem_memfd.c"
export PROOT_UNBUNDLE_LOADER="/data/data/io.github.rithubaran1995_eng.pocketdroid"

CPPFLAGS="-DARG_MAX=131072 -DVERSION=\\\"5.1.107.102\\\" -I${PROOT_BUILD} -I${STAGE_INC}" \
CFLAGS="-O2 ${REPRO_FLAGS}" \
LDFLAGS="-L${STAGE_LIB} ${PAGE_ALIGN_LDFLAGS}" \
make -C "${PROOT_BUILD}" \
  CC="${CC}" \
  LD="${CC}" \
  STRIP="${STRIP}" \
  OBJCOPY="${OBJCOPY}" \
  OBJDUMP="${OBJDUMP}" \
  GIT=false \
  PROOT_WITH_LIBANDROID_SHMEM=true \
  PROOT_UNBUNDLE_LOADER="${PROOT_UNBUNDLE_LOADER}" \
  V=1 \
  proot loader/loader

echo "==> [4/4] Installing and stripping outputs into ${OUT_DIR}"
cp "${STAGE_LIB}/libandroid-shmem.so" "${OUT_DIR}/libandroid-shmem.so"
cp "${STAGE_LIB}/libtalloc.so" "${OUT_DIR}/libtalloc.so"
cp "${PROOT_BUILD}/proot" "${OUT_DIR}/libproot.so"
cp "${PROOT_BUILD}/loader/loader" "${OUT_DIR}/libproot-loader.so"

"${STRIP}" --strip-unneeded "${OUT_DIR}/libandroid-shmem.so" "${OUT_DIR}/libtalloc.so"
"${STRIP}" --strip-all "${OUT_DIR}/libproot.so" "${OUT_DIR}/libproot-loader.so"
chmod 755 "${OUT_DIR}/libproot.so" "${OUT_DIR}/libproot-loader.so"
chmod 644 "${OUT_DIR}/libandroid-shmem.so" "${OUT_DIR}/libtalloc.so"

echo "==> Verifying ELF headers & DT_NEEDED entries"
for f in libandroid-shmem.so libtalloc.so libproot.so libproot-loader.so; do
  echo "--- ${f} ---"
  "${READELF}" -h "${OUT_DIR}/${f}" | grep -E "Class:|Type:|Machine:" || true
  "${READELF}" -d "${OUT_DIR}/${f}" | grep -E "NEEDED|SONAME" || true
done

if "${READELF}" -d "${OUT_DIR}/libproot.so" | grep -q "libtalloc.so.2"; then
  echo "ERROR: libproot.so unexpectedly links against libtalloc.so.2!" >&2
  exit 1
fi
if ! "${READELF}" -d "${OUT_DIR}/libproot.so" | grep -q "libtalloc.so"; then
  echo "ERROR: libproot.so does not link against libtalloc.so!" >&2
  exit 1
fi
if ! "${READELF}" -d "${OUT_DIR}/libproot.so" | grep -q "libandroid-shmem.so"; then
  echo "ERROR: libproot.so does not link against libandroid-shmem.so!" >&2
  exit 1
fi

echo "==> SHA-256 checksums"
sha256sum "${OUT_DIR}/libandroid-shmem.so" \
          "${OUT_DIR}/libtalloc.so" \
          "${OUT_DIR}/libproot.so" \
          "${OUT_DIR}/libproot-loader.so"
