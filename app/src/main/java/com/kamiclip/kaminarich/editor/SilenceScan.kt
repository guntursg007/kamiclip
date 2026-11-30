package com.kamiclip.kaminarich.editor

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Measured silences in a media file, via ffmpeg `silencedetect` — the same
 * measurement the clipper's auto-cut trusts, exposed for the editor's
 * Buang Jeda tool. Pure detection: nothing here touches the timeline.
 */
object SilenceScan {

    data class Silence(val start: Double, val end: Double) {
        val duration: Double get() = end - start
    }

    /**
     * Scans the file's audio. [noiseDb] is the level below which audio counts
     * as silence; [minDuration] is the shortest silence worth reporting.
     * An empty list means no audio, no qualifying silence, or ffmpeg failed.
     */
    suspend fun scan(
        file: File,
        noiseDb: Double = -35.0,
        minDuration: Double = 0.5
    ): List<Silence> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext emptyList()
        val cmd = "-i \"${file.absolutePath}\" -af " +
                "silencedetect=noise=${noiseDb}dB:d=$minDuration -f null -"
        val session = try {
            FFmpegKit.execute(cmd)
        } catch (e: Exception) {
            return@withContext emptyList()
        }
        if (!ReturnCode.isSuccess(session.returnCode)) return@withContext emptyList()
        parse(session.allLogsAsString ?: "", minDuration)
    }

    /** Pairs silence_start / silence_end lines out of an ffmpeg log. */
    fun parse(log: String, minDuration: Double): List<Silence> {
        val starts = Regex("silence_start:\\s*([0-9.]+)").findAll(log)
            .map { it.groupValues[1].toDouble() }.toList()
        val ends = Regex("silence_end:\\s*([0-9.]+)").findAll(log)
            .map { it.groupValues[1].toDouble() }.toList()
        val out = mutableListOf<Silence>()
        for (i in starts.indices) {
            val e = ends.getOrNull(i) ?: continue
            if (e - starts[i] >= minDuration) out.add(Silence(starts[i], e))
        }
        return out
    }
}
