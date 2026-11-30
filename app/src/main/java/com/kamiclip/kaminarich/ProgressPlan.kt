package com.kamiclip.kaminarich

/**
 * Monotonic progress across a multi-stage job.
 *
 * Each stage owns a slice of the 0-100 range. Within a stage the fraction comes
 * from real work (bytes downloaded, ffmpeg media time, clips processed), so the
 * bar moves smoothly and never jumps backwards when the stage changes.
 */
class ProgressPlan(private val stages: List<Stage>) {

    data class Stage(val name: String, val weight: Double)

    private var index = 0
    private var lastPct = 0

    val currentStage: String get() = stages.getOrElse(index) { stages.last() }.name

    private fun startOf(i: Int): Double {
        val total = stages.sumOf { it.weight }
        var acc = 0.0
        for (k in 0 until i) acc += stages[k].weight
        return if (total <= 0) 0.0 else acc / total * 100.0
    }

    private fun spanOf(i: Int): Double {
        val total = stages.sumOf { it.weight }
        return if (total <= 0) 0.0 else stages[i].weight / total * 100.0
    }

    /** Moves to the stage with this name and reports its start. */
    fun stage(name: String): Int {
        val i = stages.indexOfFirst { it.name == name }
        if (i >= 0) index = i
        return emit(0.0)
    }

    /** Reports [fraction] (0-1) of the current stage. */
    fun at(fraction: Double): Int = emit(fraction)

    /** Completes the current stage and moves to the next one. */
    fun next(): Int {
        if (index < stages.size - 1) index++
        return emit(0.0)
    }

    fun done(): Int {
        lastPct = 100
        return 100
    }

    private fun emit(fraction: Double): Int {
        val base = startOf(index)
        val span = spanOf(index)
        val pct = (base + span * fraction.coerceIn(0.0, 1.0)).toInt().coerceIn(0, 100)
        // Never go backwards: a later stage starting at 0 must not undo the bar.
        if (pct > lastPct) lastPct = pct
        return lastPct
    }
}
