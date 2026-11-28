package com.githin.nikontransfer.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object LogSharing {
    /** Writes the log to a cache file and opens the share sheet with it attached. */
    fun share(context: Context, header: String, body: String) {
        val dir = File(context.cacheDir, "logs").apply { mkdirs() }
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val file = File(dir, "shutterlink-probe-$stamp.log")
        file.writeText(header + body + "\n")
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Shutterlink probe log $stamp")
            putExtra(Intent.EXTRA_TEXT, "Shutterlink probe log attached (${file.length() / 1024} KB).")
            clipData = ClipData.newRawUri(file.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share protocol log"))
    }

    fun copy(context: Context, header: String, body: String) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Shutterlink log", header + body))
    }
}
