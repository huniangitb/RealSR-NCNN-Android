#!/bin/bash
# Rebuild the MNN runtime that MNNSR ships (arm64-v8a) from upstream MNN mainline
# plus mnnsr-mainline.patch (generated from ~/MNN-master feature/mnnsr-runtime; see README.md).
#
# Source selection:
#   default            use the mainline clone in the user's home ($HOME/MNN-master).
#                      A dirty working tree is refused (that clone is also used for
#                      other experiments) unless --allow-dirty is given.
#   --src DIR          use DIR instead.
#   --rev SHA          ignore the local tree and download the pristine upstream
#                      source at SHA (https://codeload.github.com/alibaba/MNN).
#
# In every mode the tree is copied into a workspace scratch directory and the
# patch is applied there: the source tree itself is never modified.
#
# Usage:
#   build-mnn-android.sh [--src DIR | --rev SHA] [--out DIR] [--jobs N]
#                        [--install] [--clean] [--allow-dirty]
#     --install     strip and install into 3rdparty/mnn_android/arm64-v8a and
#                   refresh 3rdparty/mnn_android/include/MNN
#     --clean       remove the scratch source copy and the build directory first
#
# Requires the Android NDK; override with NDK=/path/to/ndk.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../../.." && pwd)"
PATCH="${SCRIPT_DIR}/mnnsr-mainline.patch"
MNN_REV_DEFAULT="85c9ba38cbf48ec9969a93a1375e20b353e4df90"

MNN_SRC="${HOME}/MNN-master"
REV=""
BUILD="${REPO_ROOT}/.dl-tmp/mnn-build-android"
SCRATCH="${REPO_ROOT}/.dl-tmp/mnn-build-src"
JOBS="$(nproc)"
# NDK: 默认取 SDK 下**最新**的 ndk/*（旧版本曾硬编码 29.0.14206865, 该版本被删掉后脚本
# 会在第一步就报 "NDK toolchain not found"）。可用 NDK=/path/to/ndk 覆盖。
_detect_ndk() {
    if [[ -n "${NDK:-}" ]]; then printf '%s\n' "${NDK}"; return; fi
    local r best=""
    for r in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "${HOME}/Android/Sdk"; do
        [[ -n "${r}" && -d "${r}/ndk" ]] || continue
        best="$(ls -1d "${r}"/ndk/* 2>/dev/null | sort -V | tail -1)"
        [[ -n "${best}" ]] && break
    done
    printf '%s\n' "${best}"
}
NDK="$(_detect_ndk)"
INSTALL=0
CLEAN=0
ALLOW_DIRTY=0

while [[ $# -gt 0 ]]; do
    case "$1" in
        --src) MNN_SRC="$2"; shift 2 ;;
        --rev) REV="$2"; shift 2 ;;
        --out) BUILD="$2"; shift 2 ;;
        --jobs) JOBS="$2"; shift 2 ;;
        --install) INSTALL=1; shift ;;
        --clean) CLEAN=1; shift ;;
        --allow-dirty) ALLOW_DIRTY=1; shift ;;
        -h|--help) sed -n '2,28p' "${BASH_SOURCE[0]}"; exit 0 ;;
        *) echo "unknown argument: $1" >&2; exit 2 ;;
    esac
done

[[ -n "${NDK}" && -f "${NDK}/build/cmake/android.toolchain.cmake" ]] || {
    echo "NDK toolchain not found under '${NDK}'" >&2
    echo "  指定: NDK=/path/to/ndk $0 ..." >&2
    exit 1
}

# --out 允许相对路径: 后面会 cd 进构建目录, 相对路径会让 install 阶段的 find 失效
# (实测: 传相对路径时构建成功但 strip/install 静默失败)。这里统一转成绝对路径。
mkdir -p "$(dirname "${BUILD}")"
BUILD="$(cd "$(dirname "${BUILD}")" && pwd)/$(basename "${BUILD}")"

if [[ ${CLEAN} -eq 1 ]]; then
    rm -rf "${SCRATCH}" "${BUILD}"
fi
mkdir -p "${SCRATCH}"

# ---- 1. obtain a pristine mainline tree in the scratch directory ----
if [[ -n "${REV}" ]]; then
    rm -rf "${SCRATCH}"; mkdir -p "${SCRATCH}"
    echo "downloading MNN ${REV} ..."
    curl -fsSL -o "${SCRATCH}/../mnn-${REV}.tar.gz" \
        "https://codeload.github.com/alibaba/MNN/tar.gz/${REV}"
    tar xzf "${SCRATCH}/../mnn-${REV}.tar.gz" -C "${SCRATCH}" --strip-components=1
else
    [[ -f "${MNN_SRC}/CMakeLists.txt" ]] || { echo "not an MNN source tree: ${MNN_SRC}" >&2; exit 1; }
    if [[ -d "${MNN_SRC}/.git" ]] && [[ -n "$(git -C "${MNN_SRC}" status --porcelain 2>/dev/null)" ]] && [[ ${ALLOW_DIRTY} -eq 0 ]]; then
        echo "ERROR: ${MNN_SRC} has uncommitted changes; commit/stash them, pass --allow-dirty, or use --rev ${MNN_REV_DEFAULT}" >&2
        exit 1
    fi
    if command -v rsync >/dev/null 2>&1; then
        rsync -a --delete --exclude '.git' "${MNN_SRC}/" "${SCRATCH}/"
    else
        rm -rf "${SCRATCH}"; mkdir -p "${SCRATCH}"
        tar -C "${MNN_SRC}" --exclude=.git -cf - . | tar -C "${SCRATCH}" -xf -
    fi
fi

# ---- 2. apply the MNNSR patch ----
if patch -p1 --dry-run -d "${SCRATCH}" -i "${PATCH}" >/dev/null 2>&1; then
    patch -p1 -d "${SCRATCH}" -i "${PATCH}"
    echo "applied $(basename "${PATCH}")"
elif patch -p1 -R --dry-run -d "${SCRATCH}" -i "${PATCH}" >/dev/null 2>&1; then
    echo "patch already applied"
else
    echo "ERROR: ${PATCH} does not apply cleanly (source revision mismatch?)" >&2
    exit 1
fi

# ---- 3. configure + build (options mirror the shipped arm64-v8a build) ----
rm -rf "${BUILD}"; mkdir -p "${BUILD}"
cd "${BUILD}"
cmake -G "Unix Makefiles" \
    -DCMAKE_TOOLCHAIN_FILE="${NDK}/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 \
    -DCMAKE_BUILD_TYPE=Release \
    -DMNN_BUILD_SHARED_LIBS=ON -DMNN_SEP_BUILD=ON \
    -DMNN_OPENCL=ON -DMNN_VULKAN=ON -DMNN_ARM82=ON -DMNN_SME2=ON -DMNN_KLEIDIAI=ON \
    -DMNN_BUILD_TEST=OFF -DMNN_BUILD_TOOLS=OFF -DMNN_BUILD_CONVERTER=OFF -DMNN_BUILD_DEMO=OFF \
    -DMNN_BUILD_BENCHMARK=OFF -DMNN_BUILD_TRAIN=OFF -DMNN_BUILD_QUANTOOLS=OFF -DMNN_BUILD_CODEGEN=OFF \
    -DMNN_BUILD_DIFFUSION=OFF -DMNN_BUILD_LLM=OFF -DMNN_BUILD_AUDIO=OFF -DMNN_BUILD_OPENCV=OFF \
    -DMNN_BUILD_PROTOBUFFER=ON -DMNN_OPENGL=OFF -DMNN_TENSORRT=OFF -DMNN_CUDA=OFF -DMNN_HEXAGON=OFF \
    -DMNN_QNN=OFF -DMNN_JNI=OFF -DMNN_METAL=OFF -DMNN_COREML=OFF -DMNN_NNAPI=OFF -DMNN_ONEDNN=OFF \
    -DMNN_OPENMP=OFF -DMNN_USE_LOGCAT=OFF -DMNN_LOW_MEMORY=OFF -DMNN_REDUCE_SIZE=OFF -DMNN_BUILD_HARD=OFF \
    -DMNN_USE_SYSTEM_LIB=OFF -DMNN_USE_CPP11=ON \
    "${SCRATCH}" > cmake.log 2>&1
make -j"${JOBS}" > make.log 2>&1
echo "build ok: ${BUILD}"

# ---- 4. collect + strip ----
STRIP="${NDK}/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
DEST="${REPO_ROOT}/3rdparty/mnn_android/arm64-v8a"
for name in libMNN.so libMNN_CL.so libMNN_Vulkan.so; do
    src="$(find "${BUILD}" -name "${name}" -type f | head -1)"
    [[ -n "${src}" ]] || { echo "missing ${name} in ${BUILD}" >&2; exit 1; }
    "${STRIP}" --strip-unneeded "${src}"
    echo "  ${name} <- ${src} ($(stat -c%s "${src}") bytes)"
    if [[ ${INSTALL} -eq 1 ]]; then
        mkdir -p "${DEST}"
        [[ -f "${DEST}/${name}" ]] && cp -f "${DEST}/${name}" "${DEST}/${name}.bak-$(date +%Y%m%d%H%M%S)"
        cp -f "${src}" "${DEST}/${name}"
    fi
done
if [[ ${INSTALL} -eq 1 ]]; then
    rm -rf "${REPO_ROOT}/3rdparty/mnn_android/include/MNN"
    cp -r "${SCRATCH}/include/MNN" "${REPO_ROOT}/3rdparty/mnn_android/include/MNN"
    echo "installed into ${DEST} and refreshed include/MNN"
    echo "now rebuild mnnsr-ncnn (its POST_BUILD copies the .so set into the GUI assets)"
fi
