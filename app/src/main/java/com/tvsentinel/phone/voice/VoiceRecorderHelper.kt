package com.tvsentinel.phone.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/**
 * Zero-leak AAC-LC voice recorder (32 kbps mono, <=60s).
 * Always deletes the temporary cache file immediately after reading bytes into RAM.
 */
class VoiceRecorderHelper(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var tempFile: File? = null

    @Volatile
    var isRecording: Boolean = false
        private set

    fun start(): Result<Unit> = runCatching {
        cancel()
        val f = File(context.cacheDir, "tvs_voice_tmp.m4a")
        if (f.exists()) f.delete()
        tempFile = f

        val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        recorder = mr
        mr.setAudioSource(MediaRecorder.AudioSource.MIC)
        mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        mr.setAudioEncodingBitRate(32_000)
        mr.setAudioSamplingRate(16_000)
        mr.setAudioChannels(1)
        mr.setMaxDuration(60_000)
        mr.setOutputFile(f.absolutePath)
        mr.prepare()
        mr.start()
        isRecording = true
    }.onFailure {
        cancel()
    }

    /** Stops recording, reads audio bytes into RAM, and immediately deletes the temp file. */
    fun stopAndReadBytes(): Result<ByteArray> = runCatching {
        val mr = recorder ?: error("Not recording")
        val f = tempFile ?: error("Missing audio buffer")
        try {
            mr.stop()
        } finally {
            try { mr.release() } catch (_: Exception) {}
            recorder = null
            isRecording = false
        }
        try {
            val bytes = if (f.exists()) f.readBytes() else ByteArray(0)
            require(bytes.isNotEmpty()) { "Recording too short" }
            bytes
        } finally {
            try { if (f.exists()) f.delete() } catch (_: Exception) {}
            tempFile = null
        }
    }.onFailure {
        cancel()
    }

    fun cancel() {
        recorder?.let { mr ->
            try { if (isRecording) mr.stop() } catch (_: Exception) {}
            try { mr.release() } catch (_: Exception) {}
        }
        recorder = null
        isRecording = false
        tempFile?.let { f ->
            try { if (f.exists()) f.delete() } catch (_: Exception) {}
        }
        tempFile = null
    }
}
