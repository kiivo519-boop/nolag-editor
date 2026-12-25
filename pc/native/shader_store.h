#pragma once

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <map>
#include <mutex>
#include <string>
#include <vector>
#include "include/core/SkData.h"
#include "include/gpu/ganesh/GrContextOptions.h"

/**
 * The graphics programs that were built once, kept in memory for every engine of this run and in one file for the next runs. Without
 * them each effect stops the preview while its programs are built, every time a project is opened. The file belongs to one graphics
 * card and driver; anything that is not whole is thrown away.
 */
class ShaderStore final : public GrContextOptions::PersistentCache {
public:
    /** Never destroyed: engines may still draw while the app ends. */
    static ShaderStore& Get() { static auto* store = new ShaderStore; return *store; }

    void open(const std::string& path) {
        std::lock_guard<std::mutex> lock(fLock);
        fPath = path;
        fDevice.clear();
        fKept.clear();
        fBytes = 0;
        fChanged = false;
        fLoaded = 0;
    }

    /** Called before a graphics context for [device] is made. */
    void use(const std::string& device) {
        std::lock_guard<std::mutex> lock(fLock);
        if (device == fDevice) return;
        fDevice = device;
        fKept.clear();
        fBytes = 0;
        fChanged = false;
        if (!fPath.empty()) read();
        fLoaded = (int64_t)fKept.size();
    }

    sk_sp<SkData> load(const SkData& key) override {
        std::lock_guard<std::mutex> lock(fLock);
        auto it = fKept.find(std::string((const char*)key.data(), key.size()));
        if (it == fKept.end()) return nullptr;
        ++fFound;
        return it->second;
    }

    void store(const SkData& key, const SkData& data) override {
        std::lock_guard<std::mutex> lock(fLock);
        sk_sp<SkData>& kept = fKept[std::string((const char*)key.data(), key.size())];
        if (kept) fBytes -= kept->size();
        else ++fMade;
        kept = SkData::MakeWithCopy(data.data(), data.size());
        fBytes += data.size();
        fChanged = true;
    }
    void store(const SkData& key, const SkData& data, const SkString&) override { this->store(key, data); }

    bool changed() { std::lock_guard<std::mutex> lock(fLock); return fChanged; }

    /** Writes the file beside the old one and then puts it in its place, so that a power cut leaves one of the two. */
    bool save() {
        std::string bytes;
        std::string path;
        {
            std::lock_guard<std::mutex> lock(fLock);
            if (!fChanged || fPath.empty() || fDevice.empty() || fBytes > kMost) return false;
            bytes.reserve(fBytes + fKept.size() * 128 + 256);
            bytes.append(kMagic, sizeof kMagic);
            put(bytes, fDevice.data(), fDevice.size());
            for (const auto& [key, data] : fKept) { put(bytes, key.data(), key.size()); put(bytes, data->data(), data->size()); }
            const uint64_t sum = Sum(bytes.data(), bytes.size());
            bytes.append((const char*)&sum, sizeof sum);
            path = fPath;
            fChanged = false;
        }
        std::lock_guard<std::mutex> writing(fWriting);
        const std::filesystem::path to = Path(path), draft = Path(path + ".new");
        FILE* file = Open(draft, true);
        if (!file) return false;
        bool ok = fwrite(bytes.data(), 1, bytes.size(), file) == bytes.size();
        ok = fclose(file) == 0 && ok;
        std::error_code failed;
        if (ok) std::filesystem::rename(draft, to, failed);
        if (!ok || failed) { std::filesystem::remove(draft, failed); return false; }
        return true;
    }

    /** From the file, found since the start, built since the start, bytes held. */
    std::vector<int64_t> counts() { std::lock_guard<std::mutex> lock(fLock); return {fLoaded, fFound, fMade, (int64_t)fBytes}; }

private:
    static constexpr char kMagic[8] = {'S', 'M', 'G', 'P', 'U', '0', '1', '\n'};
    static constexpr size_t kMost = size_t(96) << 20;

    static void put(std::string& out, const void* data, size_t size) {
        const uint32_t n = (uint32_t)size;
        out.append((const char*)&n, sizeof n);
        out.append((const char*)data, size);
    }

    static uint64_t Sum(const void* data, size_t size) {
        uint64_t sum = 1469598103934665603ull;
        const auto* at = (const uint8_t*)data;
        for (; size >= 8; size -= 8, at += 8) { uint64_t word; memcpy(&word, at, 8); sum = (sum ^ word) * 1099511628211ull; sum ^= sum >> 29; }
        for (; size; --size, ++at) sum = (sum ^ *at) * 1099511628211ull;
        return sum;
    }

    static std::filesystem::path Path(const std::string& utf8) { return std::filesystem::path(std::u8string((const char8_t*)utf8.data(), utf8.size())); }

    static FILE* Open(const std::filesystem::path& path, bool write) {
#ifdef _WIN32
        return _wfopen(path.c_str(), write ? L"wb" : L"rb");
#else
        return fopen(path.c_str(), write ? "wb" : "rb");
#endif
    }

    void read() {
        const std::filesystem::path path = Path(fPath);
        std::error_code failed;
        const uintmax_t size = std::filesystem::file_size(path, failed);
        if (failed || size < sizeof kMagic + 8 || size > kMost * 2) return;
        std::string bytes((size_t)size, '\0');
        FILE* file = Open(path, false);
        if (!file) return;
        const bool whole = fread(bytes.data(), 1, bytes.size(), file) == bytes.size();
        fclose(file);
        const size_t end = bytes.size() - 8;
        uint64_t sum = 0;
        memcpy(&sum, bytes.data() + end, sizeof sum);
        if (!whole || memcmp(bytes.data(), kMagic, sizeof kMagic) != 0 || sum != Sum(bytes.data(), end)) return;
        size_t at = sizeof kMagic;
        const auto next = [&](const char** data, size_t* length) {
            uint32_t n = 0;
            if (end - at < sizeof n) return false;
            memcpy(&n, bytes.data() + at, sizeof n);
            at += sizeof n;
            if (end - at < n) return false;
            *data = bytes.data() + at;
            *length = n;
            at += n;
            return true;
        };
        const char *key = nullptr, *data = nullptr;
        size_t keySize = 0, dataSize = 0;
        if (!next(&key, &keySize) || std::string(key, keySize) != fDevice) return;
        while (at < end && next(&key, &keySize) && next(&data, &dataSize)) {
            fKept[std::string(key, keySize)] = SkData::MakeWithCopy(data, dataSize);
            fBytes += dataSize;
        }
    }

    std::mutex fLock, fWriting;
    std::string fPath, fDevice;
    std::map<std::string, sk_sp<SkData>> fKept;
    size_t fBytes = 0;
    bool fChanged = false;
    int64_t fLoaded = 0, fFound = 0, fMade = 0;
};
