package com.kamiclip.kaminarich

import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.ReturnCode
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * ffmpeg progress measured from the encoder itself.
 *
 * ffmpeg-kit reports processed media time through its statistics callback, so
 * percent = processed seconds / expected seconds. That is real progress, not a
 * guess based on "how many clips finished".
 */
object FfmpegProgress {

    /**
     * Runs [cmd] and reports the fraction of [expectedSeconds] that ffmpeg has
     * already encoded, throttled to whole percents so the UI does not thrash.
     */
    suspend fun run(
        cmd: String,
        expectedSeconds: Double,
        onFraction: (Double) -> Unit
    ): FFmpegSession = suspendCancellableCoroutine { cont ->
        var lastPct = -1
        val session = FFmpegKit.executeAsync(
            cmd,
            { s ->
                if (cont.isActive) cont.resume(s)
            },
            null,
            { stats ->
                if (expectedSeconds <= 0) return@executeAsync
                val done = stats.time / 1000.0
                val frac = (done / expectedSeconds).coerceIn(0.0, 0.999)
                val pct = (frac * 100).toInt()
                if (pct != lastPct) {
                    lastPct = pct
                    onFraction(frac)
                }
            }
        )
        cont.invokeOnCancellation { FFmpegKit.cancel(session.sessionId) }
    }

    fun ok(session: FFmpegSession): Boolean = ReturnCode.isSuccess(session.returnCode)
}
