package com.kamiclip.kaminarich

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * UI only. Every long job runs in [ClipService], so leaving the app, locking the
 * screen, or rotating does not stop it. State is read back from [JobBus].
 */
class MainActivity : AppCompatActivity() {

    private lateinit var editBase: EditText
    private lateinit var editKey: EditText
    private lateinit var editUrl: EditText
    private lateinit var editTarget: EditText
    private lateinit var editPrompt: EditText
    private lateinit var chipReaction: Button
    private lateinit var chipFunny: Button
    private lateinit var chipHighlight: Button
    private lateinit var spinnerModel: Spinner
    private lateinit var spinnerCount: Spinner
    private lateinit var spinnerLayout: Spinner
    private lateinit var spinnerCrop: Spinner
    private lateinit var spinnerSize: Spinner
    private lateinit var spinnerDownload: Spinner
    private lateinit var btnModels: Button
    private lateinit var btnKey: Button
    private lateinit var btnFetch: Button
    private lateinit var btnPick: Button
    private lateinit var btnSubtitle: Button
    private lateinit var subInfo: TextView
    private lateinit var btnGrant: Button
    private lateinit var btnAnalyze: Button
    private lateinit var btnRender: Button
    private lateinit var btnDownload: Button
    private lateinit var btnPlayPause: Button
    private lateinit var btnReplay: Button
    private lateinit var checkQc: CheckBox
    private lateinit var checkStrict: CheckBox
    private lateinit var checkAutoCut: CheckBox
    private lateinit var adviceCard: View
    private lateinit var adviceText: TextView
    private lateinit var radioRequested: RadioButton
    private lateinit var radioSuggested: RadioButton
    private lateinit var keyState: TextView
    private lateinit var srcInfo: TextView
    private lateinit var storageInfo: TextView
    private lateinit var stageText: TextView
    private lateinit var errText: TextView
    private lateinit var logText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var clipsContainer: LinearLayout
    private lateinit var videoPreview: VideoView
    private lateinit var videoPreviewStage: com.kamiclip.kaminarich.AspectFrameLayout
    private lateinit var rootScroll: ScrollView
    private lateinit var layoutPreview: ImageView
    private lateinit var layoutName: TextView
    private lateinit var layoutDesc: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var resultMeta: TextView
    private lateinit var clipFilesContainer: LinearLayout
    private lateinit var projectsContainer: LinearLayout

    private var lastRenderedOutput: String? = null
    private var lastLogBlob = ""
    private var lastClipsKey = ""
    private var previewJob: Job? = null
    private var lastPreviewSource: String? = null
    private var lastFilesKey = ""
    private var lastProjectsKey = ""
    private var promptProjectId: String? = null

    /** Clip count choices. 0 means "no limit": the AI decides. */
    private val countChoices = listOf(0, 3, 5, 8, 12, 20, 30)

    private val notifyPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /**
     * Optional subtitle for a local video. YouTube videos already carry their own
     * transcript; a picked file has none, so the user can attach an SRT/VTT.
     */
    private val pickSubtitle = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        if (JobBus.state.value.source == null) {
            toast(getString(R.string.msg_no_video))
            return@registerForActivityResult
        }
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    val raw = contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    }.orEmpty()
                    VttParser.parse(raw)
                } catch (e: Exception) {
                    ""
                }
            }
            if (text.isBlank()) {
                subInfo.text = getString(R.string.sub_failed)
                toast(getString(R.string.sub_failed))
                return@launch
            }
            JobBus.setTranscript(text)
            // The attached script belongs to the project folder too.
            JobBus.state.value.projectId?.let { id ->
                withContext(Dispatchers.IO) {
                    ProjectStore.list(this@MainActivity)
                        .firstOrNull { it.id == id }
                        ?.let { ProjectStore.saveTranscript(it, text) }
                }
            }
            val lines = text.lines().size
            subInfo.text = getString(R.string.sub_loaded, lines)
            toast(getString(R.string.sub_loaded, lines))
        }
    }

    private val pickVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        if (JobBus.state.value.busy) {
            toast(getString(R.string.msg_busy))
            return@registerForActivityResult
        }
        // Keep the grant across process restarts so the import can finish.
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        toast(getString(R.string.msg_importing))
        ClipService.startImport(this, uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        applyWindowInsets()
        setupSpinners()
        loadPrefs()
        askNotificationPermission()
        refreshStorageState()

        btnModels.setOnClickListener { onFetchModels() }
        btnKey.setOnClickListener { onSaveConfig() }
        btnFetch.setOnClickListener { onFetchVideo() }
        btnPick.setOnClickListener { pickVideoNow() }
        btnSubtitle.setOnClickListener { pickSubtitleNow() }
        btnGrant.setOnClickListener { requestAllFiles() }
        btnAnalyze.setOnClickListener { onAnalyze() }
        setupPromptChips()
        btnRender.setOnClickListener { onRender() }
        btnDownload.setOnClickListener { onDownload() }
        btnPlayPause.setOnClickListener { togglePlay() }
        btnReplay.setOnClickListener {
            videoPreview.seekTo(0)
            videoPreview.start()
            btnPlayPause.text = getString(R.string.btn_pause)
        }
        spinnerLayout.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                updateLayoutPreview(pos)
            }

            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }
        val refresh = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                renderRealPreview()
            }

            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }
        spinnerCrop.onItemSelectedListener = refresh
        spinnerSize.onItemSelectedListener = refresh
        radioRequested.setOnClickListener {
            JobBus.setChoice(DurationAdvice.Choice.REQUESTED)
        }
        radioSuggested.setOnClickListener {
            JobBus.setChoice(DurationAdvice.Choice.SUGGESTED)
        }
        updateLayoutPreview(0)
        refreshProjects(force = true)
        animateCardsIn()
        observeJob()
        handleShareIntent(intent)
    }

    /** One quiet entrance: cards rise 14dp and fade, staggered 45ms. */
    private fun animateCardsIn() {
        val ids = intArrayOf(
            R.id.cardAi, R.id.cardSource, R.id.cardAnalyze,
            R.id.cardRender, R.id.cardProgress
        )
        ids.forEachIndexed { i, id ->
            val v = findViewById<View>(id) ?: return@forEachIndexed
            v.alpha = 0f
            v.translationY = 14f * resources.displayMetrics.density
            v.animate().alpha(1f).translationY(0f)
                .setStartDelay(i * 45L).setDuration(320)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        }
    }

    override fun onResume() {
        super.onResume()
        // The user may have just returned from the "All files access" screen.
        refreshStorageState()
        refreshProjects()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type != "text/plain") return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        val link = Regex("https?://\\S+").find(shared)?.value ?: return
        editUrl.setText(link)
        intent.action = null
        onFetchVideo()
    }

    private fun bindViews() {
        editBase = findViewById(R.id.editBase)
        editKey = findViewById(R.id.editKey)
        editUrl = findViewById(R.id.editUrl)
        editTarget = findViewById(R.id.editTarget)
        editPrompt = findViewById(R.id.editPrompt)
        chipReaction = findViewById(R.id.chipReaction)
        chipFunny = findViewById(R.id.chipFunny)
        chipHighlight = findViewById(R.id.chipHighlight)
        spinnerModel = findViewById(R.id.spinnerModel)
        spinnerCount = findViewById(R.id.spinnerCount)
        spinnerLayout = findViewById(R.id.spinnerLayout)
        spinnerCrop = findViewById(R.id.spinnerCrop)
        spinnerSize = findViewById(R.id.spinnerSize)
        spinnerDownload = findViewById(R.id.spinnerDownload)
        btnModels = findViewById(R.id.btnModels)
        btnKey = findViewById(R.id.btnKey)
        btnFetch = findViewById(R.id.btnFetch)
        btnPick = findViewById(R.id.btnPick)
        btnSubtitle = findViewById(R.id.btnSubtitle)
        subInfo = findViewById(R.id.subInfo)
        btnGrant = findViewById(R.id.btnGrant)
        btnAnalyze = findViewById(R.id.btnAnalyze)
        btnRender = findViewById(R.id.btnRender)
        btnDownload = findViewById(R.id.btnDownload)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnReplay = findViewById(R.id.btnReplay)
        checkQc = findViewById(R.id.checkQc)
        checkStrict = findViewById(R.id.checkStrict)
        checkAutoCut = findViewById(R.id.checkAutoCut)
        adviceCard = findViewById(R.id.adviceCard)
        adviceText = findViewById(R.id.adviceText)
        radioRequested = findViewById(R.id.radioRequested)
        radioSuggested = findViewById(R.id.radioSuggested)
        keyState = findViewById(R.id.keyState)
        srcInfo = findViewById(R.id.srcInfo)
        storageInfo = findViewById(R.id.storageInfo)
        stageText = findViewById(R.id.stage)
        errText = findViewById(R.id.errText)
        logText = findViewById(R.id.logText)
        progress = findViewById(R.id.progress)
        clipsContainer = findViewById(R.id.clipsContainer)
        videoPreview = findViewById(R.id.videoPreview)
        videoPreviewStage = findViewById(R.id.videoPreviewStage)
        rootScroll = findViewById(R.id.rootScroll)
        layoutPreview = findViewById(R.id.layoutPreview)
        layoutName = findViewById(R.id.layoutName)
        layoutDesc = findViewById(R.id.layoutDesc)
        resultCard = findViewById(R.id.resultCard)
        resultMeta = findViewById(R.id.resultMeta)
        clipFilesContainer = findViewById(R.id.clipFilesContainer)
        projectsContainer = findViewById(R.id.projectsContainer)
    }

    /**
     * targetSdk 35 forces edge-to-edge on Android 15, which draws content under
     * the status bar. Pad the scroll root by the real insets (status bar, nav bar,
     * display cutout) so the title is never hidden behind system icons.
     */
    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        ViewCompat.requestApplyInsets(rootScroll)
    }

    private fun setupSpinners() {
        spinnerModel.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(getString(R.string.btn_models))
        )
        spinnerCount.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            countChoices.map { if (it == 0) getString(R.string.count_unlimited) else it.toString() }
        )
        spinnerCount.setSelection(1)
        spinnerLayout.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(
                getString(R.string.layout_blur_name),
                getString(R.string.layout_zoom_name),
                getString(R.string.layout_fit_name)
            )
        )
        spinnerCrop.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(
                getString(R.string.crop_left),
                getString(R.string.crop_center),
                getString(R.string.crop_right)
            )
        )
        spinnerCrop.setSelection(1)
        spinnerSize.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(
                getString(R.string.size_480),
                getString(R.string.size_720),
                getString(R.string.size_1080)
            )
        )
        spinnerSize.setSelection(1)
        spinnerDownload.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(
                getString(R.string.size_480),
                getString(R.string.size_720),
                getString(R.string.size_1080)
            )
        )
        spinnerDownload.setSelection(1)
    }

    private fun loadPrefs() {
        editBase.setText(Prefs.baseUrl(this))
        editKey.setText(Prefs.apiKey(this))
        checkQc.isChecked = Prefs.qualityCheck(this)
        checkStrict.isChecked = Prefs.strictMode(this)
        checkAutoCut.isChecked = Prefs.autoCut(this)
        val saved = Prefs.model(this)
        if (saved.isNotBlank()) {
            spinnerModel.adapter =
                ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf(saved))
            keyState.text = getString(R.string.msg_saved)
        }
        editTarget.setText(Prefs.targetSeconds(this).toString())
        editPrompt.setText(Prefs.customPrompt(this))
        paintPromptChips()
        val savedCount = Prefs.clipCount(this)
        val idx = countChoices.indexOf(savedCount)
        if (idx >= 0) spinnerCount.setSelection(idx)
        spinnerDownload.setSelection(
            when (Prefs.downloadHeight(this)) {
                480 -> 0
                1080 -> 2
                else -> 1
            }
        )
        val savedSize = Prefs.size(this)
        spinnerSize.setSelection(
            when (savedSize) {
                "480" -> 0
                "1080" -> 2
                else -> 1
            }
        )
    }

    /** Shows where results land and whether a folder grant is still needed. */
    private fun refreshStorageState() {
        val label = Storage.folderLabel()
        storageInfo.text = when {
            Storage.direct() -> getString(R.string.storage_direct, label)
            else -> getString(R.string.storage_need_grant, label)
        }
        btnGrant.visibility = if (Storage.needsAllFiles()) View.VISIBLE else View.GONE
    }

    private fun pickVideoNow() {
        if (JobBus.state.value.busy) {
            toast(getString(R.string.msg_busy))
            return
        }
        // OpenDocument gives a stable URI; the type filter keeps it to video.
        pickVideo.launch(arrayOf("video/*"))
    }

    private fun requestAllFiles() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            val i = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(i)
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (e2: Exception) {
                toast(getString(R.string.msg_no_folder_app))
            }
        }
    }

    private fun updateLayoutPreview(pos: Int) {
        when (pos) {
            1 -> {
                layoutPreview.setImageResource(R.drawable.preview_zoom)
                layoutName.text = getString(R.string.layout_zoom_name)
                layoutDesc.text = getString(R.string.layout_zoom_desc)
            }

            2 -> {
                layoutPreview.setImageResource(R.drawable.preview_fit)
                layoutName.text = getString(R.string.layout_fit_name)
                layoutDesc.text = getString(R.string.layout_fit_desc)
            }

            else -> {
                layoutPreview.setImageResource(R.drawable.preview_blur)
                layoutName.text = getString(R.string.layout_blur_name)
                layoutDesc.text = getString(R.string.layout_blur_desc)
            }
        }
        renderRealPreview()
    }

    /**
     * Replaces the schematic with an actual frame of the loaded video rendered
     * through the real filter chain, so what the user sees is what will render.
     */
    private fun renderRealPreview() {
        val src = JobBus.state.value.source ?: return
        val layout = when (spinnerLayout.selectedItemPosition) {
            1 -> "zoom"
            2 -> "fit"
            else -> "blur"
        }
        val crop = when (spinnerCrop.selectedItemPosition) {
            0 -> "left"
            2 -> "right"
            else -> "centre"
        }
        val size = selectedSize()
        val at = (src.duration * 0.25).coerceAtLeast(1.0)
        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            val path = withContext(Dispatchers.IO) {
                try {
                    VideoRenderer.previewFrame(this@MainActivity, src.file, at, layout, crop, size)
                } catch (e: Exception) {
                    null
                }
            }
            if (path != null) {
                layoutPreview.setImageURI(null)
                layoutPreview.setImageURI(Uri.fromFile(File(path)))
            }
        }
    }

    /** Re-renders the whole job state; survives activity recreation. */
    private fun observeJob() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                JobBus.state.collect { s -> render(s) }
            }
        }
    }

    private fun render(s: JobBus.State) {
        stageText.text = if (s.progress >= 0) "${s.stage} - ${s.progress}%" else s.stage
        if (s.progress >= 0) progress.progress = s.progress
        errText.text = s.error.orEmpty()
        val blob = s.logs.joinToString("\n")
        if (blob != lastLogBlob) {
            lastLogBlob = blob
            logText.text = blob
            rootScroll.post { rootScroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
        val busy = s.busy
        btnFetch.isEnabled = !busy
        btnPick.isEnabled = !busy
        btnSubtitle.isEnabled = !busy && s.source != null
        btnAnalyze.isEnabled = !busy
        btnRender.isEnabled = !busy
        btnFetch.text =
            if (s.kind == JobBus.Kind.FETCH) getString(R.string.stage_downloading)
            else getString(R.string.btn_fetch)
        btnAnalyze.text =
            if (s.kind == JobBus.Kind.ANALYZE) getString(R.string.stage_chapters)
            else getString(R.string.btn_analyze)
        btnRender.text =
            if (s.kind == JobBus.Kind.RENDER) getString(R.string.stage_render_start, s.clips.size)
            else getString(R.string.btn_render)
        val src = s.source
        srcInfo.text = if (src != null) {
            "${src.title} - ${VttParser.fmtT(src.duration)}"
        } else {
            ""
        }
        val clipsKey = s.clips.joinToString("|") { "${it.start}-${it.end}-${it.title}" }
        if (clipsKey != lastClipsKey) {
            lastClipsKey = clipsKey
            renderClipCards(s.clips)
        }
        if (src != null && !busy && src.file != lastPreviewSource) {
            lastPreviewSource = src.file
            renderRealPreview()
        }
        val out = s.output
        if (out != null && out.uri != lastRenderedOutput) {
            lastRenderedOutput = out.uri
            showResult(out, s.clips.size)
        }
        renderAdvice(s)
        if ((s.projectId ?: "") != lastProjectsKey && !busy) refreshProjects()
        val filesKey = s.outputs.joinToString("|") { it.uri + it.name }
        if (filesKey != lastFilesKey) {
            lastFilesKey = filesKey
            renderClipFiles(s.outputs)
        }
    }

    /**
     * Shows the AI's duration recommendation and lets the user pick which
     * budget the next render uses. Hidden when there is nothing to decide.
     */
    private fun renderAdvice(s: JobBus.State) {
        val a = s.advice
        // Auto cut renders every scene, so there is no budget to choose.
        if (a == null || s.clips.isEmpty() || s.autoCut != null) {
            adviceCard.visibility = View.GONE
            return
        }
        adviceCard.visibility = View.VISIBLE
        adviceText.text = if (a.matches) {
            getString(R.string.advice_matches, a.requested)
        } else {
            val head = getString(R.string.advice_text, a.requested, a.suggested)
            if (a.reason.isBlank()) head
            else head + "\n" + getString(R.string.advice_reason, a.reason)
        }
        radioRequested.text = getString(R.string.radio_requested, a.requested)
        radioSuggested.text = getString(R.string.radio_suggested, a.suggested)
        radioSuggested.isEnabled = !a.matches
        // Never let the UI disagree with the state the service will read.
        if (a.matches) {
            if (!radioRequested.isChecked) radioRequested.isChecked = true
        } else {
            if (s.choice == DurationAdvice.Choice.SUGGESTED) {
                if (!radioSuggested.isChecked) radioSuggested.isChecked = true
            } else if (!radioRequested.isChecked) {
                radioRequested.isChecked = true
            }
        }
    }

    /**
     * The renderer hands back a [ClipFile], not a string: the display label
     * ("Download/kamiclip/x.mp4") is not a path, and opening it as one is what
     * made a finished render look missing.
     */
    private fun showResult(file: ClipFile, clipCount: Int) {
        resultCard.visibility = View.VISIBLE
        resultCard.alpha = 0f
        resultCard.animate().alpha(1f).setDuration(280).start()
        val mb = file.sizeBytes / (1024.0 * 1024.0)
        resultMeta.text = getString(R.string.result_meta, clipCount, mb, file.name)
        playInPreview(file)
        resultCard.post { rootScroll.smoothScrollTo(0, resultCard.top) }
    }

    private fun playInPreview(file: ClipFile) {
        val uri = playableUri(file)
        if (uri == null) {
            toast(getString(R.string.msg_file_missing))
            return
        }
        videoPreview.setVideoURI(uri)
        videoPreview.setOnPreparedListener { mp ->
            mp.isLooping = false
            if (mp.videoWidth > 0 && mp.videoHeight > 0) {
                videoPreviewStage.aspectRatio =
                    mp.videoWidth.toFloat() / mp.videoHeight
            }
            videoPreview.start()
            btnPlayPause.text = getString(R.string.btn_pause)
        }
        videoPreview.setOnCompletionListener {
            btnPlayPause.text = getString(R.string.btn_play)
        }
        videoPreview.setOnErrorListener { _, _, _ ->
            toast(getString(R.string.msg_preview_failed))
            true
        }
    }

    /**
     * A MediaStore result has no file path, so the content URI is the only way
     * to reach it. A direct result keeps its real path, which also works.
     */
    private fun playableUri(file: ClipFile): Uri? {
        if (file.path.isNotBlank()) {
            val f = File(file.path)
            if (f.exists()) return Uri.fromFile(f)
        }
        if (file.uri.isNotBlank()) {
            val u = Uri.parse(file.uri)
            if (u.scheme == "content") return u
        }
        return null
    }

    /** One row per finished clip: play it alone or share just that file. */
    private fun renderClipFiles(files: List<ClipFile>) {
        clipFilesContainer.removeAllViews()
        if (files.isEmpty()) return
        files.forEachIndexed { i, file ->
            if (playableUri(file) == null) return@forEachIndexed
            val v = layoutInflater.inflate(R.layout.item_clip_file, clipFilesContainer, false)
            v.findViewById<TextView>(R.id.fileIndex).text = "${i + 1}"
            val label = when {
                "tanpa_jeda" in file.name -> getString(R.string.label_tanpa_jeda) + " · "
                "gabungan" in file.name -> getString(R.string.label_gabungan) + " · "
                else -> ""
            }
            v.findViewById<TextView>(R.id.fileName).text = label + file.name
            v.findViewById<TextView>(R.id.fileMeta).text =
                "%.1f MB".format(file.sizeBytes / (1024.0 * 1024.0))
            v.findViewById<Button>(R.id.filePlay).setOnClickListener {
                playInPreview(file)
                resultMeta.text = getString(R.string.msg_clip_label, i + 1, file.name)
                resultCard.post { rootScroll.smoothScrollTo(0, resultCard.top) }
            }
            v.findViewById<Button>(R.id.fileShare).setOnClickListener { shareFile(file) }
            clipFilesContainer.addView(v)
        }
    }

    /**
     * Shareable URI for another app. Never a file:// URI: Android rejects
     * those with FileUriExposedException, which is why save/share failed.
     * The stored content URI (FileProvider or MediaStore) is the right one.
     */
    private fun shareableUri(file: ClipFile): Uri? {
        if (file.uri.isNotBlank()) {
            val u = Uri.parse(file.uri)
            if (u.scheme == "content") return u
        }
        if (file.path.isNotBlank()) {
            val f = File(file.path)
            if (f.exists()) {
                return try {
                    androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", f
                    )
                } catch (_: Exception) {
                    null
                }
            }
        }
        return null
    }

    private fun shareFile(file: ClipFile) {
        val uri = shareableUri(file) ?: run {
            toast(getString(R.string.msg_file_missing))
            return
        }
        try {
            val share = Intent(Intent.ACTION_SEND)
            share.type = "video/mp4"
            share.putExtra(Intent.EXTRA_STREAM, uri)
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(share, getString(R.string.btn_download)))
        } catch (e: Exception) {
            toast(getString(R.string.msg_share_failed, e.message ?: ""))
        }
    }

    private fun togglePlay() {
        if (videoPreview.isPlaying) {
            videoPreview.pause()
            btnPlayPause.text = getString(R.string.btn_play)
        } else {
            videoPreview.start()
            btnPlayPause.text = getString(R.string.btn_pause)
        }
    }

    private fun renderClipCards(clips: List<ClipSegment>) {
        clipsContainer.removeAllViews()
        clips.forEachIndexed { i, c ->
            val v = layoutInflater.inflate(R.layout.item_clip, clipsContainer, false)
            v.findViewById<TextView>(R.id.clipIndex).text = "${i + 1}"
            v.findViewById<TextView>(R.id.clipTitle).text = c.title
            v.findViewById<TextView>(R.id.clipScore).text = "%.0f".format(c.score)
            v.findViewById<TextView>(R.id.clipTime).text =
                "${VttParser.fmtT(c.start)} - ${VttParser.fmtT(c.end)}  ·  " +
                        "${"%.1f".format(c.duration)} dtk" +
                        if (c.category.isNotBlank()) "  ·  ${c.category}" else ""
            v.findViewById<TextView>(R.id.clipReason).text = c.reason
            v.findViewById<TextView>(R.id.clipScores).text =
                "cerita ${c.storyCompleteness} · hook ${c.hookStrength} · konteks ${c.contextClarity} · " +
                        "engagement ${c.engagement} · emosi ${c.emotionalImpact} · mandiri ${c.standaloneQuality}"
            val status = v.findViewById<TextView>(R.id.clipStatus)
            if (c.qualityStatus != "ok" && c.rejectionReasons.isNotBlank()) {
                status.visibility = View.VISIBLE
                status.text = "QC ${c.qualityStatus}: ${c.rejectionReasons}"
            } else {
                status.visibility = View.GONE
            }
            clipsContainer.addView(v)
        }
    }


    /** Project list: open an old session or rename it. Newest first. */
    private fun refreshProjects(force: Boolean = false) {
        lifecycleScope.launch {
            val projects = withContext(Dispatchers.IO) { ProjectStore.list(this@MainActivity) }
            val activeId = JobBus.state.value.projectId ?: ""
            val key = activeId + "|" + projects.joinToString("|") { it.id + it.name + it.updatedAt }
            if (!force && key == lastProjectsKey) return@launch
            lastProjectsKey = activeId
            projectsContainer.removeAllViews()
            if (projects.isEmpty()) {
                val tv = TextView(this@MainActivity)
                tv.text = getString(R.string.project_empty)
                tv.setTextColor(androidx.core.content.ContextCompat.getColor(
                    this@MainActivity, R.color.muted_dim))
                tv.textSize = 12f
                tv.setPadding(0, 10, 0, 0)
                projectsContainer.addView(tv)
                return@launch
            }
            val fmt = java.text.SimpleDateFormat("d MMM yyyy HH:mm", java.util.Locale("id"))
            projects.forEach { proj ->
                val v = layoutInflater.inflate(R.layout.item_project, projectsContainer, false)
                v.findViewById<TextView>(R.id.projectName).text = proj.name
                val active = if (proj.id == activeId) " · " + getString(R.string.project_active) else ""
                v.findViewById<TextView>(R.id.projectMeta).text =
                    "${VttParser.fmtT(proj.duration)} · ${fmt.format(java.util.Date(proj.updatedAt))}$active"
                v.findViewById<Button>(R.id.projectOpen).setOnClickListener { openProject(proj) }
                v.findViewById<Button>(R.id.projectRename).setOnClickListener { renameProject(proj) }
                projectsContainer.addView(v)
            }
        }
    }

    private fun openProject(proj: ProjectStore.Project) {
        if (JobBus.state.value.busy) {
            toast(getString(R.string.msg_busy))
            return
        }
        lifecycleScope.launch {
            val session = withContext(Dispatchers.IO) {
                ProjectStore.open(this@MainActivity, proj)
            }
            if (session == null) {
                toast(getString(R.string.msg_project_missing))
                return@launch
            }
            lastRenderedOutput = null
            lastClipsKey = ""
            lastFilesKey = ""
            lastPreviewSource = null
            if (session.project.url.isNotBlank()) editUrl.setText(session.project.url)
            editPrompt.setText(session.project.prompt)
            promptProjectId = session.project.id
            paintPromptChips()
            JobBus.loadSession(session)
            toast(getString(R.string.msg_project_opened, session.project.name))
            refreshProjects(force = true)
            rootScroll.post { rootScroll.smoothScrollTo(0, 0) }
        }
    }

    private fun renameProject(proj: ProjectStore.Project) {
        val input = EditText(this)
        input.setText(proj.name)
        input.setSelection(input.text.length)
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.rename_title)
            .setView(input)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isBlank()) return@setPositiveButton
                lifecycleScope.launch {
                    val updated = withContext(Dispatchers.IO) {
                        ProjectStore.rename(proj, newName)
                    }
                    if (JobBus.state.value.projectId == updated.id) {
                        JobBus.setProjectName(updated.name)
                    }
                    toast(getString(R.string.msg_project_renamed, updated.name))
                    refreshProjects(force = true)
                }
            }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun selectedModel(): String {
        val item = spinnerModel.selectedItem as? String ?: ""
        return if (item == getString(R.string.btn_models)) "" else item
    }

    private fun selectedSize(): String = when (spinnerSize.selectedItemPosition) {
        0 -> "480"
        2 -> "1080"
        else -> "720"
    }

    private fun selectedCount(): Int =
        countChoices.getOrElse(spinnerCount.selectedItemPosition) { 5 }

    private fun onFetchModels() {
        val base = editBase.text.toString().trim()
        val key = editKey.text.toString().trim()
        if (key.isEmpty()) {
            toast(getString(R.string.msg_need_key))
            return
        }
        lifecycleScope.launch {
            try {
                keyState.text = getString(R.string.msg_loading_models)
                val models = withContext(Dispatchers.IO) { AiClient.fetchModels(base, key) }
                if (models.isNotEmpty()) {
                    spinnerModel.adapter = ArrayAdapter(
                        this@MainActivity,
                        android.R.layout.simple_spinner_dropdown_item, models
                    )
                    val saved = Prefs.model(this@MainActivity)
                    val idx = models.indexOf(saved)
                    if (idx >= 0) spinnerModel.setSelection(idx)
                    keyState.text = getString(R.string.msg_models_found, models.size)
                } else {
                    keyState.text = getString(R.string.msg_no_models)
                }
            } catch (e: Exception) {
                keyState.text = getString(R.string.msg_model_failed, e.message ?: "")
            }
        }
    }

    private fun onSaveConfig() {
        Prefs.save(
            this,
            editBase.text.toString().trim(),
            editKey.text.toString().trim(),
            selectedModel()
        )
        Prefs.setQualityCheck(this, checkQc.isChecked)
        Prefs.setStrictMode(this, checkStrict.isChecked)
        Prefs.setAutoCut(this, checkAutoCut.isChecked)
        Prefs.setTargetSeconds(this, editTarget.text.toString().toIntOrNull() ?: 60)
        Prefs.setClipCount(this, selectedCount())
        Prefs.setSize(this, selectedSize())
        keyState.text = getString(R.string.msg_config_saved)
        toast(getString(R.string.msg_config_saved))
    }

    private fun onFetchVideo() {
        val url = editUrl.text.toString().trim()
        if (!url.contains("youtu")) {
            toast(getString(R.string.msg_not_youtube))
            return
        }
        if (JobBus.state.value.busy) {
            toast(getString(R.string.msg_busy))
            return
        }
        requestBatteryExemptionOnce()
        val height = when (spinnerDownload.selectedItemPosition) {
            0 -> 480
            2 -> 1080
            else -> 720
        }
        Prefs.setDownloadHeight(this, height)
        ClipService.startFetch(this, url, height)
    }

    private fun pickSubtitleNow() {
        if (JobBus.state.value.source == null) {
            toast(getString(R.string.msg_no_video))
            return
        }
        try {
            pickSubtitle.launch(arrayOf("text/*", "application/x-subrip", "*/*"))
        } catch (e: Exception) {
            toast(getString(R.string.sub_failed))
        }
    }

    /** Quick presets fill the prompt; the user can still edit the words. */
    private fun setupPromptChips() {
        val chips = listOf(
            chipReaction to PromptPresets.REACTION,
            chipFunny to PromptPresets.FUNNY,
            chipHighlight to PromptPresets.HIGHLIGHT
        )
        chips.forEach { (chip, preset) ->
            chip.setOnClickListener {
                editPrompt.setText(preset.instruction)
                editPrompt.setSelection(editPrompt.text.length)
                paintPromptChips()
                savePromptToProject(preset.instruction)
            }
        }
        editPrompt.addTextChangedListener(object : android.text.TextWatcher {
            override fun afterTextChanged(t: android.text.Editable?) = paintPromptChips()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
        })
    }

    private fun paintPromptChips() {
        if (!::editPrompt.isInitialized) return
        val active = PromptPresets.matching(editPrompt.text.toString())
        val chips = listOf(
            chipReaction to PromptPresets.REACTION,
            chipFunny to PromptPresets.FUNNY,
            chipHighlight to PromptPresets.HIGHLIGHT
        )
        chips.forEach { (chip, preset) ->
            val on = active?.id == preset.id
            chip.setBackgroundResource(
                if (on) R.drawable.btn_gradient else R.drawable.btn_secondary
            )
            chip.setTextColor(
                ContextCompat.getColor(
                    this, if (on) R.color.accent_ink else R.color.text
                )
            )
        }
    }

    /** Prompt lives in the active project folder, not just in prefs. */
    private fun savePromptToProject(prompt: String) {
        val id = JobBus.state.value.projectId ?: return
        promptProjectId = id
        lifecycleScope.launch(Dispatchers.IO) {
            ProjectStore.list(this@MainActivity)
                .firstOrNull { it.id == id }
                ?.let { ProjectStore.savePrompt(it, prompt) }
        }
    }

    private fun onAnalyze() {
        if (JobBus.state.value.source == null) {
            toast(getString(R.string.msg_no_video))
            return
        }
        if (Prefs.apiKey(this).isBlank()) {
            toast(getString(R.string.msg_no_key))
            return
        }
        if (selectedModel().isBlank()) {
            toast(getString(R.string.msg_pick_model))
            return
        }
        if (JobBus.state.value.busy) {
            toast(getString(R.string.msg_busy))
            return
        }
        Prefs.save(
            this,
            editBase.text.toString().trim(),
            editKey.text.toString().trim(),
            selectedModel()
        )
        Prefs.setQualityCheck(this, checkQc.isChecked)
        Prefs.setStrictMode(this, checkStrict.isChecked)
        Prefs.setAutoCut(this, checkAutoCut.isChecked)
        val count = selectedCount()
        val target = (editTarget.text.toString().toIntOrNull() ?: 60).coerceIn(10, 3600)
        editTarget.setText(target.toString())
        Prefs.setTargetSeconds(this, target)
        Prefs.setClipCount(this, count)
        val prompt = editPrompt.text.toString().trim()
        Prefs.setCustomPrompt(this, prompt)
        savePromptToProject(prompt)
        // Strict mode needs a real count to aim at; "no limit" cannot be exact.
        if (checkStrict.isChecked && count <= 0) {
            toast(getString(R.string.msg_strict_needs_count))
            return
        }
        ClipService.startAnalyze(this, count, target, checkStrict.isChecked, checkAutoCut.isChecked, prompt)
    }

    private fun onRender() {
        if (JobBus.state.value.source == null) {
            toast(getString(R.string.msg_no_video))
            return
        }
        if (JobBus.state.value.clips.isEmpty()) {
            toast(getString(R.string.msg_no_analysis))
            return
        }
        if (JobBus.state.value.busy) {
            toast(getString(R.string.msg_busy))
            return
        }
        val layout = when (spinnerLayout.selectedItemPosition) {
            1 -> "zoom"
            2 -> "fit"
            else -> "blur"
        }
        val crop = when (spinnerCrop.selectedItemPosition) {
            0 -> "left"
            2 -> "right"
            else -> "centre"
        }
        val size = selectedSize()
        Prefs.setSize(this, size)
        Prefs.setAutoCut(this, checkAutoCut.isChecked)
        requestBatteryExemptionOnce()
        val advice = JobBus.state.value.advice
        val choice = JobBus.state.value.choice
        val seconds = advice?.seconds(choice) ?: 0
        val count = advice?.count(choice) ?: 0
        ClipService.startRender(
            this, layout, crop, size, seconds, count, checkAutoCut.isChecked
        )
    }

    /**
     * Save means save: copy the result into the gallery first and say so,
     * then offer sharing. Before, this button only opened a share sheet
     * with a file:// URI that Android refused.
     */
    private fun onDownload() {
        val out = JobBus.state.value.output ?: return
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    Storage.saveToGallery(this@MainActivity, out)
                } catch (e: Exception) {
                    null
                }
            }
            if (saved != null) {
                toast(getString(R.string.msg_saved_gallery))
                try {
                    val share = Intent(Intent.ACTION_SEND)
                    share.type = "video/mp4"
                    share.putExtra(Intent.EXTRA_STREAM, saved)
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    startActivity(Intent.createChooser(share, getString(R.string.btn_download)))
                } catch (_: Exception) {
                }
            } else {
                toast(getString(R.string.msg_save_failed, out.name))
                shareFile(out)
            }
        }
    }

    /** Battery optimisation can freeze a long ffmpeg run; ask once. */
    private fun requestBatteryExemptionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        if (Prefs.batteryAsked(this)) return
        Prefs.setBatteryAsked(this)
        try {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) return
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (_: Exception) {
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            == PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
