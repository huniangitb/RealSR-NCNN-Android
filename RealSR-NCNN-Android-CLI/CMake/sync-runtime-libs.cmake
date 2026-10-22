# ---------------------------------------------------------------------------
# 让"随 APK 运行的 .so"与"编译/链接时实际用的那份"保持一致。
#
# 背景(2026-10 审查 crosscut.md):
#   assets 里的 libncnn.so 与 3rdparty 里二进制实际链接的 libncnn.so **不是同一个文件**
#   (10,223,936B / 6908321… vs 9,968,704B / 45e50be…)。当时能跑只是因为两者符号恰好都覆盖
#   (实测 5 个二进制需要的 ncnn 符号 0 缺失), 但"发出去的 APK 用的不是编译时的运行时"是隐患:
#   任何一方单独升级都可能让真机出现 cannot locate symbol / 数值漂移。
#
# 同步范围(刻意最小):
#   libncnn.so        <- 3rdparty/ncnn-android-vulkan-shared/<abi>/lib/libncnn.so
#                        (即 ncnn.cmake 里的 NCNN_LIB, 二进制链接的就是它)
#   libc++_shared.so  <- 3rdparty/mnn_android/<abi>/libc++_shared.so
#                        (即 MNN-SR/CMakeLists.txt 链接的那份; magick/mnnsr 运行期加载它)
#
# 刻意**不**同步:
#   libomp.so         —— 只有预编译的 magick 需要它; 仓库内没有权威来源(NDK 自带的是另一套
#                        clang 运行时构建), 覆盖它等于给 magick 换一个未验证的 OpenMP 运行时。
#   libnspatch.so / nsrun —— 来自 nsbypass 工程, 不是本仓库产物。
#
# 用法:
#   同步:  cmake -P RealSR-NCNN-Android-CLI/CMake/sync-runtime-libs.cmake
#   只检查(漂移则非 0 退出, 适合 CI):  cmake -DCHECK=ON -P .../sync-runtime-libs.cmake
#   assets.cmake 在 Android 构建的 POST_BUILD 里会自动调用本脚本(带 -D 覆盖源路径)。
# ---------------------------------------------------------------------------
cmake_minimum_required(VERSION 3.16)

get_filename_component(_sync_cmake_dir "${CMAKE_CURRENT_LIST_FILE}" DIRECTORY)
get_filename_component(_sync_root "${_sync_cmake_dir}/../.." ABSOLUTE)

if(NOT DEFINED ANDROID_ABI)
    set(ANDROID_ABI "arm64-v8a")
endif()
if(NOT DEFINED ASSETS_DIR)
    set(ASSETS_DIR "${_sync_root}/RealSR-NCNN-Android-GUI/app/src/main/assets/realsr")
endif()
if(NOT DEFINED NCNN_LIB_SRC)
    set(NCNN_LIB_SRC "${_sync_root}/3rdparty/ncnn-android-vulkan-shared/${ANDROID_ABI}/lib/libncnn.so")
endif()
if(NOT DEFINED LIBCXX_SRC)
    set(LIBCXX_SRC "${_sync_root}/3rdparty/mnn_android/${ANDROID_ABI}/libc++_shared.so")
endif()

function(sync_one label src dst)
    if(NOT EXISTS "${src}")
        message(WARNING "[sync-runtime-libs] 跳过 ${label}: 源不存在 ${src}(3rdparty 未就绪?)")
        return()
    endif()
    file(MD5 "${src}" _src_md5)
    if(EXISTS "${dst}")
        file(MD5 "${dst}" _dst_md5)
    else()
        set(_dst_md5 "<缺失>")
    endif()

    if(_src_md5 STREQUAL _dst_md5)
        message(STATUS "[sync-runtime-libs] ${label}: 已一致 (${_src_md5})")
        return()
    endif()

    if(CHECK)
        message(SEND_ERROR
            "[sync-runtime-libs] ${label}: 与链接期不一致\n"
            "  链接期(源): ${src}  ${_src_md5}\n"
            "  随包(目标): ${dst}  ${_dst_md5}\n"
            "  修法: cmake -P ${CMAKE_CURRENT_LIST_FILE}")
        return()
    endif()

    execute_process(
        COMMAND ${CMAKE_COMMAND} -E copy_if_different "${src}" "${dst}"
        RESULT_VARIABLE _rc)
    if(NOT _rc EQUAL 0)
        message(FATAL_ERROR "[sync-runtime-libs] 复制失败: ${src} -> ${dst} (rc=${_rc})")
    endif()
    message(STATUS "[sync-runtime-libs] ${label}: ${_dst_md5} -> ${_src_md5} (已同步)")
endfunction()

if(NOT EXISTS "${ASSETS_DIR}")
    message(STATUS "[sync-runtime-libs] assets 目录不存在, 跳过: ${ASSETS_DIR}")
else()
    message(STATUS "[sync-runtime-libs] assets = ${ASSETS_DIR}")
    sync_one("libncnn.so"       "${NCNN_LIB_SRC}" "${ASSETS_DIR}/libncnn.so")
    sync_one("libc++_shared.so" "${LIBCXX_SRC}"   "${ASSETS_DIR}/libc++_shared.so")

    # 只做存在性检查: 没有权威来源, 不覆盖(见文件头)
    if(NOT EXISTS "${ASSETS_DIR}/libomp.so")
        message(WARNING "[sync-runtime-libs] assets 缺 libomp.so(预编译 magick 需要), 请从 assets 包补回")
    endif()
    foreach(_extra libnspatch.so nsrun)
        if(NOT EXISTS "${ASSETS_DIR}/${_extra}")
            message(WARNING "[sync-runtime-libs] assets 缺 ${_extra}(GUI 用 nsrun 包装 mnnsr/realcugan)")
        endif()
    endforeach()
endif()
