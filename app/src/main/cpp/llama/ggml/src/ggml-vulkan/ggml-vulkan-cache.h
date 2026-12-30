#pragma once

// Files that outlive the process, for faster starts: compiled shaders and the driver's pipeline cache. They live in
// the directory GGML_VK_CACHE_DIR, which has to be emptied when this library or its shaders change. Off without it.

#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

inline std::string ggml_vk_cache_path(const std::string & name) {
    const char * dir = getenv("GGML_VK_CACHE_DIR");
    return dir != nullptr && *dir ? std::string(dir) + "/" + name : "";
}

template <typename T>
std::vector<T> ggml_vk_cache_read(const std::string & path) {
    std::vector<T> out;
    if (FILE * f = path.empty() ? nullptr : fopen(path.c_str(), "rb")) {
        fseek(f, 0, SEEK_END);
        out.resize(ftell(f) / sizeof(T));
        rewind(f);
        if (fread(out.data(), sizeof(T), out.size(), f) != out.size()) {
            out.clear();
        }
        fclose(f);
    }
    return out;
}

// Complete or not at all, also when two threads write the same file.
inline void ggml_vk_cache_write(const std::string & path, const void * data, size_t size) {
    if (path.empty()) {
        return;
    }
    const std::string partial = path + "." + std::to_string((size_t) data);
    if (FILE * f = fopen(partial.c_str(), "wb")) {
        const bool ok = fwrite(data, 1, size, f) == size;
        if (fclose(f) != 0 || !ok || rename(partial.c_str(), path.c_str()) != 0) {
            remove(partial.c_str());
        }
    }
}
