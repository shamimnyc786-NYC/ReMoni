package com.example.remotemonitor.viewer

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SnapshotSaver {
    fun saveJpeg(context: Context, jpegBytes: ByteArray, prefix: String): Pair<Boolean, String> {
        if (jpegBytes.isEmpty()) {
            return false to "No frame available to save"
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val filename = "RemoteMonitor_${prefix}_$stamp.jpg"

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/RemoteMonitor",
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore insert returned null")
                try {
                    val out = resolver.openOutputStream(uri)
                        ?: error("Could not open MediaStore output stream")
                    out.use {
                        it.write(jpegBytes)
                        it.flush()
                    }
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                true to "Saved $filename to Pictures/RemoteMonitor"
            } else {
                val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                    ?: context.filesDir
                val targetDir = File(baseDir, "RemoteMonitor").apply { mkdirs() }
                val outFile = File(targetDir, filename)
                FileOutputStream(outFile).use { out ->
                    out.write(jpegBytes)
                    out.flush()
                }
                true to "Saved ${outFile.name}"
            }
        }.getOrElse { e ->
            false to "Snapshot save failed: ${e.message ?: "unknown error"}"
        }
    }
}
