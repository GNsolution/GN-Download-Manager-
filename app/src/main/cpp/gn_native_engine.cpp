#include <jni.h>
#include <android/log.h>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <cerrno>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

#define LOG_TAG "GnNativeEngine"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr int MAGIC_UNKNOWN = 0;
constexpr int MAGIC_HTML = 1;
constexpr int MAGIC_MP4 = 2;
constexpr int MAGIC_WEBM = 3;
constexpr int MAGIC_MPEG_TS = 4;
constexpr int MAGIC_AUDIO = 5;
constexpr int MAGIC_HLS_PLAYLIST = 6;

const int8_t* base64LookupTable() {
    static int8_t table[256];
    static bool initialized = false;
    if (!initialized) {
        std::memset(table, -1, sizeof(table));
        for (int i = 'A'; i <= 'Z'; ++i) table[i] = static_cast<int8_t>(i - 'A');
        for (int i = 'a'; i <= 'z'; ++i) table[i] = static_cast<int8_t>(26 + i - 'a');
        for (int i = '0'; i <= '9'; ++i) table[i] = static_cast<int8_t>(52 + i - '0');
        table[static_cast<unsigned char>('+')] = 62;
        table[static_cast<unsigned char>('-')] = 62; // URL-safe support
        table[static_cast<unsigned char>('/')] = 63;
        table[static_cast<unsigned char>('_')] = 63; // URL-safe support
        initialized = true;
    }
    return table;
}

bool pwriteAll(int fd, const uint8_t* buf, size_t len, off64_t offset) {
    size_t totalWritten = 0;
    while (totalWritten < len) {
        ssize_t written = pwrite64(
            fd,
            buf + totalWritten,
            len - totalWritten,
            offset + static_cast<off64_t>(totalWritten)
        );
        if (written < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (written == 0) return false;
        totalWritten += static_cast<size_t>(written);
    }
    return true;
}

bool decodeBase64ToVector(const char* input, size_t len, std::vector<uint8_t>& out) {
    const int8_t* table = base64LookupTable();
    out.clear();
    out.reserve((len * 3) / 4 + 4);

    uint32_t val = 0;
    int valBits = -8;
    for (size_t i = 0; i < len; ++i) {
        unsigned char c = static_cast<unsigned char>(input[i]);
        if (c == '=') break;
        if (c == ' ' || c == '\n' || c == '\r' || c == '\t') continue;
        int8_t d = table[c];
        if (d < 0) return false;
        val = (val << 6) + static_cast<uint32_t>(d);
        valBits += 6;
        if (valBits >= 0) {
            out.push_back(static_cast<uint8_t>((val >> valBits) & 0xFF));
            valBits -= 8;
        }
    }
    return true;
}

bool startsWithAsciiCaseInsensitive(const uint8_t* data, size_t len, size_t offset, const char* needle) {
    size_t nLen = std::strlen(needle);
    if (offset + nLen > len) return false;
    for (size_t i = 0; i < nLen; ++i) {
        uint8_t c = data[offset + i];
        if (c >= 'A' && c <= 'Z') c = static_cast<uint8_t>(c - 'A' + 'a');
        char nc = needle[i];
        if (nc >= 'A' && nc <= 'Z') nc = static_cast<char>(nc - 'A' + 'a');
        if (c != static_cast<uint8_t>(nc)) return false;
    }
    return true;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_example_nativeengine_NativeTransferBridge_nativeEngineBanner(
        JNIEnv* env,
        jobject /* thiz */) {
    return env->NewStringUTF("C++17 POSIX + Base64 Stream Engine");
}

JNIEXPORT jint JNICALL
Java_com_example_nativeengine_NativeTransferBridge_nativePreallocateFile(
        JNIEnv* env,
        jobject /* thiz */,
        jstring jPath,
        jlong sizeBytes) {
    if (jPath == nullptr) return -EINVAL;
    const char* path = env->GetStringUTFChars(jPath, nullptr);
    if (path == nullptr) return -ENOMEM;

    int fd = open(path, O_CREAT | O_RDWR, 0644);
    int result = 0;
    if (fd < 0) {
        result = -errno;
        LOGE("nativePreallocateFile open failed (%s): %s", path, std::strerror(errno));
    } else if (sizeBytes > 0) {
        if (ftruncate64(fd, static_cast<off64_t>(sizeBytes)) != 0) {
            result = -errno;
            LOGE("nativePreallocateFile ftruncate failed: %s", std::strerror(errno));
        }
        close(fd);
    } else {
        close(fd);
    }

    env->ReleaseStringUTFChars(jPath, path);
    return static_cast<jint>(result);
}

JNIEXPORT jlong JNICALL
Java_com_example_nativeengine_NativeTransferBridge_nativeWriteChunk(
        JNIEnv* env,
        jobject /* thiz */,
        jstring jPath,
        jlong offset,
        jbyteArray jData,
        jint length) {
    if (jPath == nullptr || jData == nullptr || length < 0) return -EINVAL;
    if (length == 0) return 0;

    const char* path = env->GetStringUTFChars(jPath, nullptr);
    if (path == nullptr) return -ENOMEM;

    jbyte* rawBytes = env->GetByteArrayElements(jData, nullptr);
    if (rawBytes == nullptr) {
        env->ReleaseStringUTFChars(jPath, path);
        return -ENOMEM;
    }

    int fd = open(path, O_CREAT | O_WRONLY, 0644);
    jlong result;
    if (fd < 0) {
        result = -errno;
        LOGE("nativeWriteChunk open failed (%s): %s", path, std::strerror(errno));
    } else {
        if (pwriteAll(fd, reinterpret_cast<const uint8_t*>(rawBytes), static_cast<size_t>(length), static_cast<off64_t>(offset))) {
            result = static_cast<jlong>(length);
        } else {
            result = -errno;
            LOGE("nativeWriteChunk pwrite failed: %s", std::strerror(errno));
        }
        close(fd);
    }

    env->ReleaseByteArrayElements(jData, rawBytes, JNI_ABORT);
    env->ReleaseStringUTFChars(jPath, path);
    return result;
}

JNIEXPORT jlong JNICALL
Java_com_example_nativeengine_NativeTransferBridge_nativeDecodeBase64AndWrite(
        JNIEnv* env,
        jobject /* thiz */,
        jstring jPath,
        jlong offset,
        jstring jBase64) {
    if (jPath == nullptr || jBase64 == nullptr) return -EINVAL;
    const char* path = env->GetStringUTFChars(jPath, nullptr);
    if (path == nullptr) return -ENOMEM;

    const char* b64 = env->GetStringUTFChars(jBase64, nullptr);
    if (b64 == nullptr) {
        env->ReleaseStringUTFChars(jPath, path);
        return -ENOMEM;
    }
    jsize b64Len = env->GetStringUTFLength(jBase64);

    std::vector<uint8_t> decoded;
    jlong result;
    if (!decodeBase64ToVector(b64, static_cast<size_t>(b64Len), decoded)) {
        result = -EINVAL;
    } else if (decoded.empty()) {
        result = 0;
    } else {
        int fd = open(path, O_CREAT | O_WRONLY, 0644);
        if (fd < 0) {
            result = -errno;
            LOGE("nativeDecodeBase64AndWrite open failed (%s): %s", path, std::strerror(errno));
        } else {
            if (pwriteAll(fd, decoded.data(), decoded.size(), static_cast<off64_t>(offset))) {
                result = static_cast<jlong>(decoded.size());
            } else {
                result = -errno;
                LOGE("nativeDecodeBase64AndWrite pwrite failed: %s", std::strerror(errno));
            }
            close(fd);
        }
    }

    env->ReleaseStringUTFChars(jBase64, b64);
    env->ReleaseStringUTFChars(jPath, path);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_example_nativeengine_NativeTransferBridge_nativeInspectHeaderMagic(
        JNIEnv* env,
        jobject /* thiz */,
        jbyteArray jHeader,
        jint length) {
    if (jHeader == nullptr || length <= 0) return MAGIC_UNKNOWN;
    jsize arrLen = env->GetArrayLength(jHeader);
    size_t len = static_cast<size_t>(length < arrLen ? length : arrLen);
    if (len == 0) return MAGIC_UNKNOWN;

    jbyte* raw = env->GetByteArrayElements(jHeader, nullptr);
    if (raw == nullptr) return MAGIC_UNKNOWN;
    const uint8_t* data = reinterpret_cast<const uint8_t*>(raw);

    int magic = MAGIC_UNKNOWN;

    // Trim UTF-8 BOM + whitespace for text-based checks
    size_t start = 0;
    if (len >= 3 && data[0] == 0xEF && data[1] == 0xBB && data[2] == 0xBF) {
        start = 3;
    }
    while (start < len && (data[start] == ' ' || data[start] == '\t' || data[start] == '\r' || data[start] == '\n')) {
        ++start;
    }

    if (startsWithAsciiCaseInsensitive(data, len, start, "#extm3u")) {
        magic = MAGIC_HLS_PLAYLIST;
    } else if (
        startsWithAsciiCaseInsensitive(data, len, start, "<!doctype html") ||
        startsWithAsciiCaseInsensitive(data, len, start, "<html") ||
        startsWithAsciiCaseInsensitive(data, len, start, "<head") ||
        startsWithAsciiCaseInsensitive(data, len, start, "<body") ||
        startsWithAsciiCaseInsensitive(data, len, start, "<script")
    ) {
        magic = MAGIC_HTML;
    } else if (len >= 8 && std::memcmp(data + 4, "ftyp", 4) == 0) {
        magic = MAGIC_MP4;
    } else if (len >= 8 && (
        std::memcmp(data + 4, "moov", 4) == 0 ||
        std::memcmp(data + 4, "moof", 4) == 0 ||
        std::memcmp(data + 4, "sidx", 4) == 0 ||
        std::memcmp(data + 4, "styp", 4) == 0
    )) {
        magic = MAGIC_MP4;
    } else if (len >= 4 && data[0] == 0x1A && data[1] == 0x45 && data[2] == 0xDF && data[3] == 0xA3) {
        magic = MAGIC_WEBM;
    } else if ((len >= 189 && data[0] == 0x47 && data[188] == 0x47) ||
               (len >= 4 && data[0] == 0x47 && (data[1] & 0x40) != 0 && len < 189)) {
        magic = MAGIC_MPEG_TS;
    } else if (
        (len >= 3 && std::memcmp(data, "ID3", 3) == 0) ||
        (len >= 4 && std::memcmp(data, "OggS", 4) == 0) ||
        (len >= 4 && std::memcmp(data, "fLaC", 4) == 0) ||
        (len >= 4 && std::memcmp(data, "RIFF", 4) == 0) ||
        (len >= 2 && data[0] == 0xFF && (data[1] & 0xF0) == 0xF0)
    ) {
        magic = MAGIC_AUDIO;
    }

    env->ReleaseByteArrayElements(jHeader, raw, JNI_ABORT);
    return magic;
}

} // extern "C"
