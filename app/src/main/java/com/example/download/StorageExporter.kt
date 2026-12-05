package com.example.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.util.FormatUtils
import java.io.File
import java.io.FileInputStream

class StorageExporter(private val context: Context) {

    fun partialDir(): File = File(context.filesDir, "partial").apply { mkdirs() }

    fun completedPrivateDir(): File = File(context.filesDir, "downloads").apply { mkdirs() }

    fun mediaStudioDir(): File = File(context.filesDir, "media_studio").apply { mkdirs() }

    fun resolveConfinedFile(baseDir: File, relativeName: String): File {
        val safeName = FormatUtils.sanitizeFileName(relativeName)
        val baseCanonical = baseDir.canonicalFile
        val target = File(baseCanonical, safeName).canonicalFile
        val prefix = baseCanonical.path + File.separator
        require(target.path.startsWith(prefix)) {
            "Unsafe path outside app storage boundary"
        }
        return target
    }

    fun isConfinedPartialFile(file: File): Boolean = runCatching {
        val basePath = partialDir().canonicalFile.path + File.separator
        file.canonicalFile.path.startsWith(basePath)
    }.getOrDefault(false)

    fun createPartialFile(fileName: String): File {
        val safe = FormatUtils.sanitizeFileName(fileName)
        return resolveConfinedFile(partialDir(), "${System.currentTimeMillis()}_$safe.part")
    }

    fun exportCompletedFile(tempFile: File, fileName: String, mimeType: String): Uri {
        val safeName = FormatUtils.sanitizeFileName(fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/GNDownloader")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                runCatching {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(tempFile).use { input ->
                            input.copyTo(out, bufferSize = 64 * 1024)
                        }
                    }
                    val finishValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, finishValues, null, null)
                    tempFile.delete()
                    return uri
                }.onFailure {
                    resolver.delete(uri, null, null)
                }
            }
        }

        // Android 9 (API 28) or fallback: store in app downloads dir and expose via FileProvider
        var dest = File(completedPrivateDir(), safeName)
        if (dest.exists()) {
            val base = safeName.substringBeforeLast('.')
            val ext = safeName.substringAfterLast('.', "")
            val suffix = System.currentTimeMillis() % 10000
            val renamed = if (ext.isNotEmpty()) "${base}_$suffix.$ext" else "${base}_$suffix"
            dest = File(completedPrivateDir(), renamed)
        }
        tempFile.copyTo(dest, overwrite = true)
        tempFile.delete()
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
    }

    fun exportStudioOutput(tempFile: File, outputName: String, mimeType: String): Uri {
        val safeName = FormatUtils.sanitizeFileName(outputName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/GNDownloader/Studio")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                runCatching {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(tempFile).use { input ->
                            input.copyTo(out, bufferSize = 64 * 1024)
                        }
                    }
                    val finishValues = ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    }
                    resolver.update(uri, finishValues, null, null)
                    tempFile.delete()
                    return uri
                }.onFailure {
                    resolver.delete(uri, null, null)
                }
            }
        }

        val dest = File(mediaStudioDir(), safeName)
        tempFile.copyTo(dest, overwrite = true)
        tempFile.delete()
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
    }

    fun availableStorageBytes(): Long {
        return runCatching {
            val stat = StatFs(context.filesDir.absolutePath)
            stat.availableBytes
        }.getOrDefault(0L)
    }
}
