// ===========================================================================
// ⚠️ 副本 —— 不要只在这里改行为。
//
// 本文件 = RealSR-NCNN-Android-CLI/common/filesystem_utils.h(公共头)的副本。
// Resize-CLI 是一个独立老工程(自带 stb/webp/win32dirent), 刻意保留自己的一份头文件,
// 但行为必须与公共头一致 —— 两份曾经分叉过(少了 <cstring>、少了 __APPLE__ 分支、
// get_file_extension 仍是按整串 rfind('.') 的旧实现)。
//
// 同步时公共头的 md5: 82dccfdfb05446e3c6da64b4b8bf39ee   (同步日期 2026-10-22)
// 漂移检查:  md5sum RealSR-NCNN-Android-CLI/common/filesystem_utils.h
//            与上面的值不同 = 公共头已改, 需要重新同步本副本:
//              { cat <本注释块> ; cat RealSR-NCNN-Android-CLI/common/filesystem_utils.h; } \
//                > Resize-CLI/app/src/main/jni/filesystem_utils.h
// ===========================================================================
// ⚠️ 本文件是 CLI 的公共头(RealSR/RealCUGAN/SRMD/Waifu2x/Resize/MNN-SR 共用)。
// Resize-CLI/app/src/main/jni/filesystem_utils.h 是它的**副本**(那个独立老工程刻意自带一份),
// 改这里的任何行为都必须同步过去; 副本顶部记录了同步时本文件的 md5, 可据此判断是否漂移。
#ifndef FILESYSTEM_UTILS_H
#define FILESYSTEM_UTILS_H

#include <stdio.h>
#include <vector>
#include <string>
#include <algorithm>
#include <cstring>   // strrchr(get_executable_directory 用) —— 本头必须自洽, 不能靠调用方先包含

#if _WIN32
#include <windows.h>
#include "win32dirent.h"
#else // _WIN32
#include <sys/types.h>
#include <sys/stat.h>
#include <unistd.h>
#include <dirent.h>
#endif // _WIN32

#if __APPLE__
#include <mach-o/dyld.h>
#endif

#if _WIN32
typedef std::wstring path_t;
#define PATHSTR(X) L##X
#else
typedef std::string path_t;
#define PATHSTR(X) X
#endif

#if _WIN32
static bool path_is_directory(const path_t& path)
{
    DWORD attr = GetFileAttributesW(path.c_str());
    return (attr != INVALID_FILE_ATTRIBUTES) && (attr & FILE_ATTRIBUTE_DIRECTORY);
}

static int list_directory(const path_t& dirpath, std::vector<path_t>& imagepaths)
{
    imagepaths.clear();

    _WDIR* dir = _wopendir(dirpath.c_str());
    if (!dir)
    {
        fwprintf(stderr, L"opendir failed %ls\n", dirpath.c_str());
        return -1;
    }

    struct _wdirent* ent = 0;
    while ((ent = _wreaddir(dir)))
    {
        if (ent->d_type != DT_REG)
            continue;

        imagepaths.push_back(path_t(ent->d_name));
    }

    _wclosedir(dir);
    std::sort(imagepaths.begin(), imagepaths.end());

    return 0;
}
#else // _WIN32
static bool path_is_directory(const path_t& path)
{
    struct stat s;
    if (stat(path.c_str(), &s) != 0)
        return false;
    return S_ISDIR(s.st_mode);
}

static int list_directory(const path_t& dirpath, std::vector<path_t>& imagepaths)
{
    imagepaths.clear();

    DIR* dir = opendir(dirpath.c_str());
    if (!dir)
    {
        fprintf(stderr, "opendir failed %s\n", dirpath.c_str());
        return -1;
    }

    struct dirent* ent = 0;
    while ((ent = readdir(dir)))
    {
        if (ent->d_type != DT_REG)
            continue;

        imagepaths.push_back(path_t(ent->d_name));
    }

    closedir(dir);
    std::sort(imagepaths.begin(), imagepaths.end());

    return 0;
}
#endif // _WIN32

// 只在**最后一个路径分隔符之后**找 '.': 否则 "dir.v2/out" 会把目录名里的点当扩展名
// (旧实现 rfind('.') 扫整串, get_file_extension 返回 "v2/out", 于是无扩展名的输出路径
//  被误判成"有扩展名", 既不补默认扩展名也过不了 is_supported_encode_format)。
static size_t last_dot_in_basename(const path_t& path)
{
    size_t sep = path.find_last_of(PATHSTR("/\\"));
    size_t start = (sep == path_t::npos) ? 0 : sep + 1;
    size_t dot = path.rfind(PATHSTR('.'));
    if (dot == path_t::npos || dot < start)
        return path_t::npos;
    return dot;
}

static path_t get_file_name_without_extension(const path_t& path)
{
    size_t dot = last_dot_in_basename(path);
    if (dot == path_t::npos)
        return path;

    return path.substr(0, dot);
}

static path_t get_file_extension(const path_t& path)
{
    size_t dot = last_dot_in_basename(path);
    if (dot == path_t::npos)
        return path_t();

    return path.substr(dot + 1);
}

static path_t get_lowcase_extension(const path_t& path)
{
    path_t ext = get_file_extension(path);
    std::transform(ext.begin(), ext.end(), ext.begin(), ::tolower);
    return ext;
}

#if _WIN32
static path_t get_executable_directory()
{
    wchar_t filepath[256];
    GetModuleFileNameW(NULL, filepath, 256);

    wchar_t* backslash = wcsrchr(filepath, L'\\');
    backslash[1] = L'\0';

    return path_t(filepath);
}
#elif __APPLE__
static path_t get_executable_directory()
{
    char filepath[256];
    uint32_t size = sizeof(filepath);
    _NSGetExecutablePath(filepath, &size);

    char* slash = strrchr(filepath, '/');
    if (slash) {
        slash[1] = '\0';
    }

    return path_t(filepath);
}
#else // Linux
static path_t get_executable_directory()
{
    char filepath[256];
    ssize_t ret = readlink("/proc/self/exe", filepath, sizeof(filepath)-1);
    if (ret == -1) {
        return ".";
    }
    filepath[ret] = '\0';

    char* last_slash = strrchr(filepath, '/');
    if (last_slash) {
        last_slash[1] = '\0';
    }

    return path_t(filepath);
}
#endif

static bool filepath_is_readable(const path_t& path)
{
#if _WIN32
    FILE* fp = _wfopen(path.c_str(), L"rb");
#else // _WIN32
    FILE* fp = fopen(path.c_str(), "rb");
#endif // _WIN32
    if (!fp)
        return false;

    fclose(fp);
    return true;
}

static path_t sanitize_filepath(const path_t& path)
{
    if (filepath_is_readable(path))
        return path;

    return get_executable_directory() + path;
}

#endif // FILESYSTEM_UTILS_H
