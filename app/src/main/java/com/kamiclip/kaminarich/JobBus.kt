package com.kamiclip.kaminarich

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Single source of truth for the running job. Lives in the process, so the
 * activity can be destroyed (user leaves the app) and re-attach later while the
 * foreground service keeps working.
 */
object JobBus {

    enum class Kind { IDLE, FETCH, ANALYZE, RENDER }

    data class State(
        val kind: Kind = Kind.IDLE,
        val busy: Boolean = false,
        val stage: String = "",
        val progress: Int = -1,
        val logs: List<String> = emptyList(),
        val error: String? = null,
        val source: VideoSource? = null,
        val transcript: String = "",
        val clips: List<ClipSegment> = emptyList(),
        /** What the AI recommends the user render, filled after analysis. */
        val advice: DurationAdvice.Advice? = null,
        /** Which budget the user picked for the next render. */
        val choice: DurationAdvice.Choice = DurationAdvice.Choice.REQUESTED,
        /** Clips the strict rule could not produce. 0 means the count was met. */
        val strictShortfall: Int = 0,
        /** Non-null when the last analysis was an auto cut. */
        val autoCut: AutoCutter.Plan? = null,
        /** Stitched result. Carries the real path and a playable URI. */
        val output: ClipFile? = null,
        /** One file per clip, ready to publish individually. */
        val outputs: List<ClipFile> = emptyList(),
        /** Active persistent project, null before the first fetch/import. */
        val projectId: String? = null,
        val projectName: String = ""
    )

    private const val MAX_LOGS = 80

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun begin(kind: Kind, stage: String) {
        _state.update {
            it.copy(kind = kind, busy = true, stage = stage, progress = 0, error = null)
        }
    }

    fun stage(text: String, pct: Int = -1) {
        _state.update { it.copy(stage = text, progress = pct) }
    }

    fun progress(pct: Int, stage: String? = null) {
        _state.update {
            it.copy(progress = pct.coerceIn(0, 100), stage = stage ?: it.stage)
        }
    }

    fun log(msg: String) {
        _state.update {
            val list = (it.logs + msg)
            it.copy(logs = if (list.size > MAX_LOGS) list.takeLast(MAX_LOGS) else list)
        }
    }

    fun fail(msg: String) {
        _state.update {
            it.copy(
                busy = false, stage = Lang.s(R.string.stage_failed),
                progress = 0, error = msg, kind = Kind.IDLE
            )
        }
    }

    fun finishFetch(
        source: VideoSource, transcript: String,
        projectId: String? = null, projectName: String = ""
    ) {
        _state.update {
            it.copy(
                busy = false, kind = Kind.IDLE, progress = 100,
                stage = Lang.s(R.string.stage_ready),
                source = source, transcript = transcript,
                clips = emptyList(), advice = null, strictShortfall = 0, autoCut = null,
                output = null, outputs = emptyList(), error = null,
                projectId = projectId, projectName = projectName
            )
        }
    }

    /** Reopens a saved project session exactly as it was left. */
    fun loadSession(session: ProjectStore.Session) {
        _state.update {
            it.copy(
                busy = false, kind = Kind.IDLE, progress = 100,
                stage = Lang.s(R.string.stage_ready),
                source = session.source, transcript = session.transcript,
                clips = session.clips, advice = session.advice,
                choice = DurationAdvice.Choice.REQUESTED,
                strictShortfall = 0, autoCut = null,
                output = session.outputs.firstOrNull(),
                outputs = session.outputs, error = null,
                projectId = session.project.id,
                projectName = session.project.name
            )
        }
    }

    fun setProjectName(name: String) {
        _state.update { it.copy(projectName = name) }
    }

    fun finishAnalyze(a: StoryClipper.Analysis) {
        _state.update {
            it.copy(
                busy = false, kind = Kind.IDLE, progress = 100,
                stage = Lang.s(R.string.stage_analyzed, a.clips.size),
                clips = a.clips, advice = a.advice,
                choice = DurationAdvice.Choice.REQUESTED,
                strictShortfall = a.strictShortfall,
                autoCut = a.autoCut,
                output = null, outputs = emptyList(), error = null
            )
        }
    }

    /** The user picked the requested budget or the AI's suggestion. */
    fun setChoice(choice: DurationAdvice.Choice) {
        _state.update { it.copy(choice = choice) }
    }

    /**
     * [paths] are the individual clips; [combined] is the stitched version. Both
     * are produced so the user can publish one at a time or as a single video.
     */
    fun finishRender(combined: ClipFile, paths: List<ClipFile>) {
        _state.update {
            it.copy(
                busy = false, kind = Kind.IDLE, progress = 100,
                stage = Lang.s(R.string.stage_rendered, paths.size),
                output = combined, outputs = paths, error = null
            )
        }
    }

    /**
     * Attaches a transcript the user supplied (SRT/VTT) to the current source.
     * Clips from a previous analysis no longer match, so they are cleared.
     */
    fun setTranscript(text: String) {
        _state.update {
            it.copy(
                transcript = text, clips = emptyList(), advice = null,
                strictShortfall = 0, autoCut = null,
                output = null, outputs = emptyList()
            )
        }
    }

    fun idle() {
        _state.update { it.copy(busy = false, kind = Kind.IDLE) }
    }
}
