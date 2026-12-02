package com.kamiclip.kaminarich.editor

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.kamiclip.kaminarich.JobBus
import com.kamiclip.kaminarich.Prefs
import com.kamiclip.kaminarich.R
import com.kamiclip.kaminarich.VttParser
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * The editor workspace. Layout follows the CapCut-style five-region split:
 * nav bar, media/tools panel, preview monitor, inspector, timeline.
 *
 * State model: [project] is immutable, every edit produces a new value and is
 * pushed into [history], so undo/redo is just swapping the current value.
 */
class EditorActivity : AppCompatActivity() {

    private lateinit var project: Project
    private val history = History(limit = 200)

    private lateinit var edRoot: LinearLayout

    private lateinit var railGroup: View
    private lateinit var inspectorGroup: View
    private lateinit var inspectorHostSlot: FrameLayout
    private lateinit var sheetGroup: View
    private lateinit var sheetScrim: View
    private lateinit var mediaSheet: View
    private lateinit var btnMediaSheet: Button
    private lateinit var btnCloseSheet: View
    private lateinit var sheetTitle: TextView
    private lateinit var sheetSubtitle: TextView
    private lateinit var railHostSlot: FrameLayout
    private lateinit var sheetHostSlot: FrameLayout
    private lateinit var panelHost: LinearLayout
    private var wideLayout = false
    private var panelWatcherAttached = false
    private var selectedTab = 0

    private val isWide: Boolean
        get() = resources.configuration.screenWidthDp >= 600
    private lateinit var projectName: TextView
    private lateinit var saveState: TextView
    private lateinit var btnUndo: ImageButton
    private lateinit var btnRedo: ImageButton
    private lateinit var btnExport: Button
    private lateinit var btnProperties: Button

    private lateinit var tabMedia: Button
    private lateinit var tabAudio: Button
    private lateinit var tabText: Button
    private lateinit var tabAi: Button
    private lateinit var paneMedia: ScrollView
    private lateinit var paneAudio: ScrollView
    private lateinit var paneText: ScrollView
    private lateinit var paneAi: ScrollView
    private lateinit var mediaList: LinearLayout
    private lateinit var audioList: LinearLayout
    private lateinit var mediaSearch: EditText
    private lateinit var filterAll: Button
    private lateinit var filterVideo: Button
    private lateinit var filterAudio: Button
    private lateinit var suggestionList: LinearLayout
    private lateinit var aiState: TextView
    private lateinit var statusBar: LinearLayout
    private lateinit var statusProgress: ProgressBar
    private lateinit var statusText: TextView
    private var statusToken = 0
    private lateinit var textContent: EditText

    private lateinit var preview: VideoView
    private lateinit var previewOverlay: TextView
    private lateinit var previewStage: AspectFrameLayout
    private lateinit var previewVideo: AspectFrameLayout
    private lateinit var topBar: View
    private lateinit var toolStrip: View
    private lateinit var timelineSection: View
    private var focusMode = false
    private lateinit var btnPlay: ImageButton
    private lateinit var btnPrevFrame: ImageButton
    private lateinit var btnNextFrame: ImageButton
    private lateinit var timecode: TextView
    private lateinit var durationLabel: TextView
    private lateinit var speedSpinner: Spinner
    private lateinit var btnFullscreen: ImageButton

    private lateinit var inspectorTitle: TextView
    private lateinit var inspectorMeta: TextView
    private lateinit var inspectorProject: LinearLayout
    private lateinit var inspectorVideo: LinearLayout
    private lateinit var inspectorAudio: LinearLayout
    private lateinit var inspectorText: LinearLayout
    private lateinit var ratioSpinner: Spinner
    private lateinit var fpsSpinner: Spinner
    private lateinit var projectSummary: TextView
    private lateinit var posX: EditText
    private lateinit var posY: EditText
    private lateinit var scale: EditText
    private lateinit var rotation: EditText
    private lateinit var opacity: EditText
    private lateinit var blendSpinner: Spinner
    private lateinit var clipSpeed: EditText
    private lateinit var volume: SeekBar
    private lateinit var fadeIn: EditText
    private lateinit var fadeOut: EditText
    private lateinit var btnApplyProps: Button
    private lateinit var audioVolume: SeekBar
    private lateinit var audioFadeIn: EditText
    private lateinit var audioFadeOut: EditText
    private lateinit var audioMute: android.widget.CheckBox
    private lateinit var btnApplyAudio: Button
    private lateinit var textProps: EditText
    private lateinit var fontSize: EditText
    private lateinit var textColor: EditText
    private lateinit var textShadow: android.widget.CheckBox
    private lateinit var btnApplyText: Button

    private lateinit var toolSelect: Button
    private lateinit var toolSplit: Button
    private lateinit var toolDelete: Button
    private lateinit var toolDuplicate: Button
    private lateinit var toolSnap: Button
    private lateinit var toolRipple: Button
    private lateinit var zoomOut: ImageButton
    private lateinit var zoomSlider: SeekBar
    private lateinit var zoomIn: ImageButton
    private lateinit var zoomFit: Button
    private lateinit var btnAddTrack: Button

    private lateinit var trackHeaders: LinearLayout
    private lateinit var trackHeadersScroll: ScrollView
    private var syncingHeaders = false
    private lateinit var timelineScrollH: HorizontalScrollView
    private lateinit var timelineScrollV: ScrollView
    private lateinit var timelineLanes: LinearLayout
    private lateinit var timelineRuler: TimelineRulerView
    private lateinit var playheadLine: View

    private var selection = mutableSetOf<String>()
    private var snapEnabled = true
    private var pixelsPerSecond = 60f
    private var filter = Filter.ALL

    enum class Filter { ALL, VIDEO, AUDIO }

    private var exportJob: Job? = null
    private var playheadJob: Job? = null
    private var autosaveDirty = false
    private var autosaveGeneration = 0

    // ------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_editor)
        applyWindowInsets()
        bindViews()
        setupPanels()
        project = Project(id = newProjectId(), name = getString(R.string.ed_untitled))
        previewStage.aspectRatio = project.width.toFloat() / project.height
        previewVideo.aspectRatio = project.width.toFloat() / project.height
        history.reset(project.timeline, selection)
        setupTabs()
        setupNav()
        setupToolbar()
        setupPreview()
        setupInspector()
        setupTimeline()
        renderAll()
        timelineScrollH.post { ensurePlayheadVisible() }
        observeJobBus()
        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    /**
     * A link shared from another app lands here: the editor is the only
     * entry point, so a shared YouTube link goes straight into the fetch
     * flow and the video arrives in the media bin via JobBus.
     */
    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val link = Regex("https?://\\S+").find(shared)?.value ?: return
        intent.action = null
        if (!link.contains("youtu")) {
            toast(getString(R.string.ed_yt_bad_url))
            return
        }
        if (JobBus.state.value.busy) {
            toast(getString(R.string.msg_busy))
            return
        }
        com.kamiclip.kaminarich.ClipService.startFetch(
            this, link, Prefs.downloadHeight(this)
        )
        toast(getString(R.string.ed_yt_running, 0))
    }

    private fun applyWindowInsets() {
        val root = findViewById<View>(R.id.edRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    private fun bindViews() {
        edRoot = findViewById(R.id.edRoot)
        projectName = findViewById(R.id.edProjectName)
        saveState = findViewById(R.id.edSaveState)
        btnUndo = findViewById<View>(R.id.edBtnUndo) as ImageButton
        btnRedo = findViewById<View>(R.id.edBtnRedo) as ImageButton
        btnExport = findViewById(R.id.edBtnExport)
        btnProperties = findViewById(R.id.edBtnProperties)
        tabMedia = findViewById(R.id.edTabMedia)
        tabAudio = findViewById(R.id.edTabAudio)
        tabText = findViewById(R.id.edTabText)
        tabAi = findViewById(R.id.edTabAi)
        paneMedia = findViewById(R.id.edPaneMedia)
        paneAudio = findViewById(R.id.edPaneAudio)
        paneText = findViewById(R.id.edPaneText)
        paneAi = findViewById(R.id.edPaneAi)
        mediaList = findViewById(R.id.edMediaList)
        audioList = findViewById(R.id.edAudioList)
        mediaSearch = findViewById(R.id.edMediaSearch)
        filterAll = findViewById(R.id.edFilterAll)
        filterVideo = findViewById(R.id.edFilterVideo)
        filterAudio = findViewById(R.id.edFilterAudio)
        suggestionList = findViewById(R.id.edSuggestionList)
        aiState = findViewById(R.id.edAiState)
        statusBar = findViewById(R.id.edStatusBar)
        statusProgress = findViewById(R.id.edProgress)
        statusText = findViewById(R.id.edStatusText)
        textContent = findViewById(R.id.edTextContent)
        preview = findViewById(R.id.edPreview)
        previewOverlay = findViewById(R.id.edPreviewOverlay)
        previewStage = findViewById(R.id.edPreviewStage)
        previewVideo = findViewById(R.id.edPreviewVideo)
        topBar = findViewById(R.id.edTopBar)
        toolStrip = findViewById(R.id.edToolStrip)
        timelineSection = findViewById(R.id.edTimelineSection)
        btnPlay = findViewById<View>(R.id.edBtnPlay) as ImageButton
        btnPrevFrame = findViewById<View>(R.id.edBtnPrevFrame) as ImageButton
        btnNextFrame = findViewById<View>(R.id.edBtnNextFrame) as ImageButton
        timecode = findViewById(R.id.edTimecode)
        durationLabel = findViewById(R.id.edDuration)
        speedSpinner = findViewById(R.id.edSpeedSpinner)
        btnFullscreen = findViewById<View>(R.id.edBtnFullscreen) as ImageButton
        bindInspectorViews()
        toolSelect = findViewById(R.id.edToolSelect)
        toolSplit = findViewById(R.id.edToolSplit)
        toolDelete = findViewById(R.id.edToolDelete)
        toolDuplicate = findViewById(R.id.edToolDuplicate)
        toolSnap = findViewById(R.id.edToolSnap)
        toolRipple = findViewById(R.id.edToolRipple)
        zoomOut = findViewById<View>(R.id.edZoomOut) as ImageButton
        zoomSlider = findViewById(R.id.edZoomSlider)
        zoomIn = findViewById<View>(R.id.edZoomIn) as ImageButton
        zoomFit = findViewById(R.id.edZoomFit)
        btnAddTrack = findViewById(R.id.edBtnAddTrack)
        trackHeaders = findViewById(R.id.edTrackHeaders)
        trackHeadersScroll = findViewById(R.id.edTrackHeadersScroll)
        timelineScrollH = findViewById(R.id.edTimelineScrollH)
        timelineScrollV = findViewById(R.id.edTimelineScrollV)
        setupTimelineScrollSync()
        timelineLanes = findViewById(R.id.edTimelineLanes)
        timelineRuler = findViewById(R.id.edTimelineRuler)
        playheadLine = findViewById(R.id.edPlayheadLine)
        railGroup = findViewById(R.id.edMediaRail)
        inspectorGroup = findViewById(R.id.edInspectorScroll)
        inspectorHostSlot = findViewById(R.id.edInspectorHostSlot)
        sheetGroup = findViewById(R.id.edMediaSheet)
        sheetScrim = findViewById(R.id.edSheetScrim)
        mediaSheet = findViewById(R.id.edMediaSheet)
        btnMediaSheet = findViewById(R.id.edBtnMediaSheet)
        btnCloseSheet = findViewById(R.id.edBtnCloseSheet)
        sheetTitle = findViewById(R.id.edSheetTitle)
        sheetSubtitle = findViewById(R.id.edSheetSubtitle)
        railHostSlot = findViewById(R.id.edRailHostSlot)
        sheetHostSlot = findViewById(R.id.edSheetHostSlot)
        panelHost = findViewById(R.id.edPanelHost)
        applyMotion()
    }

    /** The inspector tree can live in the rail or the sheet; rebind on every move. */
    private fun bindInspectorViews() {
        inspectorTitle = findViewById(R.id.edInspectorTitle)
        inspectorMeta = findViewById(R.id.edInspectorMeta)
        inspectorProject = findViewById(R.id.edInspectorProject)
        inspectorVideo = findViewById(R.id.edInspectorVideo)
        inspectorAudio = findViewById(R.id.edInspectorAudio)
        inspectorText = findViewById(R.id.edInspectorText)
        ratioSpinner = findViewById(R.id.edRatioSpinner)
        fpsSpinner = findViewById(R.id.edFpsSpinner)
        projectSummary = findViewById(R.id.edProjectSummary)
        posX = findViewById(R.id.edPosX)
        posY = findViewById(R.id.edPosY)
        scale = findViewById(R.id.edScale)
        rotation = findViewById(R.id.edRotation)
        opacity = findViewById(R.id.edOpacity)
        blendSpinner = findViewById(R.id.edBlendSpinner)
        clipSpeed = findViewById(R.id.edClipSpeed)
        volume = findViewById(R.id.edVolume)
        fadeIn = findViewById(R.id.edFadeIn)
        fadeOut = findViewById(R.id.edFadeOut)
        btnApplyProps = findViewById(R.id.edBtnApplyProps)
        audioVolume = findViewById(R.id.edAudioVolume)
        audioFadeIn = findViewById(R.id.edAudioFadeIn)
        audioFadeOut = findViewById(R.id.edAudioFadeOut)
        audioMute = findViewById(R.id.edAudioMute)
        btnApplyAudio = findViewById(R.id.edBtnApplyAudio)
        textProps = findViewById(R.id.edTextProps)
        fontSize = findViewById(R.id.edFontSize)
        textColor = findViewById(R.id.edTextColor)
        textShadow = findViewById(R.id.edTextShadow)
        btnApplyText = findViewById(R.id.edBtnApplyText)
    }

    /** One easing curve, small press scale, no looping motion. */
    private fun applyMotion() {
        val ctx = this
        fun walk(v: View) {
            if (v is Button || v is ImageButton) {
                v.setOnTouchListener { view, ev ->
                    when (ev.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN ->
                            view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90)
                                .setInterpolator(DecelerateInterpolator()).start()
                        android.view.MotionEvent.ACTION_UP,
                        android.view.MotionEvent.ACTION_CANCEL ->
                            view.animate().scaleX(1f).scaleY(1f).setDuration(140)
                                .setInterpolator(DecelerateInterpolator()).start()
                    }
                    false
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(edRoot)
    }

    // ------------------------------------------------------------ rendering

    private fun renderAll() {
        renderNav()
        renderMediaBin()
        renderSuggestions()
        renderInspector()
        renderTimeline()
        renderPlayhead()
        renderTransport()
    }

    private fun renderNav() {
        projectName.text = project.name
        val status = getString(
            if (autosaveDirty) R.string.ed_unsaved else R.string.ed_saved
        )
        saveState.contentDescription = status
        if (isWide) {
            saveState.maxWidth = dp(140)
            saveState.text = status
        } else {
            saveState.maxWidth = dp(18)
            saveState.text = if (autosaveDirty) "\u25CF" else "\u2713"
        }
        btnUndo.isEnabled = history.canUndo
        btnRedo.isEnabled = history.canRedo
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    /** Shows the global status bar under the top bar. pct < 0 = spinner. */
    private fun showStatus(text: String, pct: Int) {
        statusToken++
        statusBar.visibility = View.VISIBLE
        statusText.text = text
        if (pct < 0) {
            statusProgress.isIndeterminate = true
        } else {
            statusProgress.isIndeterminate = false
            statusProgress.progress = pct.coerceIn(0, 100)
        }
    }

    private fun hideStatus() {
        statusToken++
        statusBar.visibility = View.GONE
    }

    /** Shows a finished state at 100%, then hides unless a newer job came. */
    private fun showStatusDone(text: String) {
        showStatus(text, 100)
        val token = statusToken
        statusBar.postDelayed({
            if (statusToken == token) statusBar.visibility = View.GONE
        }, 2500)
    }

    private fun observeJobBus() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                JobBus.state.collect { s ->
                    val err = s.error
                    when {
                        err != null -> showStatus(err, 0)
                        s.busy -> showStatus(s.stage, s.progress)
                        s.progress == 100 && s.stage.isNotBlank() ->
                            showStatusDone(s.stage)
                    }
                    val src = s.source
                    if (src != null && project.assets.none { it.path == src.file }) {
                        val asset = EditorBridge.assetFrom(this@EditorActivity, src)
                        project = project.copy(assets = project.assets + asset)
                        val downloadedAsset = asset
                        if (s.transcript.isNotBlank()) {
                            // Keep the fetched subtitles with the asset, so
                            // analysis and captions survive an app restart.
                            val text = s.transcript
                            lifecycleScope.launch(Dispatchers.IO) {
                                EditorBridge.saveTranscript(
                                    this@EditorActivity, asset, text
                                )
                            }
                        }
                        renderMediaBin()
                        // A finished download lands on the timeline too,
                        // same as a local import (see importUri).
                        if (downloadedAsset.kind == AssetKind.VIDEO ||
                            downloadedAsset.kind == AssetKind.IMAGE
                        ) {
                            addToTimeline(downloadedAsset)
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ tabs + nav

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        bindViews()
        setupPanels()
        setupTabs()
        renderAll()
    }

    /**
     * One panel tree, two homes. Wide widths show the rail and inspector
     * as columns. Narrow widths keep them hidden and open the same views in
     * a bottom sheet, rebinding every id when it opens.
     */
    private fun setupPanels() {
        wideLayout = isWide
        applyPanelLayout(wideLayout)
        btnMediaSheet.setOnClickListener { openSheet(tabMedia) }
        sheetScrim.setOnClickListener { closeSheet() }
        btnCloseSheet.setOnClickListener { closeSheet() }
        if (!panelWatcherAttached) {
            panelWatcherAttached = true
            edRoot.viewTreeObserver.addOnGlobalLayoutListener {
                val wide = isWide
                if (wide != wideLayout) {
                    wideLayout = wide
                    applyPanelLayout(wide)
                }
            }
        }
    }

    private fun applyPanelLayout(wide: Boolean) {
        railGroup.visibility = if (wide && !focusMode) View.VISIBLE else View.GONE
        inspectorHostSlot.visibility = if (wide && !focusMode) View.VISIBLE else View.GONE
        btnMediaSheet.visibility = if (!wide && !focusMode) View.VISIBLE else View.GONE
        previewStage.maxHeightFraction = if (wide || focusMode) 1f else 0.4f
        updatePropertiesButton()
        hideSheetInstant()
        attachPanel(railHostSlot)
    }

    private fun hideSheetInstant() {
        sheetGroup.animate().cancel()
        sheetScrim.animate().cancel()
        sheetGroup.visibility = View.GONE
        sheetScrim.visibility = View.GONE
        sheetGroup.alpha = 1f
        sheetGroup.translationY = 0f
        sheetScrim.alpha = 1f
        attachInspector(inspectorHostSlot)
    }

    /** The panel is one view tree; only its parent changes. */
    private fun attachPanel(slot: FrameLayout) {
        (panelHost.parent as? ViewGroup)?.removeView(panelHost)
        slot.removeAllViews()
        val height = if (slot === sheetHostSlot) {
            minOf(dp(420), (resources.displayMetrics.heightPixels * 0.55f).toInt())
        } else {
            ViewGroup.LayoutParams.MATCH_PARENT
        }
        slot.addView(
            panelHost,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height)
        )
    }

    /** The inspector is one view tree; it moves between the rail slot and the sheet. */
    private fun attachInspector(slot: FrameLayout) {
        (inspectorGroup.parent as? ViewGroup)?.removeView(inspectorGroup)
        if (slot === sheetHostSlot) {
            val height = minOf(dp(520), (resources.displayMetrics.heightPixels * 0.62f).toInt())
            slot.layoutParams = slot.layoutParams.apply { this.height = height }
        }
        slot.addView(
            inspectorGroup,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun updatePropertiesButton() {
        btnProperties.visibility =
            if (!isWide && !focusMode && selection.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun openSheet(tab: Button) {
        attachInspector(inspectorHostSlot)
        attachPanel(sheetHostSlot)
        showSheet()
        sheetSubtitle.text = getString(R.string.ed_sheet_subtitle)
        tab.performClick()
    }

    private fun showInspectorSheet() {
        if (isWide || focusMode) return
        attachPanel(railHostSlot)
        attachInspector(sheetHostSlot)
        bindInspectorViews()
        renderInspector()
        sheetTitle.text = getString(R.string.ed_properties)
        sheetSubtitle.text = getString(R.string.ed_properties_hint)
        showSheet()
    }

    private fun showSheet() {
        sheetGroup.animate().cancel()
        sheetScrim.animate().cancel()
        sheetGroup.visibility = View.VISIBLE
        sheetScrim.visibility = View.VISIBLE
        sheetGroup.alpha = 0f
        sheetGroup.translationY = dp(16).toFloat()
        sheetScrim.alpha = 0f
        sheetGroup.animate().alpha(1f).translationY(0f)
            .setDuration(180).setInterpolator(DecelerateInterpolator()).start()
        sheetScrim.animate().alpha(1f).setDuration(180).start()
    }

    private fun closeSheet() {
        if (sheetGroup.visibility != View.VISIBLE) {
            attachPanel(railHostSlot)
            attachInspector(inspectorHostSlot)
            return
        }
        sheetGroup.animate().cancel()
        sheetScrim.animate().cancel()
        sheetGroup.animate().alpha(0f).translationY(dp(16).toFloat())
            .setDuration(140).setInterpolator(DecelerateInterpolator())
            .withEndAction {
                sheetGroup.visibility = View.GONE
                sheetGroup.alpha = 1f
                sheetGroup.translationY = 0f
            }.start()
        sheetScrim.animate().alpha(0f).setDuration(140)
            .withEndAction { sheetScrim.visibility = View.GONE }.start()
        attachPanel(railHostSlot)
        attachInspector(inspectorHostSlot)
    }

    private fun setupTabs() {
        tabMedia.setOnClickListener { selectTab(0) }
        tabAudio.setOnClickListener { selectTab(1) }
        tabText.setOnClickListener { selectTab(2) }
        tabAi.setOnClickListener { selectTab(3) }
        selectTab(selectedTab)
    }

    private fun selectTab(index: Int) {
        selectedTab = index
        val tabs = listOf(tabMedia, tabAudio, tabText, tabAi)
        val panes = listOf(paneMedia, paneAudio, paneText, paneAi)
        tabs.forEachIndexed { j, b ->
            b.isSelected = index == j
            b.setTextColor(
                if (index == j) getColor(R.color.ed_text_primary)
                else getColor(R.color.ed_text_secondary)
            )
            panes[j].visibility = if (index == j) View.VISIBLE else View.GONE
        }
        sheetTitle.text = tabs[index].text
    }

    /** Opens the AI tools in place: sheet on compact, side rail on wide. */
    private fun openAiPanel() {
        if (focusMode) toggleFocusMode()
        if (isWide) {
            if (sheetGroup.visibility == View.VISIBLE) closeSheet()
            selectTab(3)
        } else {
            openSheet(tabAi)
        }
    }

    private fun setupNav() {
        btnUndo.setOnClickListener { undo() }
        btnRedo.setOnClickListener { redo() }
        btnExport.setOnClickListener { showExportDialog() }
        btnProperties.setOnClickListener { showInspectorSheet() }
        findViewById<Button>(R.id.edToolAi).setOnClickListener { openAiPanel() }
        projectName.setOnClickListener { showRenameDialog() }
        filterAll.setOnClickListener { setFilter(Filter.ALL) }
        filterVideo.setOnClickListener { setFilter(Filter.VIDEO) }
        filterAudio.setOnClickListener { setFilter(Filter.AUDIO) }
        mediaSearch.setOnEditorActionListener { _, _, _ ->
            renderMediaBin()
            false
        }
        importPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importUri(uri)
        }
        audioPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importUri(uri)
        }
        subtitlePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val asset = subtitleTarget
            if (uri != null && asset != null) {
                attachSubtitleFile(asset, uri, pendingCaptions)
            }
        }
    }

    private lateinit var importPicker: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private lateinit var audioPicker: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private lateinit var subtitlePicker: androidx.activity.result.ActivityResultLauncher<Array<String>>
    private var subtitleTarget: MediaAsset? = null
    private var pendingCaptions = true

    private fun setupTimelineScrollSync() {
        timelineScrollV.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            if (syncingHeaders) return@setOnScrollChangeListener
            syncingHeaders = true
            trackHeadersScroll.scrollTo(0, scrollY)
            syncingHeaders = false
        }
        trackHeadersScroll.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            if (syncingHeaders) return@setOnScrollChangeListener
            syncingHeaders = true
            timelineScrollV.scrollTo(0, scrollY)
            syncingHeaders = false
        }
    }

    /** Import entry point: YouTube link, local file, or subtitles. */
    private fun showImportChooser() {
        val items = arrayOf(
            getString(R.string.ed_import_opt_youtube),
            getString(R.string.ed_import_opt_local),
            getString(R.string.ed_import_opt_subtitle)
        )
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ed_import_media))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> showYoutubeDialog()
                    1 -> importPicker.launch(arrayOf("video/*", "audio/*"))
                    2 -> showSubtitleDialog()
                }
            }
            .show()
    }

    /** One label + switch row for the Auto Clip popup. */
    private fun autoClipToggleRow(
        labelRes: Int,
        checked: Boolean,
        onChange: (Boolean) -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
        }
        row.addView(TextView(this).apply {
            text = getString(labelRes)
            setTextColor(getColor(R.color.ed_text_primary))
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        row.addView(android.widget.Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, on -> onChange(on) }
        })
        return row
    }

    /**
     * Auto Clip popup: stays in the editor, no navigation. The toggles
     * persist in Prefs and are shared with the AI pane switches.
     */
    private fun showAutoClipDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(0))
            addView(
                autoClipToggleRow(
                    R.string.ed_tgl_autocut, Prefs.autoClipAutoCut(this@EditorActivity)
                ) { Prefs.setAutoClipAutoCut(this@EditorActivity, it) }
            )
            addView(
                autoClipToggleRow(
                    R.string.ed_tgl_silence, Prefs.autoClipSilence(this@EditorActivity)
                ) { Prefs.setAutoClipSilence(this@EditorActivity, it) }
            )
            addView(
                autoClipToggleRow(
                    R.string.ed_tgl_captions, Prefs.autoClipCaptions(this@EditorActivity)
                ) { Prefs.setAutoClipCaptions(this@EditorActivity, it) }
            )
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ed_autoclip_label))
            .setView(layout)
            .setPositiveButton(getString(R.string.ed_run)) { _, _ -> runAutoClip() }
            .setNegativeButton(getString(R.string.ed_cancel), null)
            .show()
    }

    /**
     * Runs analysis with the popup's auto-cut toggle, then — only when the
     * analysis succeeded — chains captions and silence removal per toggles.
     */
    private fun runAutoClip() {
        openAiPanel()
        aiAnalyse(autoCut = Prefs.autoClipAutoCut(this))
        val job = aiJob ?: return
        val silenceOn = Prefs.autoClipSilence(this)
        val captionsOn = Prefs.autoClipCaptions(this)
        if (!silenceOn && !captionsOn) return
        lifecycleScope.launch {
            job.join()
            if (!aiLastRunOk) return@launch
            if (captionsOn) {
                val asset = project.assets.firstOrNull {
                    it.kind == AssetKind.VIDEO || it.kind == AssetKind.IMAGE
                }
                if (asset != null) {
                    val transcript = EditorBridge.transcriptOf(
                        this@EditorActivity, asset
                    )
                    if (transcript.isNotBlank()) {
                        addCaptionsToTimeline(
                            asset, EditorBridge.cuesFromTranscript(transcript)
                        )
                    }
                }
            }
            if (silenceOn) buangJeda()
        }
    }

    private fun setupToolbar() {
        findViewById<Button>(R.id.edBtnImport).setOnClickListener {
            showImportChooser()
        }
        findViewById<Button>(R.id.edBtnImportTop).setOnClickListener {
            showImportChooser()
        }
        findViewById<Button>(R.id.edBtnAutoClipTop).setOnClickListener {
            val hasVideo = project.assets.any {
                it.kind == AssetKind.VIDEO || it.kind == AssetKind.IMAGE
            }
            if (!hasVideo) {
                toast(getString(R.string.ed_ai_need_media))
                showImportChooser()
            } else {
                showAutoClipDialog()
            }
        }
        findViewById<View>(R.id.edBtnYoutube).setOnClickListener { showYoutubeDialog() }
        findViewById<Button>(R.id.edBtnSubtitle).setOnClickListener { showSubtitleDialog() }
        findViewById<Button>(R.id.edBtnImportAudio).setOnClickListener {
            audioPicker.launch(arrayOf("audio/*"))
        }
        findViewById<Button>(R.id.edBtnAddText).setOnClickListener { addTextClip() }
        setupAiPane()
    }

    private fun addTextClip() {
        val text = textContent.text.toString().trim()
        if (text.isBlank()) return
        val tl = project.timeline
        val trackId = tl.tracks.firstOrNull { it.type == TrackType.TEXT }?.id ?: return
        val clip = Clip(
            id = newClipId(),
            assetId = "",
            trackId = trackId,
            startFrame = tl.playheadFrame,
            durationFrames = Frames.roundFrame(3.0, project.fps),
            sourceInFrame = 0L,
            name = text.take(20),
            text = TextStyle(text = text)
        )
        val placed = EditEngine.place(tl, clip) ?: run {
            toast(getString(R.string.ed_locked))
            return
        }
        commit("text", tl.copy(clips = tl.clips + placed))
        selection.clear()
        selection.add(placed.id)
        renderAll()
        textContent.setText("")
        previewClip(placed)
    }

    private fun setFilter(f: Filter) {
        filter = f
        filterAll.isSelected = f == Filter.ALL
        filterVideo.isSelected = f == Filter.VIDEO
        filterAudio.isSelected = f == Filter.AUDIO
        renderMediaBin()
    }

    private fun showMediaPaneForAudio(isAudio: Boolean) {
        if (isAudio) tabAudio.performClick() else tabMedia.performClick()
    }

    private fun importUri(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        showStatus(getString(R.string.ed_status_importing), -1)
        lifecycleScope.launch {
            try {
                val info = withContext(Dispatchers.IO) {
                    EditorBridge.importUri(this@EditorActivity, uri)
                }
                val asset = EditorBridge.assetFrom(this@EditorActivity, info)
                project = project.copy(assets = project.assets + asset)
                showMediaPaneForAudio(info.kind == AssetKind.AUDIO)
                renderMediaBin()
                autosave()
                showStatusDone(getString(R.string.ed_status_imported))
                // Importing a video/image drops it straight onto the
                // timeline (and into the preview), like TikTok/CapCut:
                // landing only in the media bin read as "imported but
                // nowhere to be seen" on device.
                if (info.kind == AssetKind.VIDEO || info.kind == AssetKind.IMAGE) {
                    addToTimeline(asset)
                }
            } catch (e: Exception) {
                val msg = getString(R.string.ed_import_failed, e.message ?: "")
                toast(msg)
                showStatus(msg, 0)
            }
        }
    }

    // ------------------------------------------------------------ media bin

    private fun visibleAssets(): List<MediaAsset> {
        val q = mediaSearch.text.toString().trim().lowercase(Locale.ROOT)
        return project.assets.filter { a ->
            val passFilter = when (filter) {
                Filter.ALL -> true
                Filter.VIDEO -> a.kind == AssetKind.VIDEO || a.kind == AssetKind.IMAGE
                Filter.AUDIO -> a.kind == AssetKind.AUDIO
            }
            passFilter && (q.isBlank() || a.displayName.lowercase(Locale.ROOT).contains(q))
        }
    }

    private fun renderMediaBin() {
        mediaList.removeAllViews()
        audioList.removeAllViews()
        val assets = visibleAssets()
        if (assets.isEmpty()) {
            mediaList.addView(TextView(this).apply {
                text = getString(R.string.ed_media_empty)
                setTextColor(getColor(R.color.ed_text_muted))
                textSize = 13f
                setPadding(dp(4), dp(12), dp(4), dp(12))
            })
            return
        }
        assets.forEach { a ->
            mediaList.addView(mediaRow(a))
            if (a.kind == AssetKind.AUDIO) audioList.addView(audioRow(a))
        }
    }

    private fun mediaRow(a: MediaAsset): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val pad = dp(8)
        setPadding(pad, pad, pad, pad)
        (layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = dp(4)
        background = ContextCompat.getDrawable(context, R.drawable.ed_thumb)
        val thumb = ImageView(this@EditorActivity).apply {
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(36))
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = ContextCompat.getDrawable(context, R.drawable.ed_thumb)
            setImageResource(
                if (a.kind == AssetKind.AUDIO) android.R.drawable.ic_btn_speak_now
                else android.R.drawable.ic_media_play
            )
            lifecycleScope.launch {
                val path = withContext(Dispatchers.IO) {
                    runCatching {
                        MediaLibrary.frameGrab(
                            this@EditorActivity, a, a.durationSeconds / 3.0, 160, 100
                        )
                    }.getOrNull()
                }
                if (path != null) setImageURI(Uri.fromFile(File(path)))
            }
        }
        addView(thumb)
        val nameCol = LinearLayout(this@EditorActivity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { marginStart = dp(8) }
            addView(TextView(this@EditorActivity).apply {
                text = a.displayName
                setTextColor(getColor(R.color.ed_text_primary))
                textSize = 12f
                maxLines = 1
            })
            addView(TextView(this@EditorActivity).apply {
                text = VttParser.fmtT(a.durationSeconds) +
                        if (a.width > 0) " - ${a.width}x${a.height}" else ""
                setTextColor(getColor(R.color.ed_text_muted))
                textSize = 11f
                typeface = android.graphics.Typeface.MONOSPACE
            })
        }
        addView(nameCol)
        addView(Button(this@EditorActivity).apply {
            text = getString(R.string.ed_add)
            textSize = 12f
            minHeight = dp(32)
            minimumWidth = 0
            setPadding(dp(12), 0, dp(12), 0)
            background = ContextCompat.getDrawable(context, R.drawable.ed_btn)
            setTextColor(getColor(R.color.ed_text_primary))
            stateListAnimator = null
            setOnClickListener { addToTimeline(a) }
        })
    }

    private fun audioRow(a: MediaAsset): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val pad = dp(8)
        setPadding(pad, pad, pad, pad)
        (layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = dp(4)
        background = ContextCompat.getDrawable(context, R.drawable.ed_thumb)
        addView(TextView(this@EditorActivity).apply {
            text = "${a.displayName}  ${VttParser.fmtT(a.durationSeconds)}"
            setTextColor(getColor(R.color.ed_text_primary))
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
        })
        addView(Button(this@EditorActivity).apply {
            text = getString(R.string.ed_add)
            textSize = 12f
            minHeight = dp(32)
            minimumWidth = 0
            setPadding(dp(12), 0, dp(12), 0)
            background = ContextCompat.getDrawable(context, R.drawable.ed_btn)
            setTextColor(getColor(R.color.ed_text_primary))
            stateListAnimator = null
            setOnClickListener { addToTimeline(a) }
        })
    }
    // ------------------------------------------------------------ add to timeline

    private fun addToTimeline(a: MediaAsset) {
        val fps = project.fps
        val isAudio = a.kind == AssetKind.AUDIO
        val trackId = if (isAudio) "a1" else "v1"
        val track = project.timeline.track(trackId) ?: return
        if (track.locked) {
            toast(getString(R.string.ed_locked))
            return
        }
        val sourceFrames = Frames.roundFrame(a.durationSeconds, fps)
        val clip = Clip(
            id = newClipId(),
            assetId = a.id,
            trackId = trackId,
            startFrame = 0L,
            durationFrames = sourceFrames.coerceAtLeast(EditEngine.MIN_CLIP_FRAMES),
            sourceInFrame = 0L,
            name = a.displayName,
            color = if (isAudio) "#1A1A1A" else "#232323"
        )
        val placed = EditEngine.place(project.timeline, clip) ?: run {
            toast(getString(R.string.ed_locked))
            return
        }
        commit("add", project.timeline.copy(clips = project.timeline.clips + placed))
        selection.clear()
        selection.add(placed.id)
        renderAll()
        toast(getString(R.string.ed_added_to_timeline))
        if (isAudio) tabAudio.performClick() else tabMedia.performClick()
        previewClip(placed)
    }

    private fun newClipId(): String = "c${System.nanoTime().toString(36)}"

    private fun newProjectId(): String = "p${System.nanoTime().toString(36)}"

    /** Loads a clip's source into the preview at its in-point. */
    private fun previewClip(clip: Clip) {
        val asset = project.asset(clip.assetId) ?: return
        if (asset.width > 0 && asset.height > 0) {
            // Both stages follow the media aspect: the outer stage used to
            // stay at the project aspect, letterboxing the real frame.
            previewStage.aspectRatio = asset.width.toFloat() / asset.height
            previewVideo.aspectRatio = asset.width.toFloat() / asset.height
        }
        val f = File(asset.path)
        if (!f.exists()) {
            toast(getString(R.string.ed_missing_media))
            return
        }
        preview.setVideoURI(Uri.fromFile(f))
        preview.setOnPreparedListener { mp ->
            mp.isLooping = false
            if (previewSpeed != 1f) {
                runCatching {
                    @Suppress("DEPRECATION")
                    mp.setPlaybackParams(android.media.PlaybackParams().setSpeed(previewSpeed))
                }
            }
            preview.seekTo(
                (Frames.toSeconds(clip.sourceInFrame, project.fps) * 1000).toInt()
            )
            preview.start()
            btnPlay.setImageResource(R.drawable.ic_pause)
        }
        preview.setOnCompletionListener {
            btnPlay.setImageResource(R.drawable.ic_play)
        }
    }

    // ------------------------------------------------------------ history

    private fun commit(label: String, timeline: Timeline) {
        history.push(label, timeline, selection)
        project = project.withTimeline(timeline)
        autosave()
    }

    private fun undo() {
        val e = history.undo() ?: return
        project = project.withTimeline(e.timeline)
        selection.clear().also { selection.addAll(e.selection) }
        renderAll()
    }

    private fun redo() {
        val e = history.redo() ?: return
        project = project.withTimeline(e.timeline)
        selection.clear().also { selection.addAll(e.selection) }
        renderAll()
    }

    private fun autosave() {
        autosaveDirty = true
        renderNav()
        val generation = ++autosaveGeneration
        val snapshot = project
        lifecycleScope.launch(Dispatchers.IO) {
            val saved = runCatching {
                ProjectStore.autosave(this@EditorActivity, snapshot)
            }.isSuccess
            if (saved) {
                withContext(Dispatchers.Main) {
                    if (generation == autosaveGeneration) {
                        autosaveDirty = false
                        renderNav()
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ preview + transport

    private var previewSpeed = 1.0f

    private fun setupPreview() {
        speedSpinner.adapter = android.widget.ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf("0.5x", "1x", "1.5x", "2x")
        )
        speedSpinner.setSelection(1)
        speedSpinner.onItemSelectedListener =
            object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long
                ) {
                    previewSpeed = when (pos) {
                        0 -> 0.5f
                        2 -> 1.5f
                        3 -> 2f
                        else -> 1f
                    }
                }

                override fun onNothingSelected(p: android.widget.AdapterView<*>?) = Unit
            }
        btnPlay.setOnClickListener { togglePlay() }
        btnPrevFrame.setOnClickListener { stepFrame(-1) }
        btnNextFrame.setOnClickListener { stepFrame(1) }
        btnFullscreen.setOnClickListener { toggleFocusMode() }
        preview.setOnCompletionListener {
            btnPlay.setImageResource(R.drawable.ic_play)
        }
    }

    private fun toggleFocusMode() {
        focusMode = !focusMode
        val chrome = if (focusMode) View.GONE else View.VISIBLE
        topBar.visibility = chrome
        toolStrip.visibility = chrome
        timelineSection.visibility = chrome
        applyPanelLayout(isWide)
        if (focusMode) closeSheet()
    }

    private fun togglePlay() {
        if (preview.isPlaying) {
            preview.pause()
            btnPlay.setImageResource(R.drawable.ic_play)
        } else {
            preview.start()
            btnPlay.setImageResource(R.drawable.ic_pause)
        }
    }

    /** One frame at the project fps; a paused seek updates the timecode readout. */
    private fun stepFrame(delta: Int) {
        val fps = project.fps.coerceAtLeast(1)
        val wasPlaying = preview.isPlaying
        if (wasPlaying) preview.pause()
        val target = (preview.currentPosition + delta * 1000 / fps).coerceAtLeast(0)
        preview.seekTo(target)
        btnPlay.setImageResource(R.drawable.ic_play)
        seekPlayhead((target.toLong() * fps / 1000L))
    }

    private fun updateTimecode() {
        val fps = project.fps.coerceAtLeast(1)
        val frame = (preview.currentPosition * fps / 1000L)
        timecode.text = Frames.timecode(frame, fps)
        // Total always comes from the timeline, never from the VideoView:
        // preview.duration is -1 until a clip is prepared, which used to
        // clobber the correct timeline total back to 00:00:00:00.
        val total = Frames.timecode(project.timeline.contentEndFrame(), fps)
        durationLabel.text = "/ $total"
    }

    /** Keeps the timecode readout live while video plays. */
    private fun startPlayheadTicker() {
        playheadJob?.cancel()
        playheadJob = lifecycleScope.launch {
            while (true) {
                kotlinx.coroutines.delay(80)
                if (preview.isPlaying) updatePlaybackFrame()
            }
        }
    }

    /** Playback drives the playhead visual without touching history. */
    private fun updatePlaybackFrame() {
        val fps = project.fps.coerceAtLeast(1)
        val frame = (preview.currentPosition * fps / 1000L)
        val clamped = EditEngine.clampPlayhead(project.timeline, frame)
        project = project.withTimeline(project.timeline.copy(playheadFrame = clamped))
        updateTimecode()
        updatePlayheadVisual(clamped)
    }

    private fun renderTransport() {
        updateTimecode()
        startPlayheadTicker()
    }
    // ------------------------------------------------------------ timeline

    private fun setupTimeline() {
        zoomSlider.max = 100
        zoomSlider.progress = 30
        zoomSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                if (!fromUser) return
                pixelsPerSecond = zoomFromSlider(value)
                renderTimeline()
            }

            override fun onStartTrackingTouch(s: SeekBar?) = Unit
            override fun onStopTrackingTouch(s: SeekBar?) = Unit
        })
        zoomIn.setOnClickListener {
            val p = (zoomSlider.progress + 10).coerceAtMost(zoomSlider.max)
            zoomSlider.progress = p
            pixelsPerSecond = zoomFromSlider(p)
            renderTimeline()
        }
        zoomOut.setOnClickListener {
            val p = (zoomSlider.progress - 10).coerceAtLeast(0)
            zoomSlider.progress = p
            pixelsPerSecond = zoomFromSlider(p)
            renderTimeline()
        }
        zoomFit.setOnClickListener { fitTimeline() }
        toolSnap.setOnClickListener {
            snapEnabled = !snapEnabled
            toolSnap.text = getString(
                if (snapEnabled) R.string.ed_tool_snap else R.string.ed_tool_snap_off
            )
        }
        toolSelect.setOnClickListener {
            // Playhead-following select: highlight whatever is under the playhead.
            val clips = project.timeline.clipsAt(project.timeline.playheadFrame)
            selection.clear()
            selection.addAll(clips.map { it.id })
            renderTimeline()
            renderInspector()
        }
        toolSplit.setOnClickListener { splitAtPlayhead() }
        toolDelete.setOnClickListener { deleteSelection(ripple = false) }
        toolRipple.setOnClickListener { deleteSelection(ripple = true) }
        toolDuplicate.setOnClickListener { duplicateSelection() }
        btnAddTrack.setOnClickListener { addTrack() }
    }

    private fun zoomFromSlider(value: Int): Float {
        // 0..100 -> 10..240 px per second, exponential so the middle feels natural.
        val t = value / 100.0
        return (10.0 * Math.pow(24.0, t)).toFloat()
    }

    private fun fitTimeline() {
        val end = project.timeline.contentEndFrame()
        if (end <= 0L) {
            pixelsPerSecond = 60f
        } else {
            val seconds = Frames.toSeconds(end, project.fps)
            val usable = (timelineScrollH.width - dp(16)).coerceAtLeast(dp(80)).toFloat()
            pixelsPerSecond = usable / seconds.toFloat()
        }
        renderTimeline()
    }

    private fun pxToFrames(px: Float): Long =
        (px / pixelsPerSecond * project.fps).toLong()

    private fun framesToPx(frames: Long): Int =
        (frames.toDouble() / project.fps * pixelsPerSecond).toInt()

    /** One lane per track: header row plus a draggable strip. */
    private fun renderTimeline() {
        timelineLanes.removeAllViews()
        trackHeaders.removeAllViews()
        val tl = project.timeline
        trackHeaders.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                resources.getDimensionPixelSize(R.dimen.ed_ruler_height)
            )
        })
        tl.tracks.sortedByDescending { it.index }.forEach { track ->
            trackHeaders.addView(headerView(track))
            timelineLanes.addView(laneView(track))
        }
        timelineRuler.pixelsPerSecond = pixelsPerSecond
        timelineRuler.contentWidth = laneContentWidth()
        updatePlayheadVisual(tl.playheadFrame)
    }

    private fun headerView(track: Track): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(4), dp(4), dp(4))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(56)
        )
        addView(TextView(this@EditorActivity).apply {
            text = track.name
            setTextColor(getColor(R.color.ed_text_primary))
            textSize = 11f
            maxLines = 1
        })
        val row = LinearLayout(this@EditorActivity).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun mini(icon: Int, label: Int, active: Boolean, onClick: () -> Unit) =
            ImageButton(this@EditorActivity).apply {
                setImageResource(icon)
                contentDescription = getString(label)
                setColorFilter(
                    getColor(if (active) R.color.ed_text_primary else R.color.ed_text_secondary)
                )
                setBackgroundResource(R.drawable.ed_btn)
                scaleType = ImageView.ScaleType.FIT_CENTER
                val size = dp(32)
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginEnd = dp(4)
                }
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { onClick() }
            }
        when (track.type) {
            TrackType.VIDEO, TrackType.OVERLAY, TrackType.TEXT, TrackType.CAPTION -> {
                row.addView(
                    mini(
                        if (track.hidden) R.drawable.ic_eye_off else R.drawable.ic_eye,
                        if (track.hidden) R.string.ed_show else R.string.ed_hide,
                        track.hidden
                    ) {
                        toggleTrack(track.id) { it.copy(hidden = !it.hidden) }
                    }
                )
                row.addView(
                    mini(
                        if (track.locked) R.drawable.ic_lock else R.drawable.ic_unlock,
                        if (track.locked) R.string.ed_unlock else R.string.ed_lock,
                        track.locked
                    ) {
                        toggleTrack(track.id) { it.copy(locked = !it.locked) }
                    }
                )
            }
            TrackType.AUDIO, TrackType.EFFECT -> {
                row.addView(
                    mini(
                        if (track.muted) R.drawable.ic_volume_off else R.drawable.ic_volume,
                        if (track.muted) R.string.ed_unmute_track else R.string.ed_mute_track,
                        track.muted
                    ) {
                        toggleTrack(track.id) { it.copy(muted = !it.muted) }
                    }
                )
                row.addView(
                    mini(
                        if (track.locked) R.drawable.ic_lock else R.drawable.ic_unlock,
                        if (track.locked) R.string.ed_unlock else R.string.ed_lock,
                        track.locked
                    ) {
                        toggleTrack(track.id) { it.copy(locked = !it.locked) }
                    }
                )
            }
        }
        addView(row)
    }

    private fun toggleTrack(id: String, edit: (Track) -> Track) {
        val tracks = project.timeline.tracks.map { if (it.id == id) edit(it) else it }
        project = project.withTimeline(project.timeline.copy(tracks = tracks))
        renderTimeline()
        autosave()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun laneView(track: Track): LinearLayout {
        val lane = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)
            )
            background = ContextCompat.getDrawable(context, R.drawable.ed_lane)
            minimumWidth = timelineScrollH.width
        }
        val laneWidth = laneContentWidth()
        val strip = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(laneWidth, dp(56))
        }
        project.timeline.clipsOn(track.id).forEach { clip ->
            strip.addView(clipView(clip, track, lane, strip))
        }
        // Tapping empty lane space moves the playhead there.
        strip.setOnTouchListener { _, ev ->
            if (ev.action == android.view.MotionEvent.ACTION_DOWN) {
                val frame = pxToFrames(ev.x)
                seekPlayhead(frame.coerceAtLeast(0L))
            }
            false
        }
        lane.addView(strip)
        return lane
    }

    private fun laneContentWidth(): Int {
        val end = project.timeline.contentEndFrame()
        val seconds = Frames.toSeconds(end + project.fps * 10L, project.fps)
        return (seconds * pixelsPerSecond).toInt().coerceAtLeast(timelineScrollH.width)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun clipView(clip: Clip, track: Track, lane: LinearLayout, strip: FrameLayout): View {
        val selected = clip.id in selection
        val w = framesToPx(clip.durationFrames).coerceAtLeast(dp(12))
        val x = framesToPx(clip.startFrame)
        val isAudio = track.type == TrackType.AUDIO
        val bg = when {
            isAudio && selected -> R.drawable.ed_clip_audio_sel
            isAudio -> R.drawable.ed_clip_audio
            track.type == TrackType.TEXT || track.type == TrackType.CAPTION ->
                if (selected) R.drawable.ed_clip_text_sel else R.drawable.ed_clip_text
            selected -> R.drawable.ed_clip_video_sel
            else -> R.drawable.ed_clip_video
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = android.widget.FrameLayout.LayoutParams(
                w, ViewGroup.LayoutParams.MATCH_PARENT
            ).apply { marginStart = x }
            background = ContextCompat.getDrawable(context, bg)
            setPadding(dp(4), dp(2), dp(4), dp(2))
            val clipAsset = project.asset(clip.assetId)
            val hasStrip = !isAudio && clipAsset != null &&
                (clipAsset.kind == AssetKind.VIDEO || clipAsset.kind == AssetKind.IMAGE)
            if (hasStrip) {
                // Filmstrip: three frames across the clip, TikTok-style, so
                // a video clip reads as images, not an empty dark block.
                val stripRow = LinearLayout(this@EditorActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(30)
                    )
                }
                val fractions = listOf(0.15, 0.5, 0.85)
                val thumbs = fractions.map {
                    ImageView(this@EditorActivity).apply {
                        layoutParams = LinearLayout.LayoutParams(0, dp(30), 1f).apply {
                            marginEnd = dp(1)
                        }
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(getColor(R.color.ed_panel2))
                    }.also { stripRow.addView(it) }
                }
                addView(stripRow)
                val durSec = Frames.toSeconds(clip.durationFrames, project.fps)
                thumbs.forEachIndexed { i, iv ->
                    lifecycleScope.launch {
                        val path = runCatching {
                            MediaLibrary.frameGrab(
                                this@EditorActivity, clipAsset, durSec * fractions[i], 160, 100
                            )
                        }.getOrNull()
                        if (path != null) iv.setImageURI(Uri.fromFile(File(path)))
                    }
                }
            }
            addView(TextView(this@EditorActivity).apply {
                text = clip.name.ifBlank { clip.aiTitle.ifBlank { getString(R.string.ed_clip_default) } }
                setTextColor(getColor(R.color.ed_clip_ink))
                textSize = 11f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (!hasStrip) {
                addView(TextView(this@EditorActivity).apply {
                    text = Frames.timecode(clip.durationFrames, project.fps)
                    setTextColor(getColor(R.color.ed_clip_meta))
                    textSize = 11f
                    typeface = android.graphics.Typeface.MONOSPACE
                })
            }
            if (clip.aiGenerated) {
                addView(TextView(this@EditorActivity).apply {
                    text = getString(R.string.ed_ai_tag)
                    textSize = 11f
                    setTextColor(getColor(R.color.ed_clip_meta))
                })
            }
            setOnClickListener {
                selection.clear()
                selection.add(clip.id)
                renderTimeline()
                renderInspector()
                previewClip(clip)
            }
            var dragMode = DragMode.MOVE
            var startX = 0f
            var baseFrames = 0L
            var lastDelta = 0L
            setOnTouchListener { _, ev ->
                when (ev.action) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        startX = ev.x
                        baseFrames = clip.startFrame
                        dragMode = when {
                            startX < dp(10) -> DragMode.TRIM_START
                            startX > w - dp(10) -> DragMode.TRIM_END
                            else -> DragMode.MOVE
                        }
                        false
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        val delta = pxToFrames(ev.x - startX)
                        if (delta != lastDelta) {
                            lastDelta = delta
                            applyDrag(clip, dragMode, delta, this)
                        }
                        true
                    }
                    android.view.MotionEvent.ACTION_UP -> {
                        finishDrag(clip, dragMode, lastDelta)
                        false
                    }
                    else -> false
                }
            }
        }
    }

    /**
     * Live drag feedback: clips actually move/trim while the finger is down, so
     * the user sees the result before committing.
     */
    private fun applyDrag(clip: Clip, mode: DragMode, deltaFrames: Long, view: View) {
        val tl = project.timeline
        val asset = project.asset(clip.assetId)
        val sourceLimit = asset?.let { Frames.roundFrame(it.durationSeconds, project.fps) } ?: 0L
        val tolerance = if (snapEnabled) {
            EditEngine.snapToleranceFrames(pixelsPerSecond, project.fps)
        } else 0L
        val clips: List<Clip>? = when (mode) {
            DragMode.MOVE -> {
                val targets = EditEngine.snapTargets(tl, setOf(clip.id))
                val snapped = EditEngine.snapDelta(
                    deltaFrames, clip.startFrame, clip.durationFrames, targets, tolerance
                )
                EditEngine.move(tl, setOf(clip.id), snapped).clips
            }
            DragMode.TRIM_START -> {
                val targets = EditEngine.snapTargets(tl, setOf(clip.id))
                val snapped = EditEngine.snapDelta(
                    deltaFrames, clip.startFrame, clip.durationFrames, targets, tolerance
                )
                EditEngine.trimSafe(tl, clip.id, DragMode.TRIM_START, snapped, sourceLimit)
            }
            DragMode.TRIM_END -> {
                val targets = EditEngine.snapTargets(tl, setOf(clip.id))
                val snapped = EditEngine.snapDelta(
                    deltaFrames, clip.startFrame, clip.durationFrames, targets, tolerance
                )
                EditEngine.trimSafe(tl, clip.id, DragMode.TRIM_END, snapped, sourceLimit)
            }
        }
        if (clips != null) {
            project = project.withTimeline(tl.copy(clips = clips))
            val updated = project.timeline.clips.firstOrNull { it.id == clip.id } ?: return
            val lp = view.layoutParams as android.widget.FrameLayout.LayoutParams
            lp.marginStart = framesToPx(updated.startFrame)
            lp.width = framesToPx(updated.durationFrames).coerceAtLeast(dp(12))
            view.layoutParams = lp
            (view as? LinearLayout)?.getChildAt(1)?.let { child ->
                (child as? TextView)?.text =
                    Frames.timecode(updated.durationFrames, project.fps)
            }
        }
    }

    /** Pushes the finished drag into history. */
    private fun finishDrag(clip: Clip, mode: DragMode, deltaFrames: Long) {
        if (deltaFrames == 0L) return
        val label = when (mode) {
            DragMode.MOVE -> "move"
            DragMode.TRIM_START -> "trim start"
            DragMode.TRIM_END -> "trim end"
        }
        val before = history.current?.timeline ?: return
        commit(label, project.timeline)
        renderTimeline()
        renderInspector()
    }

    private fun seekPlayhead(frame: Long) {
        val clamped = EditEngine.clampPlayhead(project.timeline, frame)
        project = project.withTimeline(project.timeline.copy(playheadFrame = clamped))
        renderPlayhead()
        renderInspector()
        ensurePlayheadVisible()
    }

    private fun renderPlayhead() {
        val frame = project.timeline.playheadFrame
        timecode.text = Frames.timecode(frame, project.fps)
        val total = Frames.timecode(project.timeline.contentEndFrame(), project.fps)
        durationLabel.text = "/ $total"
        updatePlayheadVisual(frame)
    }

    /** The line lives inside the horizontal scroll, so it travels with the lanes. */
    private fun updatePlayheadVisual(frame: Long) {
        val max = laneContentWidth()
        val x = framesToPx(frame).coerceIn(0, max)
        playheadLine.translationX = x.toFloat() - dp(1)
    }

    /** Only scroll when the playhead actually leaves the viewport. */
    private fun ensurePlayheadVisible() {
        val viewWidth = timelineScrollH.width
        if (viewWidth <= 0) return
        val x = framesToPx(project.timeline.playheadFrame)
        val scroll = timelineScrollH.scrollX
        val margin = dp(24)
        when {
            x < scroll + margin ->
                timelineScrollH.smoothScrollTo((x - margin).coerceAtLeast(0), 0)
            x > scroll + viewWidth - margin ->
                timelineScrollH.smoothScrollTo((x - viewWidth + margin).coerceAtLeast(0), 0)
        }
    }

    // ------------------------------------------------------------ edit tools

    private fun splitAtPlayhead() {
        val frame = project.timeline.playheadFrame
        val targets = project.timeline.clipsAt(frame).filter { it.id in selection }
        val ids = if (targets.isEmpty()) {
            project.timeline.clipsAt(frame).map { it.id }.toSet()
        } else {
            targets.map { it.id }.toSet()
        }
        if (ids.isEmpty()) {
            toast(getString(R.string.ed_no_clip))
            return
        }
        val (clips, count) = EditEngine.splitAtPlayhead(
            project.timeline, ids, frame, { newClipId() }
        )
        if (count == 0) {
            toast(getString(R.string.ed_split_none))
            return
        }
        commit("split", project.timeline.copy(clips = clips))
        renderAll()
        toast(getString(R.string.ed_split_done, count))
    }

    private fun deleteSelection(ripple: Boolean) {
        if (selection.isEmpty()) {
            toast(getString(R.string.ed_no_clip))
            return
        }
        val clips = if (ripple) {
            EditEngine.rippleDelete(project.timeline, selection)
        } else {
            project.timeline.clips.filter { it.id !in selection }
        }
        val count = selection.size
        commit("delete", project.timeline.copy(clips = clips))
        selection.clear()
        renderAll()
        toast(getString(R.string.ed_deleted, count))
    }

    private fun duplicateSelection() {
        if (selection.isEmpty()) {
            toast(getString(R.string.ed_no_clip))
            return
        }
        val clips = EditEngine.duplicate(project.timeline, selection) { newClipId() }
        commit("duplicate", project.timeline.copy(clips = clips))
        renderAll()
        toast(getString(R.string.ed_duplicated))
    }

    private fun addTrack() {
        val tl = project.timeline
        val videoCount = tl.tracks.count {
            it.type == TrackType.VIDEO || it.type == TrackType.OVERLAY
        }
        val track = Track(
            id = "v${System.nanoTime().toString(36)}",
            type = TrackType.OVERLAY,
            name = getString(R.string.ed_track_overlay, videoCount),
            index = tl.tracks.minOfOrNull { it.index } ?: 0
        )
        project = project.withTimeline(tl.copy(tracks = tl.tracks + track))
        renderTimeline()
        autosave()
    }
    // ------------------------------------------------------------ inspector

    private fun setupInspector() {
        ratioSpinner.adapter = android.widget.ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf(
                getString(R.string.ed_ratio_16_9),
                getString(R.string.ed_ratio_9_16),
                getString(R.string.ed_ratio_1_1),
                getString(R.string.ed_ratio_4_5)
            )
        )
        fpsSpinner.adapter = android.widget.ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            listOf("24", "25", "30", "48", "60")
        )
        ratioSpinner.onItemSelectedListener =
            object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long
                ) {
                    val (w, h) = when (pos) {
                        0 -> 1920 to 1080
                        1 -> 1080 to 1920
                        2 -> 1080 to 1080
                        else -> 1080 to 1350
                    }
                    project = project.copy(width = w, height = h)
                    previewStage.aspectRatio = w.toFloat() / h
                    autosave()
                }

                override fun onNothingSelected(p: android.widget.AdapterView<*>?) = Unit
            }
        fpsSpinner.onItemSelectedListener =
            object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long
                ) {
                    val fps = listOf(24, 25, 30, 48, 60)[pos]
                    project = project.copy(fps = fps)
                    autosave()
                }

                override fun onNothingSelected(p: android.widget.AdapterView<*>?) = Unit
            }
        blendSpinner.adapter = android.widget.ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            BlendMode.values().map { it.name.lowercase() }
        )
        btnApplyProps.setOnClickListener { applyVideoProps() }
        btnApplyAudio.setOnClickListener { applyAudioProps() }
        btnApplyText.setOnClickListener { applyTextProps() }
    }

    private fun selectedClip(): Clip? =
        selection.firstNotNullOfOrNull { id ->
            project.timeline.clips.firstOrNull { it.id == id }
        }

    private fun renderInspector() {
        val clip = selectedClip()
        inspectorProject.visibility = if (clip == null) View.VISIBLE else View.GONE
        inspectorVideo.visibility = View.GONE
        inspectorAudio.visibility = View.GONE
        inspectorText.visibility = View.GONE

        val track = clip?.let { project.timeline.track(it.trackId) }
        val kind = track?.type
        when (kind) {
            TrackType.VIDEO, TrackType.OVERLAY, TrackType.EFFECT -> {
                inspectorVideo.visibility = View.VISIBLE
                inspectorTitle.text = getString(R.string.ed_inspector_video)
                fillVideoProps(clip!!)
            }
            TrackType.AUDIO -> {
                inspectorAudio.visibility = View.VISIBLE
                inspectorTitle.text = getString(R.string.ed_inspector_audio)
                fillAudioProps(clip!!)
            }
            TrackType.TEXT, TrackType.CAPTION -> {
                inspectorText.visibility = View.VISIBLE
                inspectorTitle.text = getString(R.string.ed_inspector_text)
                fillTextProps(clip!!)
            }
            null -> {
                inspectorTitle.text = getString(R.string.ed_inspector_project)
                val ms = project.assets.sumOf { it.sizeBytes } / (1024 * 1024)
                inspectorMeta.text =
                    "${project.width}x${project.height} - ${project.fps}fps - " +
                            "${project.timeline.clips.size} clips - $ms MB media"
                val end = project.timeline.contentEndFrame()
                projectSummary.text =
                    getString(R.string.ed_track_video, 1) + "\n" + VttParser.fmtT(
                        Frames.toSeconds(end, project.fps)
                    )
            }
        }
        // ratio/fps mirrors current project without re-triggering the listener.
        val ratioPos = when {
            project.width >= project.height * 2 -> 0
            project.height >= project.width * 2 -> 1
            project.width == project.height -> 2
            else -> 3
        }
        if (ratioSpinner.selectedItemPosition != ratioPos) {
            ratioSpinner.setSelection(ratioPos)
        }
        val fpsIdx = listOf(24, 25, 30, 48, 60).indexOf(project.fps).coerceAtLeast(0)
        if (fpsSpinner.selectedItemPosition != fpsIdx) {
            fpsSpinner.setSelection(fpsIdx)
        }
        updatePropertiesButton()
    }

    private fun fillVideoProps(clip: Clip) {
        posX.setText(fmt(clip.transform.positionX))
        posY.setText(fmt(clip.transform.positionY))
        scale.setText(fmt(clip.transform.scaleX))
        rotation.setText(fmt(clip.transform.rotation))
        opacity.setText(fmt(clip.transform.opacity))
        clipSpeed.setText(fmt(clip.speed.value))
        val bi = BlendMode.values().indexOf(clip.transform.blend)
        if (blendSpinner.selectedItemPosition != bi) blendSpinner.setSelection(bi)
        volume.progress = (clip.audio.volume * 100).toInt().coerceIn(0, 300)
        fadeIn.setText(fmt(clip.audio.fadeIn))
        fadeOut.setText(fmt(clip.audio.fadeOut))
    }

    private fun fillAudioProps(clip: Clip) {
        audioVolume.progress = (clip.audio.volume * 100).toInt().coerceIn(0, 300)
        audioFadeIn.setText(fmt(clip.audio.fadeIn))
        audioFadeOut.setText(fmt(clip.audio.fadeOut))
        audioMute.isChecked = clip.audio.muted
    }

    private fun fillTextProps(clip: Clip) {
        textProps.setText(clip.text.text)
        fontSize.setText(clip.text.fontSize.toString())
        textColor.setText(clip.text.color)
        textShadow.isChecked = clip.text.shadow
    }

    private fun fmt(v: Double): String = "%.2f".format(v)

    private fun applyVideoProps() {
        val clip = selectedClip() ?: return
        val t = clip.transform.copy(
            positionX = posX.text.toString().toDoubleOrNull() ?: clip.transform.positionX,
            positionY = posY.text.toString().toDoubleOrNull() ?: clip.transform.positionY,
            scaleX = scale.text.toString().toDoubleOrNull() ?: clip.transform.scaleX,
            scaleY = scale.text.toString().toDoubleOrNull() ?: clip.transform.scaleX,
            rotation = rotation.text.toString().toDoubleOrNull() ?: clip.transform.rotation,
            opacity = opacity.text.toString().toDoubleOrNull()?.coerceIn(0.0, 1.0)
                ?: clip.transform.opacity,
            blend = BlendMode.values().getOrElse(
                blendSpinner.selectedItemPosition
            ) { BlendMode.NORMAL }
        )
        val speedV = clipSpeed.text.toString().toDoubleOrNull() ?: clip.speed.value
        val audioV = clip.audio.copy(
            volume = volume.progress / 100.0,
            fadeIn = fadeIn.text.toString().toDoubleOrNull() ?: clip.audio.fadeIn,
            fadeOut = fadeOut.text.toString().toDoubleOrNull() ?: clip.audio.fadeOut
        )
        val updated = clip.copy(transform = t, speed = Speed(speedV), audio = audioV)
        val clips = project.timeline.clips.map { if (it.id == clip.id) updated else it }
        commit("props", project.timeline.copy(clips = clips))
        renderAll()
    }

    private fun applyAudioProps() {
        val clip = selectedClip() ?: return
        val a = clip.audio.copy(
            volume = audioVolume.progress / 100.0,
            fadeIn = audioFadeIn.text.toString().toDoubleOrNull() ?: clip.audio.fadeIn,
            fadeOut = audioFadeOut.text.toString().toDoubleOrNull() ?: clip.audio.fadeOut,
            muted = audioMute.isChecked
        )
        val updated = clip.copy(audio = a)
        val clips = project.timeline.clips.map { if (it.id == clip.id) updated else it }
        commit("audio props", project.timeline.copy(clips = clips))
        renderAll()
    }

    private fun applyTextProps() {
        val clip = selectedClip() ?: return
        val text = clip.text.copy(
            text = textProps.text.toString(),
            fontSize = fontSize.text.toString().toIntOrNull() ?: clip.text.fontSize,
            color = textColor.text.toString().ifBlank { "#FFFFFF" },
            shadow = textShadow.isChecked
        )
        val updated = clip.copy(text = text)
        val clips = project.timeline.clips.map { if (it.id == clip.id) updated else it }
        commit("text props", project.timeline.copy(clips = clips))
        renderAll()
    }

    // ------------------------------------------------------------ AI tools

    private fun setupAiPane() {
        val btnAnalyze = findViewById<Button>(R.id.edBtnAiAnalyze)
        val btnAutoCut = findViewById<Button>(R.id.edBtnAiAutoCut)
        val btnSilence = findViewById<Button>(R.id.edBtnAiSilence)
        btnAnalyze.setOnClickListener { aiAnalyse(autoCut = false) }
        btnAutoCut.setOnClickListener { aiAnalyse(autoCut = true) }
        btnSilence.setOnClickListener { buangJeda() }
        val swAutoCut = findViewById<android.widget.Switch>(R.id.edSwAutoCut)
        val swSilence = findViewById<android.widget.Switch>(R.id.edSwSilence)
        val swCaptions = findViewById<android.widget.Switch>(R.id.edSwCaptions)
        swAutoCut.isChecked = Prefs.autoClipAutoCut(this)
        swSilence.isChecked = Prefs.autoClipSilence(this)
        swCaptions.isChecked = Prefs.autoClipCaptions(this)
        swAutoCut.setOnCheckedChangeListener { _, on ->
            Prefs.setAutoClipAutoCut(this, on)
        }
        swSilence.setOnCheckedChangeListener { _, on ->
            Prefs.setAutoClipSilence(this, on)
        }
        swCaptions.setOnCheckedChangeListener { _, on ->
            Prefs.setAutoClipCaptions(this, on)
        }
        setupAiSettings()
    }

    /**
     * The clipper's AI configuration, now living in the editor: same Prefs,
     * same keys, so existing users keep their saved endpoint and model.
     */
    private fun setupAiSettings() {
        val base = findViewById<EditText>(R.id.edSetBase)
        val key = findViewById<EditText>(R.id.edSetKey)
        val model = findViewById<Spinner>(R.id.edSetModel)
        val target = findViewById<EditText>(R.id.edSetTarget)
        val count = findViewById<EditText>(R.id.edSetCount)
        val state = findViewById<TextView>(R.id.edSetState)
        base.setText(Prefs.baseUrl(this))
        key.setText(Prefs.apiKey(this))
        target.setText(Prefs.targetSeconds(this).toString())
        count.setText(Prefs.clipCount(this).toString())
        val saved = Prefs.model(this)
        model.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            if (saved.isNotBlank()) listOf(saved) else listOf(getString(R.string.btn_models))
        )
        findViewById<Button>(R.id.edBtnLoadModels).setOnClickListener {
            val b = base.text.toString().trim()
            val k = key.text.toString().trim()
            if (k.isBlank()) {
                toast(getString(R.string.msg_need_key))
                return@setOnClickListener
            }
            state.text = getString(R.string.msg_loading_models)
            lifecycleScope.launch {
                try {
                    val models = withContext(Dispatchers.IO) {
                        com.kamiclip.kaminarich.AiClient.fetchModels(b, k)
                    }
                    if (models.isNotEmpty()) {
                        model.adapter = android.widget.ArrayAdapter(
                            this@EditorActivity,
                            android.R.layout.simple_spinner_dropdown_item, models
                        )
                        val idx = models.indexOf(Prefs.model(this@EditorActivity))
                        if (idx >= 0) model.setSelection(idx)
                        state.text = getString(R.string.msg_models_found, models.size)
                    } else {
                        state.text = getString(R.string.msg_no_models)
                    }
                } catch (e: Exception) {
                    state.text = getString(R.string.msg_model_failed, e.message ?: "")
                }
            }
        }
        findViewById<Button>(R.id.edBtnSaveSettings).setOnClickListener {
            val item = model.selectedItem as? String ?: ""
            val chosen = if (item == getString(R.string.btn_models)) "" else item
            Prefs.save(
                this,
                base.text.toString().trim(),
                key.text.toString().trim(),
                chosen
            )
            Prefs.setTargetSeconds(this, target.text.toString().toIntOrNull() ?: 60)
            Prefs.setClipCount(this, count.text.toString().toIntOrNull() ?: 0)
            state.text = getString(R.string.msg_config_saved)
            toast(getString(R.string.msg_config_saved))
        }
    }

    private var silenceJob: Job? = null

    /**
     * Buang Jeda: measures the loaded video's silences with ffmpeg and offers
     * them as cuts. Nothing is applied until the user confirms the dialog.
     */
    private fun buangJeda() {
        val asset = project.assets.firstOrNull {
            it.kind == AssetKind.VIDEO || it.kind == AssetKind.IMAGE
        } ?: run {
            toast(getString(R.string.ed_ai_need_media))
            return
        }
        if (silenceJob?.isActive == true) return
        aiState.text = getString(R.string.ed_silence_scanning)
        showStatus(getString(R.string.ed_silence_scanning), -1)
        silenceJob = lifecycleScope.launch {
            val silences = SilenceScan.scan(File(asset.path))
            if (silences.isEmpty()) {
                aiState.text = getString(R.string.ed_silence_none)
                showStatusDone(getString(R.string.ed_silence_none))
                return@launch
            }
            val total = silences.sumOf { it.duration }
            aiState.text = getString(
                R.string.ed_silence_found, silences.size, "%.1f".format(total)
            )
            showStatusDone(aiState.text.toString())
            AlertDialog.Builder(this@EditorActivity)
                .setTitle(R.string.ed_ai_silence)
                .setMessage(
                    getString(
                        R.string.ed_silence_confirm,
                        silences.size, "%.1f".format(total)
                    )
                )
                .setPositiveButton(R.string.ed_silence_apply) { _, _ ->
                    applySilenceCuts(asset, silences)
                }
                .setNegativeButton(R.string.ed_cancel, null)
                .show()
        }
    }

    /**
     * Applies confirmed silence cuts to every timeline clip of [asset]:
     * splits at the keep-segment boundaries, then ripple-deletes the silent
     * pieces so the timeline closes up. Clips at non-1x speed are skipped —
     * their source mapping is not frame-linear.
     */
    private fun applySilenceCuts(asset: MediaAsset, silences: List<SilenceScan.Silence>) {
        val fps = project.fps
        var tl = project.timeline
        var removedFrames = 0L
        var changed = false
        // Rightmost first: ripple deletes only shift clips to the right, so
        // clips still waiting keep their snapshot positions.
        val targets = tl.clips
            .filter { it.assetId == asset.id }
            .sortedByDescending { it.startFrame }
        for (clip in targets) {
            if (clip.speed.value != 1.0) continue
            val srcStart = Frames.toSeconds(clip.sourceInFrame, fps)
            val srcEnd = srcStart + Frames.toSeconds(clip.durationFrames, fps)
            // Silences inside this clip's window, keeping 0.1 s of air on
            // each side like AutoCutter, and never cutting under 0.3 s.
            val cuts = silences.mapNotNull { s ->
                val a = maxOf(s.start + 0.10, srcStart)
                val b = minOf(s.end - 0.10, srcEnd)
                if (b - a >= 0.30) a to b else null
            }
            if (cuts.isEmpty()) continue
            val keeps = mutableListOf<Pair<Double, Double>>()
            var cursor = srcStart
            for ((a, b) in cuts) {
                if (a > cursor) keeps.add(cursor to a)
                cursor = maxOf(cursor, b)
            }
            if (cursor < srcEnd) keeps.add(cursor to srcEnd)
            val keepSegs = keeps.filter { it.second - it.first >= 0.30 }
            if (keepSegs.isEmpty()) continue

            var work = tl
            val boundaries = sortedSetOf<Long>()
            for ((a, b) in keepSegs) {
                boundaries.add(clip.startFrame + Frames.roundFrame(a - srcStart, fps))
                boundaries.add(clip.startFrame + Frames.roundFrame(b - srcStart, fps))
            }
            for (f in boundaries) {
                if (f <= clip.startFrame || f >= clip.endFrame) continue
                // The piece of this clip's chain containing f: splits keep
                // source offsets continuous, so the chain is recognisable.
                val piece = work.clips.firstOrNull {
                    it.trackId == clip.trackId && f > it.startFrame && f < it.endFrame &&
                            it.sourceInFrame ==
                            clip.sourceInFrame + (it.startFrame - clip.startFrame)
                } ?: continue
                val r = EditEngine.split(work, piece.id, f) { newClipId() }
                if (r.createdId != null) work = work.copy(clips = r.clips)
            }
            val doomed = work.clips.filter { c ->
                c.trackId == clip.trackId &&
                        c.startFrame >= clip.startFrame && c.endFrame <= clip.endFrame &&
                        c.sourceInFrame ==
                        clip.sourceInFrame + (c.startFrame - clip.startFrame) &&
                        run {
                            val cs = srcStart +
                                    Frames.toSeconds(c.startFrame - clip.startFrame, fps)
                            val ce = srcStart +
                                    Frames.toSeconds(c.endFrame - clip.startFrame, fps)
                            cuts.any { (a, b) -> cs >= a - 0.05 && ce <= b + 0.05 }
                        }
            }.map { it.id }.toSet()
            if (doomed.isNotEmpty()) {
                removedFrames += doomed.sumOf { id ->
                    work.clips.first { it.id == id }.durationFrames
                }
                work = work.copy(clips = EditEngine.rippleDelete(work, doomed))
                changed = true
            }
            tl = work
        }
        if (!changed) {
            aiState.text = getString(R.string.ed_silence_none)
            showStatusDone(getString(R.string.ed_silence_none))
            return
        }
        commit("buang jeda", tl)
        selection.clear()
        renderAll()
        val msg = getString(
            R.string.ed_silence_done, "%.1f".format(Frames.toSeconds(removedFrames, fps))
        )
        aiState.text = msg
        showStatusDone(msg)
        toast(msg)
    }

    private fun pickVideoAsset(): MediaAsset? {
        val video = project.assets.firstOrNull {
            it.kind == AssetKind.VIDEO || it.kind == AssetKind.IMAGE
        }
        if (video == null) {
            toast(getString(R.string.ed_ai_need_media))
            return null
        }
        if (Prefs.apiKey(this).isBlank() || Prefs.model(this).isBlank()) {
            // No separate Clippers tab exists anymore: the AI settings live
            // in this editor's AI pane, so take the user straight there.
            toast(getString(R.string.ed_ai_need_key))
            openAiPanel()
            return null
        }
        return video
    }

    private var aiJob: Job? = null

    /** True only when the latest aiAnalyse run finished without an error. */
    private var aiLastRunOk = false

    private fun aiAnalyse(autoCut: Boolean) {
        aiLastRunOk = false
        val asset = pickVideoAsset() ?: return
        if (aiJob != null && aiJob?.isActive == true) return
        aiState.text = getString(R.string.ed_ai_running)
        showStatus(getString(R.string.ed_ai_running), -1)
        aiJob = lifecycleScope.launch {
            try {
                val clips = EditorBridge.analyse(
                    this@EditorActivity,
                    asset,
                    count = Prefs.clipCount(this@EditorActivity),
                    targetSeconds = Prefs.targetSeconds(this@EditorActivity),
                    autoCut = autoCut,
                    onLog = {},
                    onProgress = { p ->
                        val msg = getString(R.string.ed_ai_running) + " ($p%)"
                        aiState.text = msg
                        showStatus(msg, p)
                    }
                )
                val suggestions = EditorBridge.suggestionsFrom(clips, asset, project.fps)
                project = project.copy(suggestions = suggestions)
                renderSuggestions()
                aiLastRunOk = true
                aiState.text = getString(R.string.ed_ai_done, suggestions.size)
                if (suggestions.isEmpty()) aiState.text = getString(R.string.ed_ai_empty)
                showStatusDone(aiState.text.toString())
            } catch (e: Exception) {
                aiState.text = e.message ?: getString(R.string.ed_ai_empty)
                showStatus(aiState.text.toString(), 0)
            }
        }
    }

    private fun renderSuggestions() {
        suggestionList.removeAllViews()
        project.suggestions.forEach { s ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val pad = dp(8)
                setPadding(pad, pad, pad, pad)
                background = ContextCompat.getDrawable(context, R.drawable.ed_thumb)
                (layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin = dp(4)
            }
            val titleRow = LinearLayout(this@EditorActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(TextView(this@EditorActivity).apply {
                text = s.title
                setTextColor(getColor(R.color.ed_text_primary))
                textSize = 13f
                setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            titleRow.addView(TextView(this@EditorActivity).apply {
                text = getString(R.string.ed_ai_score, "%.0f".format(s.score))
                setTextColor(getColor(R.color.ed_text_muted))
                textSize = 11f
            })
            row.addView(titleRow)
            if (s.reason.isNotBlank()) {
                row.addView(TextView(this@EditorActivity).apply {
                    text = s.reason
                    setTextColor(getColor(R.color.ed_text_secondary))
                    textSize = 11f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
            val timeRow = LinearLayout(this@EditorActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@EditorActivity).apply {
                    text = Frames.timecode(s.startFrame, project.fps) + " - " +
                            Frames.timecode(s.startFrame + s.durationFrames, project.fps)
                    setTextColor(getColor(R.color.ed_text_muted))
                    textSize = 11f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                fun mini(label: Int, onClick: () -> Unit) = Button(this@EditorActivity).apply {
                    text = getString(label)
                    textSize = 12f
                    minHeight = dp(32)
                    minimumWidth = 0
                    setPadding(dp(10), 0, dp(10), 0)
                    background = ContextCompat.getDrawable(context, R.drawable.ed_btn)
                    setTextColor(getColor(R.color.ed_text_primary))
                    stateListAnimator = null
                    setOnClickListener { onClick() }
                }
                addView(mini(R.string.ed_ai_add) { addSuggestion(s) })
                addView(mini(R.string.ed_ai_preview) { previewSuggestion(s) })
                addView(mini(R.string.ed_ai_reject) {
                    project = project.copy(
                        suggestions = project.suggestions.filter { it.id != s.id }
                    )
                    renderSuggestions()
                })
            }
            row.addView(timeRow)
            suggestionList.addView(row)
        }
    }

    private fun addSuggestion(s: AiSuggestion) {
        val track = project.timeline.track("v1") ?: return
        if (track.locked) {
            toast(getString(R.string.ed_locked))
            return
        }
        val clip = Clip(
            id = newClipId(),
            assetId = s.assetId,
            trackId = "v1",
            startFrame = s.startFrame,
            durationFrames = s.durationFrames,
            sourceInFrame = s.startFrame,
            name = s.title,
            color = "#232323",
            aiGenerated = true,
            aiTitle = s.title,
            aiReason = s.reason
        )
        val placed = EditEngine.place(project.timeline, clip) ?: return
        commit("ai add", project.timeline.copy(clips = project.timeline.clips + placed))
        selection.clear()
        selection.add(placed.id)
        renderAll()
        toast(getString(R.string.ed_ai_added))
        previewClip(placed)
    }

    private fun previewSuggestion(s: AiSuggestion) {
        val asset = project.asset(s.assetId) ?: return
        val f = File(asset.path)
        if (!f.exists()) {
            toast(getString(R.string.ed_missing_media))
            return
        }
        preview.setVideoURI(Uri.fromFile(f))
        preview.setOnPreparedListener { mp ->
            mp.isLooping = false
            preview.seekTo((Frames.toSeconds(s.startFrame, project.fps) * 1000).toInt())
            preview.start()
            btnPlay.setImageResource(R.drawable.ic_pause)
        }
        preview.setOnCompletionListener {
            btnPlay.setImageResource(R.drawable.ic_play)
        }
    }

    // ------------------------------------------------------------ dialogs + export

    private fun showRenameDialog() {
        val input = EditText(this).apply { setText(project.name) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ed_rename))
            .setView(input)
            .setPositiveButton(getString(R.string.ed_ok)) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotBlank()) {
                    project = project.copy(name = name)
                    autosave()
                    renderNav()
                }
            }
            .setNegativeButton(getString(R.string.ed_cancel), null)
            .show()
    }

    private fun showYoutubeDialog() {
        val input = EditText(this).apply { setText("https://") }
        input.hint = getString(R.string.ed_yt_url)
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.ed_yt_title))
            .setView(input)
            .setNegativeButton(getString(R.string.ed_cancel), null)
            .create()
        dialog.setButton(
            AlertDialog.BUTTON_POSITIVE, getString(R.string.ed_yt_fetch)
        ) { _, _ ->
            val url = input.text.toString().trim()
            if (!url.contains("youtu")) {
                toast(getString(R.string.ed_yt_bad_url))
                return@setButton
            }
            dialog.dismiss()
            lifecycleScope.launch {
                try {
                    // Reuse the clipper's fetch path; the download lands in
                    // Download/kamiclip and JobBus delivers it to the bin.
                    com.kamiclip.kaminarich.ClipService.startFetch(
                        this@EditorActivity, url, Prefs.downloadHeight(this@EditorActivity)
                    )
                    aiState.text = getString(R.string.ed_yt_running, 0)
                } catch (e: Exception) {
                    toast(getString(R.string.ed_yt_failed, e.message ?: ""))
                }
            }
        }
        dialog.show()
    }

    // ------------------------------------------------------------ subtitles

    /**
     * Subtitle entry point in the media pane: fetch the transcript from a
     * YouTube link, or attach a local SRT/VTT file. Either way the text feeds
     * AI analysis, and optionally lands on the caption track.
     */
    private fun showSubtitleDialog() {
        val asset = project.assets.firstOrNull {
            it.kind == AssetKind.VIDEO || it.kind == AssetKind.IMAGE
        } ?: run {
            toast(getString(R.string.ed_ai_need_media))
            return
        }
        subtitleTarget = asset
        val urlInput = EditText(this).apply {
            hint = getString(R.string.ed_sub_url_hint)
            setText("https://")
        }
        val captions = android.widget.CheckBox(this).apply {
            text = getString(R.string.ed_sub_captions)
            isChecked = true
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(0))
            addView(urlInput)
            addView(captions)
            addView(TextView(this@EditorActivity).apply {
                text = getString(R.string.ed_sub_caption_note)
                setTextColor(getColor(R.color.ed_text_muted))
                textSize = 11f
                setPadding(0, dp(8), 0, 0)
            })
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.ed_sub_title, asset.displayName))
            .setView(layout)
            .setPositiveButton(getString(R.string.ed_sub_fetch_yt)) { _, _ ->
                val url = urlInput.text.toString().trim()
                if (!url.contains("youtu")) {
                    toast(getString(R.string.ed_yt_bad_url))
                    return@setPositiveButton
                }
                fetchYoutubeSubtitle(asset, url, captions.isChecked)
            }
            .setNeutralButton(getString(R.string.ed_sub_pick_file)) { _, _ ->
                pendingCaptions = captions.isChecked
                try {
                    subtitlePicker.launch(arrayOf("text/*", "application/x-subrip", "*/*"))
                } catch (e: Exception) {
                    toast(getString(R.string.sub_failed))
                }
            }
            .setNegativeButton(getString(R.string.ed_cancel), null)
            .show()
    }

    private fun fetchYoutubeSubtitle(asset: MediaAsset, url: String, withCaptions: Boolean) {
        toast(getString(R.string.ed_sub_fetching))
        lifecycleScope.launch {
            val transcript = try {
                com.kamiclip.kaminarich.YouTubeExtractor.fetchTranscript(url) {}
            } catch (e: Exception) {
                ""
            }
            if (transcript.isBlank()) {
                toast(getString(R.string.ed_sub_none))
                return@launch
            }
            withContext(Dispatchers.IO) {
                EditorBridge.saveTranscript(this@EditorActivity, asset, transcript)
            }
            val lines = transcript.lines().count { it.isNotBlank() }
            toast(getString(R.string.ed_sub_saved, lines))
            if (withCaptions) {
                addCaptionsToTimeline(asset, EditorBridge.cuesFromTranscript(transcript))
            }
        }
    }

    private fun attachSubtitleFile(asset: MediaAsset, uri: Uri, withCaptions: Boolean) {
        lifecycleScope.launch {
            val raw = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    }.orEmpty()
                } catch (e: Exception) {
                    ""
                }
            }
            if (raw.isBlank() || VttParser.parse(raw).isBlank()) {
                toast(getString(R.string.sub_failed))
                return@launch
            }
            val cues = withContext(Dispatchers.IO) {
                EditorBridge.attachSubtitle(this@EditorActivity, asset, raw)
            }
            toast(getString(R.string.ed_sub_saved, cues.size))
            if (withCaptions) addCaptionsToTimeline(asset, cues)
        }
    }

    /**
     * Places subtitle cues on the caption track, aligned to where the asset
     * sits on the timeline. Without a timeline clip there is no anchor: the
     * transcript still feeds analysis, but no captions are placed.
     */
    private fun addCaptionsToTimeline(
        asset: MediaAsset,
        cues: List<EditorBridge.SubtitleCue>
    ) {
        if (cues.isEmpty()) return
        val anchor = project.timeline.clips
            .filter { it.assetId == asset.id }
            .minByOrNull { it.startFrame }
        if (anchor == null) {
            toast(getString(R.string.ed_sub_need_timeline))
            return
        }
        var tl = project.timeline
        var track = tl.tracks.firstOrNull { it.type == TrackType.CAPTION }
        if (track == null) {
            track = Track(
                id = "cap${System.nanoTime().toString(36)}",
                type = TrackType.CAPTION,
                name = getString(R.string.ed_track_caption),
                index = (tl.tracks.maxOfOrNull { it.index } ?: 0) + 1
            )
            tl = tl.copy(tracks = tl.tracks + track)
        }
        val fps = project.fps
        val speed = if (anchor.speed.value > 0.0) anchor.speed.value else 1.0
        val newClips = mutableListOf<Clip>()
        for (cue in cues) {
            val relStartSrc = Frames.roundFrame(cue.start, fps) - anchor.sourceInFrame
            val relEndSrc = Frames.roundFrame(cue.end, fps) - anchor.sourceInFrame
            if (relEndSrc <= 0) continue
            val startTl = (relStartSrc.coerceAtLeast(0L) / speed).toLong()
            val endTl = (relEndSrc / speed).toLong()
            if (startTl >= anchor.durationFrames) continue
            val dur = (endTl.coerceAtMost(anchor.durationFrames) - startTl)
                .coerceAtLeast(EditEngine.MIN_CLIP_FRAMES)
            newClips.add(
                Clip(
                    id = newClipId(),
                    assetId = "",
                    trackId = track.id,
                    startFrame = anchor.startFrame + startTl,
                    durationFrames = dur,
                    sourceInFrame = 0L,
                    name = cue.text.take(24),
                    text = TextStyle(text = cue.text)
                )
            )
        }
        if (newClips.isEmpty()) {
            toast(getString(R.string.ed_sub_need_timeline))
            return
        }
        commit("captions", tl.copy(clips = tl.clips + newClips))
        renderAll()
        toast(getString(R.string.ed_sub_captions_done, newClips.size))
    }

    private fun showExportDialog() {
        if (project.timeline.clips.isEmpty()) {
            toast(getString(R.string.ed_export_nothing))
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(0))
        }
        val fps = project.fps
        val sizeSpinner = Spinner(this)
        sizeSpinner.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf("480p", "720p", "1080p", "1440p", "4K")
        )
        sizeSpinner.setSelection(
            ExportResolution.values().indexOf(project.export.resolution).coerceAtLeast(0)
        )
        val qSpinner = Spinner(this)
        qSpinner.adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(
                getString(R.string.ed_quality_draft),
                getString(R.string.ed_quality_standard),
                getString(R.string.ed_quality_high),
                getString(R.string.ed_quality_custom)
            )
        )
        qSpinner.setSelection(
            ExportQuality.values().indexOf(project.export.quality).coerceAtLeast(0)
        )
        fun label(t: String) = TextView(this).apply {
            text = t
            setTextColor(getColor(R.color.ed_text_secondary))
            textSize = 12f
            setPadding(0, dp(12), 0, dp(4))
        }
        layout.addView(label(getString(R.string.ed_export_resolution)))
        layout.addView(sizeSpinner)
        layout.addView(label(getString(R.string.ed_export_fps)))
        layout.addView(TextView(this).apply {
            text = fps.toString()
            setTextColor(getColor(R.color.ed_text_primary))
            textSize = 13f
            setPadding(0, dp(4), 0, dp(4))
        })
        layout.addView(label(getString(R.string.ed_export_quality)))
        layout.addView(qSpinner)

        val progress = android.widget.ProgressBar(
            this, null, android.R.attr.progressBarStyleHorizontal
        )
        progress.visibility = View.GONE
        layout.addView(progress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(12)
        ).apply { topMargin = dp(14) })
        val status = TextView(this).apply {
            setTextColor(getColor(R.color.ed_text_secondary))
            textSize = 12f
            setPadding(0, dp(6), 0, 0)
        }
        layout.addView(status)

        val d = AlertDialog.Builder(this)
            .setTitle(getString(R.string.ed_export_title))
            .setView(layout)
            .setNegativeButton(getString(R.string.ed_cancel), null)
            .create()
        d.setButton(AlertDialog.BUTTON_POSITIVE, getString(R.string.ed_export_start)) { _, _ ->
            val resolution = when (sizeSpinner.selectedItemPosition) {
                0 -> ExportResolution.P480
                2 -> ExportResolution.P1080
                3 -> ExportResolution.P1440
                4 -> ExportResolution.P2160
                else -> ExportResolution.P720
            }
            val quality = when (qSpinner.selectedItemPosition) {
                0 -> ExportQuality.DRAFT
                2 -> ExportQuality.HIGH
                3 -> ExportQuality.CUSTOM
                else -> ExportQuality.STANDARD
            }
            // Keep the chosen settings on the project so they survive re-opening.
            project = project.copy(
                export = project.export.copy(
                    resolution = resolution,
                    quality = quality,
                    useProjectFps = true
                )
            )
            autosave()
            exportJob?.cancel()
            exportJob = lifecycleScope.launch {
                try {
                    progress.visibility = View.VISIBLE
                    status.text = getString(R.string.ed_export_running, 0)
                    d.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    val out = kotlinx.coroutines.withContext(Dispatchers.IO) {
                        EditorExporter.export(
                            this@EditorActivity,
                            project
                        ) { p ->
                            // progress callbacks arrive on the IO thread
                            runOnUiThread {
                                progress.progress = (p.fraction * 100).toInt()
                                status.text =
                                    getString(R.string.ed_export_stage, p.stage) + " " +
                                        getString(R.string.ed_export_running, (p.fraction * 100).toInt())
                            }
                        }
                    }
                    status.text = getString(R.string.ed_export_done, out.absolutePath)
                    // The finished export joins the media bin, so it can be
                    // re-opened and clipped again like any other asset.
                    val probe = withContext(Dispatchers.IO) { MediaLibrary.probe(out) }
                    if (probe != null && project.assets.none { it.path == probe.path }) {
                        val asset = EditorBridge.assetFrom(this@EditorActivity, probe)
                        project = project.copy(assets = project.assets + asset)
                        renderMediaBin()
                    }
                    runOnUiThread {
                        AlertDialog.Builder(this@EditorActivity)
                            .setMessage(getString(R.string.ed_export_done, out.absolutePath))
                            .setPositiveButton(getString(R.string.ed_ok), null)
                            .show()
                    }
                } catch (e: Exception) {
                    status.text = getString(R.string.ed_export_failed, e.message ?: "")
                }
            }
        }
        d.show()
    }
}
