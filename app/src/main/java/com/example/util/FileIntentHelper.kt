package com.example.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

object FileIntentHelper {
    private fun parseSafeContentUri(uriString: String?): Uri? {
        if (uriString.isNullOrBlank()) return null
        val uri = runCatching { Uri.parse(uriString.trim()) }.getOrNull() ?: return null
        return uri.takeIf { it.scheme.equals("content", ignoreCase = true) }
    }

    fun openUri(context: Context, uriString: String?, mimeType: String) {
        val uri = parseSafeContentUri(uriString)
        if (uri == null) {
            Toast.makeText(context, "Safe file URI unavailable.", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Open with"))
        }.onFailure {
            Toast.makeText(context, "No compatible app found to open this file.", Toast.LENGTH_SHORT).show()
        }
    }

    fun shareUri(context: Context, uriString: String?, mimeType: String) {
        val uri = parseSafeContentUri(uriString)
        if (uri == null) {
            Toast.makeText(context, "Safe file URI unavailable.", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(intent, "Share file").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            Toast.makeText(context, "Unable to share this file.", Toast.LENGTH_SHORT).show()
        }
    }
}
