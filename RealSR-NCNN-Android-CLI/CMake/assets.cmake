# ---------------------------------------------------------------------------
# 把构建产物安装到 assets 目录(GUI: RealSR-NCNN-Android-GUI/app/src/main/assets/realsr;
# 桌面: RealSR-NCNN-Android-CLI/assets/<OS>-<ARCH>)。
#
# 历史教训(2026-10, 见 .review/crosscut.md P2-1):
#   Linux/Android 分支原本是
#       COMMAND ${CMAKE_COMMAND} -E copy_directory $<TARGET_FILE_DIR:${PROJECT_NAME}> ${ASSETS_DIR}
#   而 $<TARGET_FILE_DIR> 是**整个 CMake 构建目录**, 于是
#       CMakeFiles/(每个 .o/.d/.make)、libwebp/ 的 .a/.o、CMakeCache.txt、Makefile、
#       cmake_install.cmake
#   全被当成"产物"拷进 assets —— 实测 38.5MB(38,461,803B) / 687 个文件(清理前 752 个文件
#   里 65 个是真产物), 后果是 APK 变大, 且
#   GUI 升级时 AssetsCopyer 还要多递归拷贝数千个小文件。
#
# 现在只拷本 target 自己的可执行文件(等价于原 copy_directory 里的"有用部分")。
# 下列文件**不是**本构建的产物, 因此不在这里拷, 由 assets 包/3rdparty 提供:
#   libncnn.so / libomp.so / libc++_shared.so   <- ncnn release / NDK / MNN 运行时
#   colors.xml / delegates.xml / img/           <- ImageMagick 配置与示例图
#   models-*                                     <- 模型
# 它们的存在性由 GUI 的 verifyBundledAssets(见 app/build.gradle)与 CI 断言保证。
# ---------------------------------------------------------------------------

# 防回归(configure 期): assets 目录一旦出现构建中间产物就立刻失败, 而不是等 APK 变大才发现。
# 放在任何 target 定义之前, 所有 include 本文件的模块(RealSR/RealCUGAN/SRMD/Waifu2x/Resize/MNN-SR)
# 在 configure 阶段都会跑一遍。
foreach(_asset_junk CMakeCache.txt CMakeFiles cmake_install.cmake Makefile libwebp)
    if(EXISTS "${ASSETS_DIR}/${_asset_junk}")
        message(FATAL_ERROR
            "assets 目录混入 CMake 构建产物: ${ASSETS_DIR}/${_asset_junk}\n"
            "根因: assets.cmake 曾用 copy_directory 把整个构建目录当产物(见文件头注释)。\n"
            "请删除该条目后重新构建 —— assets 里只应保留可执行文件/运行库/模型等真产物。")
    endif()
endforeach()

if (WIN32)
    add_custom_command(TARGET ${PROJECT_NAME} POST_BUILD
        # 1. 先手动创建目标文件夹
        COMMAND ${CMAKE_COMMAND} -E make_directory ${ASSETS_DIR}

        # 2. 只复制 .exe 文件 (使用 copy 而不是 copy_directory)
        COMMAND ${CMAKE_COMMAND} -E copy
        $<TARGET_FILE:${PROJECT_NAME}>
        ${ASSETS_DIR}/

        # 3. 额外 copy DLL
        COMMAND ${CMAKE_COMMAND} -E copy
        $<TARGET_RUNTIME_DLLS:${PROJECT_NAME}>
        ${ASSETS_DIR}/

        # 4. 复制 ncnn.dll
        COMMAND ${CMAKE_COMMAND} -E copy_if_different
        "${ncnn_DIR}/${TARGET_ARCH}/bin/ncnn.dll"
        ${ASSETS_DIR}/

        COMMAND_EXPAND_LISTS
    )
else()
    # --- Linux / Android: 显式只拷可执行文件, 不再 copy_directory 整个构建目录 ---
    add_custom_command(TARGET ${PROJECT_NAME} POST_BUILD
        COMMAND ${CMAKE_COMMAND} -E make_directory ${ASSETS_DIR}
        COMMAND ${CMAKE_COMMAND} -E copy_if_different
        $<TARGET_FILE:${PROJECT_NAME}>
        ${ASSETS_DIR}/$<TARGET_FILE_NAME:${PROJECT_NAME}>
        COMMENT "install ${PROJECT_NAME} -> ${ASSETS_DIR}"
    )
endif()

# Android: 顺手把"随包运行库"对齐到本次构建实际链接的那份(见 sync-runtime-libs.cmake 的注释)。
# 之前 assets 里的 libncnn.so 与二进制链接的 libncnn.so 不是同一个文件, 靠符号恰好覆盖才没出事。
if(CMAKE_SYSTEM_NAME STREQUAL "Android")
    set(_sync_args -DASSETS_DIR=${ASSETS_DIR})
    if(NCNN_LIB)
        list(APPEND _sync_args -DNCNN_LIB_SRC=${NCNN_LIB})
    endif()
    if(MNN_CXX_SHARED)
        list(APPEND _sync_args -DLIBCXX_SRC=${MNN_CXX_SHARED})
    endif()
    add_custom_command(TARGET ${PROJECT_NAME} POST_BUILD
        COMMAND ${CMAKE_COMMAND} ${_sync_args}
                -P ${CMAKE_CURRENT_LIST_DIR}/sync-runtime-libs.cmake
        COMMENT "sync runtime libs (libncnn.so / libc++_shared.so) into assets"
    )
endif()


if(CMAKE_SYSTEM_NAME STREQUAL "Android")
    # 获取 Android 构建根目录
    get_property(ANDROID_BINARY_DIR GLOBAL PROPERTY ANDROID_BINARY_DIR)
    message(CMAKE_CURRENT_BINARY_DIR: ${CMAKE_CURRENT_BINARY_DIR})
    message(ANDROID_BINARY_DIR: ${ANDROID_BINARY_DIR})
endif()
