package com.example.nativeengine

import java.io.File
import java.io.RandomAccessFile
import java.util.Base64

enum class MediaMagicType(val code: Int) {
    UNKNOWN(0),
    HTML(1),
    MP4(2),
    WEBM(3),
    MPEG_TS(4),
    AUDIO(5),
    HLS_PLAYLIST(6);

    companion object {
        fun fromCode(code: Int): MediaMagicType = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/**
 * Kotlin bridge to libgn_native_engine.so (C++17 POSIX + Base64 chunk transfer engine).
 * Falls back cleanly to pure JVM implementations when executed inside local JVM/Robolectric unit tests.
 */
object NativeTransferBridge {
    val isNativeLoaded: Boolean = try {
        System.loadLibrary("gn_native_engine")
        true
    } catch (_: Throwable) {
        false
    }

    private external fun nativeEngineBanner(): String
    private external fun nativePreallocateFile(path: String, sizeBytes: Long): Int
    private external fun nativeWriteChunk(path: String, offset: Long, data: ByteArray, length: Int): Long
    private external fun nativeDecodeBase64AndWrite(path: String, offset: Long, base64Chunk: String): Long
    private external fun nativeInspectHeaderMagic(header: ByteArray, length: Int): Int

    fun engineLabel(): String = if (isNativeLoaded) {
        runCatching { nativeEngineBanner() }.getOrDefault("C++17 Native Engine")
    } else {
        "JVM Stream Fallback"
    }

    fun preallocateFile(file: File, sizeBytes: Long): Boolean {
        file.parentFile?.mkdirs()
        if (isNativeLoaded) {
            return nativePreallocateFile(file.absolutePath, sizeBytes) == 0
        }
        return runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                if (sizeBytes > 0L) raf.setLength(sizeBytes)
            }
            true
        }.getOrDefault(false)
    }

    fun writeChunk(file: File, offset: Long, data: ByteArray, length: Int = data.size): Long {
        if (length <= 0) return 0L
        file.parentFile?.mkdirs()
        if (isNativeLoaded) {
            return nativeWriteChunk(file.absolutePath, offset, data, length)
        }
        return runCatching {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(offset.coerceAtLeast(0L))
                raf.write(data, 0, length)
            }
            length.toLong()
        }.getOrDefault(-1L)
    }

    fun decodeBase64AndWrite(file: File, offset: Long, base64Chunk: String): Long {
        if (base64Chunk.isEmpty()) return 0L
        file.parentFile?.mkdirs()
        if (isNativeLoaded) {
            return nativeDecodeBase64AndWrite(file.absolutePath, offset, base64Chunk)
        }
        return runCatching {
            val cleaned = base64Chunk.replace("\n", "").replace("\r", "")
            val decoded = if (cleaned.indexOf('-') >= 0 || cleaned.indexOf('_') >= 0) {
                Base64.getUrlDecoder().decode(cleaned)
            } else {
                Base64.getDecoder().decode(cleaned)
            }
            if (decoded.isEmpty()) return 0L
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(offset.coerceAtLeast(0L))
                raf.write(decoded)
            }
            decoded.size.toLong()
        }.getOrDefault(-1L)
    }

    fun inspectHeaderMagic(bytes: ByteArray, length: Int = bytes.size): MediaMagicType {
        if (bytes.isEmpty() || length <= 0) return MediaMagicType.UNKNOWN
        if (isNativeLoaded) {
            return MediaMagicType.fromCode(nativeInspectHeaderMagic(bytes, length.coerceAtMost(bytes.size)))
        }
        return inspectHeaderMagicJvm(bytes, length.coerceAtMost(bytes.size))
    }

    fun inspectFileMagic(file: File): MediaMagicType {
        if (!file.exists() || file.length() <= 0L) return MediaMagicType.UNKNOWN
        val buf = ByteArray(256)
        val read = runCatching {
            file.inputStream().use { it.read(buf) }
        }.getOrDefault(0)
        if (read <= 0) return MediaMagicType.UNKNOWN
        return inspectHeaderMagic(buf, read)
    }

    internal fun inspectHeaderMagicJvm(bytes: ByteArray, length: Int): MediaMagicType {
        val len = length.coerceAtMost(bytes.size)
        if (len <= 0) return MediaMagicType.UNKNOWN
        val headText = String(bytes, 0, len.coerceAtMost(96), Charsets.UTF_8)
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            .lowercase()
        if (headText.startsWith("#extm3u")) return MediaMagicType.HLS_PLAYLIST
        if (headText.startsWith("<!doctype html") ||
            headText.startsWith("<html") ||
            headText.startsWith("<head") ||
            headText.startsWith("<body") ||
            headText.startsWith("<script")
        ) return MediaMagicType.HTML

        if (len >= 8) {
            val box = String(bytes, 4, 4, Charsets.US_ASCII)
            if (box == "ftyp" || box == "moov" || box == "moof" || box == "sidx" || box == "styp") {
                return MediaMagicType.MP4
            }
        }
        if (len >= 4 &&
            (bytes[0].toInt() and 0xFF) == 0x1A &&
            (bytes[1].toInt() and 0xFF) == 0x45 &&
            (bytes[2].toInt() and 0xFF) == 0xDF &&
            (bytes[3].toInt() and 0xFF) == 0xA3
        ) return MediaMagicType.WEBM

        if ((len >= 189 && bytes[0].toInt() == 0x47 && bytes[188].toInt() == 0x47) ||
            (len >= 4 && bytes[0].toInt() == 0x47 && (bytes[1].toInt() and 0x40) != 0 && len < 189)
        ) return MediaMagicType.MPEG_TS

        if ((len >= 3 && String(bytes, 0, 3, Charsets.US_ASCII) == "ID3") ||
            (len >= 4 && String(bytes, 0, 4, Charsets.US_ASCII) in setOf("OggS", "fLaC", "RIFF")) ||
            (len >= 2 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xF0) == 0xF0)
        ) return MediaMagicType.AUDIO

        return MediaMagicType.UNKNOWN
    }
}
