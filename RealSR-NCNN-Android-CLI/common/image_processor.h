#ifndef IMAGE_PROCESSOR_H
#define IMAGE_PROCESSOR_H

#include "filesystem_utils.h"
#include <vector>
#include <set>
#include <ctime>
#include <sstream>
#include <iomanip>

// 非 Windows: create_directory_recursive 走系统 API, 不再经过 shell。
// C++17 起用 std::filesystem;更早的标准(含未显式指定 CMAKE_CXX_STANDARD 的旧工具链)
// 退回 POSIX mkdir 递归, 保证本头文件被 C++11/14 编译单元包含时也不会编译失败。
#if defined(_WIN32)
#include <sys/stat.h>
#endif
#if !defined(_WIN32)
#include <cerrno>
#include <sys/stat.h>   // mkdir(0777) — C++11/14 回退分支显式依赖, 不靠其它头的传递包含
#if defined(__cplusplus) && __cplusplus >= 201703L
#include <filesystem>
#endif
#endif

struct ImageFile {
    path_t relative_path;
    path_t input_abs_path;
    path_t output_abs_path;
};

#if _WIN32
static const std::set<path_t> SUPPORTED_DECODE_EXTENSIONS = {
    PATHSTR("jpg"), PATHSTR("jpeg"),
    PATHSTR("png"),
    PATHSTR("bmp"),
    PATHSTR("webp"),
    PATHSTR("tif"), PATHSTR("tiff")
};

static const std::set<path_t> SUPPORTED_ENCODE_EXTENSIONS = {
    PATHSTR("png"),
    PATHSTR("jpg"), PATHSTR("jpeg"),
    PATHSTR("webp"),
    PATHSTR("bmp"),
    PATHSTR("tif"), PATHSTR("tiff")
};
#else
static const std::set<path_t> SUPPORTED_DECODE_EXTENSIONS = {
    PATHSTR("jpg"), PATHSTR("jpeg"),
    PATHSTR("png"),
    PATHSTR("bmp"),
    PATHSTR("webp"),
    PATHSTR("tif"), PATHSTR("tiff")
};

static const std::set<path_t> SUPPORTED_ENCODE_EXTENSIONS = {
    PATHSTR("png"),
    PATHSTR("jpg"), PATHSTR("jpeg"),
    PATHSTR("webp"),
    PATHSTR("bmp"),
    PATHSTR("tif"), PATHSTR("tiff")
};
#endif

static bool is_supported_decode_format(const path_t& ext) {
    path_t lower_ext = ext;
    std::transform(lower_ext.begin(), lower_ext.end(), lower_ext.begin(), ::tolower);
    return SUPPORTED_DECODE_EXTENSIONS.find(lower_ext) != SUPPORTED_DECODE_EXTENSIONS.end();
}

static bool is_supported_encode_format(const path_t& ext) {
    path_t lower_ext = ext;
    std::transform(lower_ext.begin(), lower_ext.end(), lower_ext.begin(), ::tolower);
    return SUPPORTED_ENCODE_EXTENSIONS.find(lower_ext) != SUPPORTED_ENCODE_EXTENSIONS.end();
}

static path_t apply_name_pattern(const path_t& pattern,
                                  const path_t& name_noext,
                                  const path_t& prog_name,
                                  int index,
                                  const path_t& ts_timestamp,
                                  const path_t& ts_datetime,
                                  const path_t& ts_date,
                                  const path_t& ts_time)
{
    path_t result = pattern;
    path_t index_str;
    {
#if _WIN32
        wchar_t buf[32];
        swprintf(buf, 32, L"%d", index);
        index_str = buf;
#else
        char buf[32];
        sprintf(buf, "%d", index);
        index_str = buf;
#endif
    }
    size_t pos = 0;
    while ((pos = result.find(PATHSTR("{name}"), pos)) != path_t::npos)
        result.replace(pos, 6, name_noext);
    pos = 0;
    while ((pos = result.find(PATHSTR("{prog}"), pos)) != path_t::npos)
        result.replace(pos, 6, prog_name);
    pos = 0;
    while ((pos = result.find(PATHSTR("{index}"), pos)) != path_t::npos)
        result.replace(pos, 7, index_str);
    pos = 0;
    while ((pos = result.find(PATHSTR("{timestamp}"), pos)) != path_t::npos)
        result.replace(pos, 11, ts_timestamp);
    pos = 0;
    while ((pos = result.find(PATHSTR("{datetime}"), pos)) != path_t::npos)
        result.replace(pos, 10, ts_datetime);
    pos = 0;
    while ((pos = result.find(PATHSTR("{date}"), pos)) != path_t::npos)
        result.replace(pos, 6, ts_date);
    pos = 0;
    while ((pos = result.find(PATHSTR("{time}"), pos)) != path_t::npos)
        result.replace(pos, 6, ts_time);
    return result;
}

static void list_directory_recursive(const path_t& dirpath,
                                      std::vector<ImageFile>& image_files,
                                      const path_t& base_input_dir,
                                      const path_t& base_output_dir,
                                      const path_t& output_format,
                                      const path_t& name_pattern,
                                      const path_t& prog_name,
                                      int& file_index,
                                      const path_t& ts_timestamp,
                                      const path_t& ts_datetime,
                                      const path_t& ts_date,
                                      const path_t& ts_time,
                                      const path_t& current_relative = path_t())
{
#if _WIN32
    _WDIR* dir = _wopendir(dirpath.c_str());
    if (!dir) return;

    struct _wdirent* ent = 0;
    while ((ent = _wreaddir(dir)))
    {
        path_t name(ent->d_name);
        if (name == PATHSTR(".") || name == PATHSTR(".."))
            continue;

        path_t full_path = dirpath + PATHSTR('\\') + name;
        path_t rel_path = current_relative.empty() ? name : current_relative + PATHSTR('\\') + name;

        DWORD attr = GetFileAttributesW(full_path.c_str());
        if (attr == INVALID_FILE_ATTRIBUTES)
            continue;

        if (attr & FILE_ATTRIBUTE_DIRECTORY)
        {
            list_directory_recursive(full_path, image_files, base_input_dir, base_output_dir, output_format, name_pattern, prog_name, file_index, ts_timestamp, ts_datetime, ts_date, ts_time, rel_path);
        }
        else
        {
            path_t ext = get_file_extension(name);
            if (!is_supported_decode_format(ext))
                continue;

            ImageFile img;
            img.relative_path = rel_path;
            img.input_abs_path = full_path;

            path_t name_noext = get_file_name_without_extension(name);
            file_index++;
            path_t out_name = apply_name_pattern(name_pattern, name_noext, prog_name, file_index, ts_timestamp, ts_datetime, ts_date, ts_time) + PATHSTR('.') + (output_format.empty() ? ext : output_format);

            img.output_abs_path = base_output_dir + PATHSTR('\\') + (current_relative.empty() ? out_name : current_relative + PATHSTR('\\') + out_name);

            image_files.push_back(img);
        }
    }

    _wclosedir(dir);
#else
    DIR* dir = opendir(dirpath.c_str());
    if (!dir) return;

    struct dirent* ent = 0;
    while ((ent = readdir(dir)))
    {
        path_t name(ent->d_name);
        if (name == PATHSTR(".") || name == PATHSTR(".."))
            continue;

        path_t full_path = dirpath + PATHSTR('/') + name;
        path_t rel_path = current_relative.empty() ? name : current_relative + PATHSTR('/') + name;

        struct stat st;
        if (stat(full_path.c_str(), &st) != 0)
            continue;

        if (S_ISDIR(st.st_mode))
        {
            list_directory_recursive(full_path, image_files, base_input_dir, base_output_dir, output_format, name_pattern, prog_name, file_index, ts_timestamp, ts_datetime, ts_date, ts_time, rel_path);
        }
        else
        {
            path_t ext = get_file_extension(name);
            if (!is_supported_decode_format(ext))
                continue;

            ImageFile img;
            img.relative_path = rel_path;
            img.input_abs_path = full_path;

            path_t name_noext = get_file_name_without_extension(name);
            file_index++;
            path_t out_name = apply_name_pattern(name_pattern, name_noext, prog_name, file_index, ts_timestamp, ts_datetime, ts_date, ts_time) + PATHSTR('.') + (output_format.empty() ? ext : output_format);

            img.output_abs_path = base_output_dir + PATHSTR('/') + (current_relative.empty() ? out_name : current_relative + PATHSTR('/') + out_name);

            image_files.push_back(img);
        }
    }

    closedir(dir);
#endif
}

#if _WIN32
static int create_directory_recursive(const path_t& dirpath)
{
    if (dirpath.empty()) return -1;

    size_t pos = 0;
    do
    {
        pos = dirpath.find_first_of(PATHSTR("\\/"), pos + 1);
        path_t sub = (pos == path_t::npos) ? dirpath : dirpath.substr(0, pos);

        DWORD attr = GetFileAttributesW(sub.c_str());
        if (attr == INVALID_FILE_ATTRIBUTES)
        {
            BOOL ret = CreateDirectoryW(sub.c_str(), NULL);
            if (!ret) return -1;
        }
        else if (!(attr & FILE_ATTRIBUTE_DIRECTORY))
        {
            return -1;
        }
    } while (pos != path_t::npos);

    return 0;
}
#else
static int create_directory_recursive(const path_t& dirpath)
{
    if (dirpath.empty()) return -1;

    // 原实现是 system("mkdir -p \"<dirpath>\""): 目录名里的双引号会破坏引号边界,
    // 分号/$()/反引号则会被 shell 执行(命令注入), 而含引号的合法路径也会直接失败。
    // 改为不经过 shell 的系统调用; 返回值契约不变(0 成功, 非 0 失败)。
#if defined(__cplusplus) && __cplusplus >= 201703L
    const std::filesystem::path p(dirpath);
    std::error_code ec;
    std::filesystem::create_directories(p, ec);
    // 已存在也算成功(等价 mkdir -p); 只有最终仍不是目录(如中间某级是普通文件)才判失败。
    std::error_code st_ec;
    if (!std::filesystem::is_directory(p, st_ec)) return -1;
    return 0;
#else
    // C++11/14 编译单元(未显式指定 CMAKE_CXX_STANDARD 的旧工具链): 逐级 mkdir, 等价 mkdir -p。
    size_t pos = 0;
    do
    {
        pos = dirpath.find('/', pos + 1);
        path_t sub = (pos == path_t::npos) ? dirpath : dirpath.substr(0, pos);
        // 0777 与 mkdir -p 一致(实际权限由 umask 决定)
        if (!sub.empty() && mkdir(sub.c_str(), 0777) != 0 && errno != EEXIST)
            return -1;
    } while (pos != path_t::npos);

    return 0;
#endif
}
#endif

// 返回已存在文件的稳定身份。批量模式要把每个输出与所有输入比较；先为输入建集合，
// 避免逐对打开文件造成 O(N²) 次文件系统访问。Windows 文件系统不提供文件索引时，
// 调用方会拒绝继续，避免用路径字符串漏掉硬链接或重解析点别名。
static bool get_file_identity_key(const path_t& path, path_t& key)
{
#if _WIN32
    HANDLE file = CreateFileW(path.c_str(), FILE_READ_ATTRIBUTES,
                              FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE,
                              nullptr, OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS, nullptr);
    if (file == INVALID_HANDLE_VALUE) return false;
    BY_HANDLE_FILE_INFORMATION info{};
    const BOOL ok = GetFileInformationByHandle(file, &info);
    CloseHandle(file);
    if (!ok) return false;

    if (info.nFileIndexHigh == 0 && info.nFileIndexLow == 0) return false;
    key = PATHSTR("I:") + std::to_wstring(info.dwVolumeSerialNumber) + PATHSTR(":") +
          std::to_wstring(info.nFileIndexHigh) + PATHSTR(":") +
          std::to_wstring(info.nFileIndexLow);
    return true;
#else
    struct stat info;
    if (stat(path.c_str(), &info) != 0) return false;
    key = PATHSTR("I:") + std::to_string(static_cast<unsigned long long>(info.st_dev)) + PATHSTR(":") +
          std::to_string(static_cast<unsigned long long>(info.st_ino));
    return true;
#endif
}

static int validate_no_input_overwrite(const std::vector<path_t>& input_files,
                                       const std::vector<path_t>& output_files)
{
    std::set<path_t> input_identities;
    for (size_t i = 0; i < input_files.size(); i++)
    {
        path_t identity;
        if (!get_file_identity_key(input_files[i], identity))
        {
#if _WIN32
            fwprintf(stderr, L"[err] unable to verify input file identity: %ls\n", input_files[i].c_str());
#else
            fprintf(stderr, "[err] unable to verify input file identity: %s\n", input_files[i].c_str());
#endif
            return -1;
        }
        input_identities.insert(identity);
    }

    for (size_t i = 0; i < output_files.size(); i++)
    {
        path_t identity;
        if (!get_file_identity_key(output_files[i], identity))
        {
#if _WIN32
            if (GetFileAttributesW(output_files[i].c_str()) == INVALID_FILE_ATTRIBUTES) continue;
            fwprintf(stderr, L"[err] unable to verify output file identity: %ls\n", output_files[i].c_str());
#else
            if (errno == ENOENT) continue;
            fprintf(stderr, "[err] unable to verify output file identity: %s\n", output_files[i].c_str());
#endif
            return -1;
        }
        if (input_identities.find(identity) == input_identities.end()) continue;
#if _WIN32
        fwprintf(stderr, L"[err] output would overwrite the input: %ls\n      use a different -o (another directory or file name)\n", output_files[i].c_str());
#else
        fprintf(stderr, "[err] output would overwrite the input: %s\n      use a different -o (another directory or file name)\n", output_files[i].c_str());
#endif
        return -1;
    }
    return 0;
}

static int prepare_output_paths(const std::vector<ImageFile>& image_files)
{
    for (size_t i = 0; i < image_files.size(); i++)
    {
        path_t out_dir;
        size_t last_sep = image_files[i].output_abs_path.find_last_of(PATHSTR("/\\"));
        if (last_sep != path_t::npos)
        {
            out_dir = image_files[i].output_abs_path.substr(0, last_sep);
        }

        if (!out_dir.empty() && !path_is_directory(out_dir))
        {
            int ret = create_directory_recursive(out_dir);
            if (ret != 0)
            {
#if _WIN32
                fwprintf(stderr, L"failed to create output directory %ls\n", out_dir.c_str());
#else
                fprintf(stderr, "failed to create output directory %s\n", out_dir.c_str());
#endif
                return ret;
            }
        }
    }
    return 0;
}

static int collect_input_output_files(const path_t& inputpath,
                                       const path_t& outputpath,
                                       const path_t& format,
                                       const path_t& name_pattern,
                                       const path_t& prog_name,
                                       std::vector<path_t>& input_files,
                                       std::vector<path_t>& output_files,
                                       bool validate_aliases = true)
{
    input_files.clear();
    output_files.clear();

    bool input_is_dir = path_is_directory(inputpath);

    if (input_is_dir)
    {
        path_t output_dir = outputpath;
        bool output_exists = path_is_directory(outputpath);

        if (!output_exists)
        {
            int ret = create_directory_recursive(output_dir);
            if (ret != 0)
            {
#if _WIN32
                fwprintf(stderr, L"failed to create output directory %ls\n", output_dir.c_str());
#else
                fprintf(stderr, "failed to create output directory %s\n", output_dir.c_str());
#endif
                return -1;
            }
        }

        path_t output_format = format;
        if (output_format.empty())
        {
            output_format = path_t();
        }

        int file_index = 0;
        std::time_t now = std::time(nullptr);
        std::tm* tm_now = std::localtime(&now);

        path_t ts_timestamp, ts_datetime, ts_date, ts_time;
        {
#if _WIN32
            wchar_t buf[64];
            swprintf(buf, 64, L"%lld", (long long)now);
            ts_timestamp = buf;
            swprintf(buf, 64, L"%04d%02d%02d_%02d%02d%02d",
                     tm_now->tm_year + 1900, tm_now->tm_mon + 1, tm_now->tm_mday,
                     tm_now->tm_hour, tm_now->tm_min, tm_now->tm_sec);
            ts_datetime = buf;
            swprintf(buf, 64, L"%04d%02d%02d",
                     tm_now->tm_year + 1900, tm_now->tm_mon + 1, tm_now->tm_mday);
            ts_date = buf;
            swprintf(buf, 64, L"%02d%02d%02d",
                     tm_now->tm_hour, tm_now->tm_min, tm_now->tm_sec);
            ts_time = buf;
#else
            char buf[64];
            sprintf(buf, "%lld", (long long)now);
            ts_timestamp = buf;
            sprintf(buf, "%04d%02d%02d_%02d%02d%02d",
                    tm_now->tm_year + 1900, tm_now->tm_mon + 1, tm_now->tm_mday,
                    tm_now->tm_hour, tm_now->tm_min, tm_now->tm_sec);
            ts_datetime = buf;
            sprintf(buf, "%04d%02d%02d",
                    tm_now->tm_year + 1900, tm_now->tm_mon + 1, tm_now->tm_mday);
            ts_date = buf;
            sprintf(buf, "%02d%02d%02d",
                    tm_now->tm_hour, tm_now->tm_min, tm_now->tm_sec);
            ts_time = buf;
#endif
        }

        std::vector<ImageFile> image_files;
        list_directory_recursive(inputpath, image_files, inputpath, output_dir, output_format, name_pattern, prog_name, file_index, ts_timestamp, ts_datetime, ts_date, ts_time);

        int ret = prepare_output_paths(image_files);
        if (ret != 0) return -1;

        for (size_t i = 0; i < image_files.size(); i++)
        {
            input_files.push_back(image_files[i].input_abs_path);
            output_files.push_back(image_files[i].output_abs_path);
        }

        if (input_files.empty())
        {
#if _WIN32
            fwprintf(stderr, L"no supported image files found in %ls\n", inputpath.c_str());
#else
            fprintf(stderr, "no supported image files found in %s\n", inputpath.c_str());
#endif
            return -1;
        }
    }
    else
    {
        path_t input_ext = get_file_extension(inputpath);
        if (!is_supported_decode_format(input_ext))
        {
#if _WIN32
            fwprintf(stderr, L"unsupported input format: %ls\n", input_ext.c_str());
#else
            fprintf(stderr, "unsupported input format: %s\n", input_ext.c_str());
#endif
            return -1;
        }

        path_t final_output = outputpath;
        // 尾部分隔符明确表示"目录": 这种路径往往还不存在, 旧实现把它当文件名,
        // 于是 -o out/ 拼出 "out/.png"(保存时 imwrite 失败), -o out/ 与已存在的
        // out/ 行为不一致。先按目录创建再拼接文件名。
        bool output_trailing_sep = !outputpath.empty() &&
            outputpath.find_last_of(PATHSTR("/\\")) == outputpath.size() - 1;
        bool output_is_dir = path_is_directory(outputpath) || output_trailing_sep;

        if (output_is_dir)
        {
            if (!path_is_directory(outputpath))
            {
                int ret = create_directory_recursive(outputpath);
                if (ret != 0)
                {
#if _WIN32
                    fwprintf(stderr, L"failed to create output directory %ls\n", outputpath.c_str());
#else
                    fprintf(stderr, "failed to create output directory %s\n", outputpath.c_str());
#endif
                    return -1;
                }
            }
            path_t input_name = inputpath;
            size_t last_sep = inputpath.find_last_of(PATHSTR("/\\"));
            if (last_sep != path_t::npos)
                input_name = inputpath.substr(last_sep + 1);

            path_t name_noext = get_file_name_without_extension(input_name);
            path_t out_ext = format.empty() ? input_ext : format;

#if _WIN32
            final_output = outputpath + PATHSTR('\\') + name_noext + PATHSTR('.') + out_ext;
#else
            final_output = outputpath + PATHSTR('/') + name_noext + PATHSTR('.') + out_ext;
#endif
        }
        else
        {
            path_t out_ext = get_file_extension(outputpath);
            if (out_ext.empty())
            {
                path_t effective_format = format.empty() ? input_ext : format;
                final_output = outputpath + PATHSTR('.') + effective_format;
            }
        }

        // 输出父目录不存在时自动创建(旧实现只在目录输入分支创建): 单文件
        // -o missing/out.png 会一路走到 imwrite 才失败, 报错发生在几十秒推理之后。
        size_t out_sep = final_output.find_last_of(PATHSTR("/\\"));
        if (out_sep != path_t::npos && out_sep > 0)
        {
            path_t out_dir = final_output.substr(0, out_sep);
            if (!path_is_directory(out_dir) && create_directory_recursive(out_dir) != 0)
            {
#if _WIN32
                fwprintf(stderr, L"failed to create output directory %ls\n", out_dir.c_str());
#else
                fprintf(stderr, "failed to create output directory %s\n", out_dir.c_str());
#endif
                return -1;
            }
        }

        input_files.push_back(inputpath);
        output_files.push_back(final_output);
    }

    // 某些调用方(目前只有 MNNSR 的显式 -f)会在收集后再改扩展名, 需等最终输出路径
    // 确定后检查; 其它调用方在此处即可完成验证。
    if (validate_aliases && validate_no_input_overwrite(input_files, output_files) != 0)
        return -1;

    return 0;
}

static int filter_files_by_size_threshold(std::vector<path_t>& input_files,
                                          std::vector<path_t>& output_files,
                                          long long size_threshold,
                                          int verbose)
{
    if (size_threshold <= 0) return 0;

    std::vector<path_t> filtered_input;
    std::vector<path_t> filtered_output;

    for (size_t i = 0; i < output_files.size(); i++)
    {
#if _WIN32
        struct _stat64 file_stat;
        if (_wstati64(output_files[i].c_str(), &file_stat) == 0)
        {
            if (file_stat.st_size >= size_threshold)
            {
                if (verbose)
                {
                    fwprintf(stderr, L"[skip] %ls -> %ls (exists, size=%lld bytes >= threshold)\n",
                              input_files[i].c_str(), output_files[i].c_str(), file_stat.st_size);
                }
                continue;
            }
        }
#else
        struct stat file_stat;
        if (stat(output_files[i].c_str(), &file_stat) == 0)
        {
            if (file_stat.st_size >= size_threshold)
            {
                if (verbose)
                {
                    fprintf(stderr, "[skip] %s -> %s (exists, size=%lld bytes >= threshold)\n",
                            input_files[i].c_str(), output_files[i].c_str(), (long long)file_stat.st_size);
                }
                continue;
            }
        }
#endif

        filtered_input.push_back(input_files[i]);
        filtered_output.push_back(output_files[i]);
    }

    input_files = filtered_input;
    output_files = filtered_output;

    return 0;
}

#endif // IMAGE_PROCESSOR_H
