package com.shamim.remotemonitor.viewer

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.shamim.remotemonitor.analysis.AmbientDriftEvent
import com.shamim.remotemonitor.analysis.AudioDsp
import com.shamim.remotemonitor.analysis.StructuredTranscriptEvent
import com.shamim.remotemonitor.protocol.ActivityLogEntry
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.protocol.WireMessage
import com.shamim.remotemonitor.storage.AtomicFileOps
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object MotionAndAudioExport {

    fun saveWavClip(
        context: Context,
        pcmSamples: ShortArray,
        prefix: String = "ambient",
        applyAmbientEnhancement: Boolean = true,
    ): Pair<Boolean, String> {
        if (pcmSamples.isEmpty()) {
            return false to "No ambient audio buffered yet"
        }
        val wavBytes = AudioDsp.encodeMonoWav16k(
            samples = pcmSamples,
            sampleRate = MonitorProtocol.AUDIO_SAMPLE_RATE,
            applyAmbientEnhancement = applyAmbientEnhancement,
        )
        val durationSec = pcmSamples.size.toFloat() / MonitorProtocol.AUDIO_SAMPLE_RATE.toFloat()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "RemoteMonitor_${prefix}_$stamp.wav"

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/RemoteMonitor")
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return false to "Could not create MediaStore audio entry"
                try {
                    val out = resolver.openOutputStream(uri)
                        ?: throw java.io.IOException("Could not write audio file")
                    out.use {
                        it.write(wavBytes)
                        it.flush()
                    }
                    values.clear()
                    values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                val durStr = String.format(Locale.US, "%.1fs", durationSec)
                true to "Saved $durStr WAV to Music/RemoteMonitor/$fileName"
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "RemoteMonitor")
                dir.mkdirs()
                val file = File(dir, fileName)
                AtomicFileOps.writeBytesAtomically(file, wavBytes)
                val durStr = String.format(Locale.US, "%.1fs", durationSec)
                true to "Saved $durStr WAV to ${file.name}"
            }
        } catch (e: Exception) {
            false to "WAV save failed: ${e.message ?: "error"}"
        }
    }

    fun exportSessionReport(
        context: Context,
        hostName: String,
        hostAddress: String,
        events: List<WireMessage.MonitorEvent>,
        logs: List<ActivityLogEntry>,
        structuredTranscripts: List<StructuredTranscriptEvent> = emptyList(),
        ambientDriftEvents: List<AmbientDriftEvent> = emptyList(),
    ): Pair<Boolean, String> {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val isoFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val fileName = "RemoteMonitor_Report_$stamp.md"

        val report = buildString {
            appendLine("# RemoteMonitor Session Report")
            appendLine()
            appendLine("- **Host:** $hostName ($hostAddress)")
            appendLine("- **Exported:** ${isoFmt.format(Date())}")
            appendLine("- **Timeline Events:** ${events.size}")
            appendLine("- **Structured Transcripts:** ${structuredTranscripts.size}")
            appendLine("- **Ambient Drift Alerts:** ${ambientDriftEvents.size}")
            appendLine()
            appendLine("## Sound, Speech & Motion Chronology")
            appendLine()
            if (events.isEmpty()) {
                appendLine("_No motion, sound, speech, or bookmark events recorded._")
            } else {
                for (ev in events.reversed()) {
                    val ts = timeFmt.format(Date(ev.timestampMs))
                    val extra = buildList {
                        if (ev.audioLevelDb > (AudioDsp.SILENCE_DB + 1f)) {
                            add(String.format(Locale.US, "%.1f dBFS", ev.audioLevelDb))
                        }
                        if (ev.motionScore > 0f) {
                            add(String.format(Locale.US, "%.1f%% motion", ev.motionScore))
                        }
                        if (ev.location.isNotBlank()) add(ev.location)
                    }.joinToString(" | ")
                    val suffix = if (extra.isNotBlank()) " _($extra)_" else ""
                    appendLine("- **[$ts] [${ev.type.label}] ${ev.title}** — ${ev.detail}$suffix")
                }
            }
            if (structuredTranscripts.isNotEmpty()) {
                val verifiedCount = structuredTranscripts.count { it.qualityFlag == com.shamim.remotemonitor.analysis.TranscriptQualityFlag.VERIFIED }
                val lowConfCount = structuredTranscripts.count { it.qualityFlag == com.shamim.remotemonitor.analysis.TranscriptQualityFlag.LOW_CONFIDENCE }
                val fallbackCount = structuredTranscripts.count { it.qualityFlag == com.shamim.remotemonitor.analysis.TranscriptQualityFlag.SUSPECTED_FALLBACK }
                val garbledCount = structuredTranscripts.count { it.qualityFlag == com.shamim.remotemonitor.analysis.TranscriptQualityFlag.GARBLED }
                appendLine()
                appendLine("## Structured Transcript JSONL (Path A Source/Speaker + Path B ASR)")
                appendLine()
                appendLine("- **Quality Breakdown:** Verified=$verifiedCount | LowConfidence=$lowConfCount | SuspectedFallback=$fallbackCount | Garbled=$garbledCount")
                appendLine()
                appendLine("```jsonl")
                for (st in structuredTranscripts.reversed()) {
                    appendLine(st.toJson())
                }
                appendLine("```")
            }
            if (ambientDriftEvents.isNotEmpty()) {
                appendLine()
                appendLine("## 3-Band FFT Ambient Drift Events (JSONL)")
                appendLine()
                appendLine("```jsonl")
                for (drift in ambientDriftEvents.reversed()) {
                    appendLine(drift.toJson())
                }
                appendLine("```")
            }
            appendLine()
            appendLine("## Recent Activity Log")
            appendLine()
            for (entry in logs.reversed()) {
                val ts = timeFmt.format(Date(entry.timestampMs))
                appendLine("- `[$ts]` **${entry.title}**: ${entry.detail}")
            }
        }

        return try {
            val bytes = report.toByteArray(Charsets.UTF_8)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Files.FileColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.Files.FileColumns.MIME_TYPE, "text/markdown")
                    put(
                        MediaStore.Files.FileColumns.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOCUMENTS}/RemoteMonitor",
                    )
                    put(MediaStore.Files.FileColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Files.getContentUri("external"), values)
                    ?: return false to "Could not create report entry"
                try {
                    val out = resolver.openOutputStream(uri)
                        ?: throw java.io.IOException("Could not write report")
                    out.use {
                        it.write(bytes)
                        it.flush()
                    }
                    values.clear()
                    values.put(MediaStore.Files.FileColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                true to "Exported to Documents/RemoteMonitor/$fileName"
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "RemoteMonitor")
                val file = File(dir, fileName)
                AtomicFileOps.writeBytesAtomically(file, bytes)
                true to "Exported to ${file.name}"
            }
        } catch (e: Exception) {
            false to "Report export failed: ${e.message ?: "error"}"
        }
    }

    /**
     * Exports a SHA-256 verified forensic WAV segment (and optional JSON metadata sidecar)
     * from private app storage to public `Music/RemoteMonitor/Forensic/` via MediaStore.
     */
    fun exportVerifiedForensicSegment(
        context: Context,
        wavFile: File,
        sidecarFile: File? = null,
    ): Pair<Boolean, String> {
        if (!wavFile.isFile || wavFile.length() <= 44L) {
            return false to "Verified forensic WAV file not found"
        }
        val fileName = wavFile.name
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
                    put(
                        MediaStore.Audio.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_MUSIC}/RemoteMonitor/Forensic",
                    )
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    ?: return false to "Could not create MediaStore forensic audio entry"
                try {
                    val out = resolver.openOutputStream(uri)
                        ?: throw java.io.IOException("Could not open MediaStore output stream")
                    out.use { dest ->
                        wavFile.inputStream().use { src -> src.copyTo(dest, bufferSize = 32 * 1024) }
                        dest.flush()
                    }
                    values.clear()
                    values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }

                // Best-effort export of matching JSON sidecar to Documents/RemoteMonitor/Forensic
                if (sidecarFile != null && sidecarFile.isFile) {
                    runCatching {
                        val jsonValues = ContentValues().apply {
                            put(MediaStore.Files.FileColumns.DISPLAY_NAME, sidecarFile.name)
                            put(MediaStore.Files.FileColumns.MIME_TYPE, "application/json")
                            put(
                                MediaStore.Files.FileColumns.RELATIVE_PATH,
                                "${Environment.DIRECTORY_DOCUMENTS}/RemoteMonitor/Forensic",
                            )
                            put(MediaStore.Files.FileColumns.IS_PENDING, 1)
                        }
                        val jsonUri = resolver.insert(MediaStore.Files.getContentUri("external"), jsonValues)
                        if (jsonUri != null) {
                            try {
                                val dest = resolver.openOutputStream(jsonUri)
                                    ?: throw java.io.IOException("Could not open MediaStore sidecar stream")
                                dest.use { out ->
                                    sidecarFile.inputStream().use { src -> src.copyTo(out) }
                                    out.flush()
                                }
                                jsonValues.clear()
                                jsonValues.put(MediaStore.Files.FileColumns.IS_PENDING, 0)
                                resolver.update(jsonUri, jsonValues, null, null)
                            } catch (t: Throwable) {
                                runCatching { resolver.delete(jsonUri, null, null) }
                                throw t
                            }
                        }
                    }
                }
                true to "Exported $fileName to Music/RemoteMonitor/Forensic/"
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "RemoteMonitor/Forensic")
                val destWav = File(dir, fileName)
                AtomicFileOps.writeBytesAtomically(destWav, wavFile.readBytes())
                if (sidecarFile != null && sidecarFile.isFile) {
                    runCatching {
                        AtomicFileOps.writeBytesAtomically(
                            File(dir, sidecarFile.name),
                            sidecarFile.readBytes(),
                        )
                    }
                }
                true to "Exported $fileName to ${dir.name}/$fileName"
            }
        } catch (e: Exception) {
            false to "Forensic export failed: ${e.message ?: "error"}"
        }
    }

    /**
     * Exports an on-demand diagnostic bundle combining the Viewer [com.shamim.remotemonitor.diagnostics.DiagnosticSnapshot]
     * and optional latest Host diagnostic JSON payload to `Documents/RemoteMonitor/`.
     */
    fun exportDiagnosticBundle(
        context: Context,
        hostName: String,
        viewerSnapshot: com.shamim.remotemonitor.diagnostics.DiagnosticSnapshot,
        hostSnapshotJson: String? = null,
    ): Pair<Boolean, String> {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val isoFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val fileName = "RemoteMonitor_Diagnostics_$stamp.md"

        val bundle = buildString(4096) {
            appendLine("# RemoteMonitor On-Demand Diagnostic Bundle")
            appendLine()
            appendLine("- **Host:** $hostName")
            appendLine("- **Generated:** ${isoFmt.format(Date())}")
            appendLine()
            appendLine("## Viewer Snapshot (Summary)")
            appendLine()
            appendLine("```text")
            appendLine(viewerSnapshot.toReadableReport().trimEnd())
            appendLine("```")
            appendLine()
            appendLine("## Viewer Snapshot (JSON)")
            appendLine()
            appendLine("```json")
            appendLine(viewerSnapshot.toJson())
            appendLine("```")
            if (!hostSnapshotJson.isNullOrBlank()) {
                appendLine()
                appendLine("## Host Snapshot (JSON)")
                appendLine()
                appendLine("```json")
                appendLine(hostSnapshotJson.trim())
                appendLine("```")
            }
        }

        return try {
            val bytes = bundle.toByteArray(Charsets.UTF_8)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Files.FileColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.Files.FileColumns.MIME_TYPE, "text/markdown")
                    put(
                        MediaStore.Files.FileColumns.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOCUMENTS}/RemoteMonitor",
                    )
                    put(MediaStore.Files.FileColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Files.getContentUri("external"), values)
                    ?: return false to "Could not create diagnostic bundle entry"
                try {
                    val out = resolver.openOutputStream(uri)
                        ?: throw java.io.IOException("Could not write diagnostic bundle")
                    out.use {
                        it.write(bytes)
                        it.flush()
                    }
                    values.clear()
                    values.put(MediaStore.Files.FileColumns.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                } catch (t: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                true to "Diagnostics saved to Documents/RemoteMonitor/$fileName"
            } else {
                val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "RemoteMonitor")
                val file = File(dir, fileName)
                AtomicFileOps.writeBytesAtomically(file, bytes)
                true to "Diagnostics saved to ${file.name}"
            }
        } catch (e: Exception) {
            false to "Diagnostic export failed: ${e.message ?: "error"}"
        }
    }
}
