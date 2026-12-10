package com.kamiclip.kaminarich

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File

/**
 * Runs download / import / analyse / render as a foreground service so the job
 * survives the activity being destroyed, the screen turning off, or the user
 * leaving the app. Progress is published through [JobBus] and the notification.
 */
class ClipService : Service() {

    companion object {
        const val ACTION_FETCH = "com.kamiclip.kaminarich.FETCH"
        const val ACTION_IMPORT = "com.kamiclip.kaminarich.IMPORT"
        const val ACTION_ANALYZE = "com.kamiclip.kaminarich.ANALYZE"
        const val ACTION_RENDER = "com.kamiclip.kaminarich.RENDER"
        const val ACTION_CANCEL = "com.kamiclip.kaminarich.CANCEL"

        const val EXTRA_URL = "url"
        const val EXTRA_URI = "uri"
        const val EXTRA_LAYOUT = "layout"
        const val EXTRA_CROP = "crop"
        const val EXTRA_SIZE = "size"
        const val EXTRA_COUNT = "count"
        const val EXTRA_TARGET = "target"
        const val EXTRA_HEIGHT = "height"
        const val EXTRA_STRICT = "strict"
        const val EXTRA_AUTOCUT = "autocut"
        const val EXTRA_SECONDS = "seconds"
        const val EXTRA_PROMPT = "prompt"

        private const val CHANNEL = "kamiclip_job"
        private const val NOTIF_ID = 4711
        private const val DONE_ID = 4712

        fun startFetch(ctx: Context, url: String, height: Int) {
            val i = Intent(ctx, ClipService::class.java)
                .setAction(ACTION_FETCH)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_HEIGHT, height)
            start(ctx, i)
        }

        /** Analyses a video the user picked from storage. */
        fun startImport(ctx: Context, uri: Uri) {
            val i = Intent(ctx, ClipService::class.java)
                .setAction(ACTION_IMPORT)
                .putExtra(EXTRA_URI, uri.toString())
            start(ctx, i)
        }

        fun startAnalyze(
            ctx: Context, count: Int, target: Int, strict: Boolean, autoCut: Boolean,
            prompt: String = ""
        ) {
            val i = Intent(ctx, ClipService::class.java)
                .setAction(ACTION_ANALYZE)
                .putExtra(EXTRA_COUNT, count)
                .putExtra(EXTRA_TARGET, target)
                .putExtra(EXTRA_STRICT, strict)
                .putExtra(EXTRA_AUTOCUT, autoCut)
                .putExtra(EXTRA_PROMPT, prompt)
            start(ctx, i)
        }

        /**
         * [seconds] and [count] are the budget the user chose for this render:
         * either the typed request or the AI's suggestion.
         */
        fun startRender(
            ctx: Context,
            layout: String,
            crop: String,
            size: String,
            seconds: Int,
            count: Int,
            autoCut: Boolean = false
        ) {
            val i = Intent(ctx, ClipService::class.java)
                .setAction(ACTION_RENDER)
                .putExtra(EXTRA_LAYOUT, layout)
                .putExtra(EXTRA_CROP, crop)
                .putExtra(EXTRA_SIZE, size)
                .putExtra(EXTRA_SECONDS, seconds)
                .putExtra(EXTRA_COUNT, count)
                .putExtra(EXTRA_AUTOCUT, autoCut)
            start(ctx, i)
        }

        fun cancel(ctx: Context) {
            start(ctx, Intent(ctx, ClipService::class.java).setAction(ACTION_CANCEL))
        }

        private fun start(ctx: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent)
            } else {
                ctx.startService(intent)
            }
        }
    }

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastNotified = -100
    private var foregroundStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        // Must call startForeground quickly or the system kills us.
        startForegroundCompat(buildNotification(Lang.s(R.string.notif_preparing), -1))

        if (action == ACTION_CANCEL) {
            job?.cancel()
            job = null
            JobBus.fail(Lang.s(R.string.err_cancelled))
            stopEverything()
            return START_NOT_STICKY
        }

        if (job?.isActive == true) {
            JobBus.log(Lang.s(R.string.err_busy))
            return START_NOT_STICKY
        }

        if (scope.coroutineContext[Job]?.isActive != true) {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }
        lastNotified = -100
        acquireLocks()
        job = when (action) {
            ACTION_FETCH -> scope.launch {
                runFetch(
                    intent?.getStringExtra(EXTRA_URL).orEmpty(),
                    intent?.getIntExtra(EXTRA_HEIGHT, 720) ?: 720
                )
            }
            ACTION_IMPORT -> scope.launch { runImport(intent?.getStringExtra(EXTRA_URI).orEmpty()) }
            ACTION_ANALYZE -> scope.launch {
                runAnalyze(
                    intent?.getIntExtra(EXTRA_COUNT, 5) ?: 5,
                    intent?.getIntExtra(EXTRA_TARGET, 60) ?: 60,
                    intent?.getBooleanExtra(EXTRA_STRICT, false) ?: false,
                    intent?.getBooleanExtra(EXTRA_AUTOCUT, false) ?: false,
                    intent?.getStringExtra(EXTRA_PROMPT).orEmpty()
                )
            }
            ACTION_RENDER -> scope.launch {
                runRender(
                    intent?.getStringExtra(EXTRA_LAYOUT) ?: "blur",
                    intent?.getStringExtra(EXTRA_CROP) ?: "centre",
                    intent?.getStringExtra(EXTRA_SIZE) ?: "720",
                    intent?.getIntExtra(EXTRA_SECONDS, 0) ?: 0,
                    intent?.getIntExtra(EXTRA_COUNT, 0) ?: 0,
                    intent?.getBooleanExtra(EXTRA_AUTOCUT, false) ?: false
                )
            }
            else -> {
                JobBus.idle()
                stopEverything()
                null
            }
        }
        job?.invokeOnCompletion {
            releaseLocks()
            stopEverything()
        }
        return START_NOT_STICKY
    }

    private suspend fun runFetch(url: String, height: Int) {
        JobBus.begin(JobBus.Kind.FETCH, Lang.s(R.string.stage_fetch_info))
        notify(Lang.s(R.string.notif_fetch_info), 0)
        try {
            val r = YouTubeExtractor.fetch(
                applicationContext, url, height,
                onLog = { JobBus.log(it) },
                onProgress = { p, stage ->
                    if (p >= 0) {
                        JobBus.progress(p, stage)
                        notify(stage, p)
                    }
                }
            )
            val src = r.source
            if (r.error != null || src == null) {
                val msg = r.error ?: Lang.s(R.string.err_video_missing)
                JobBus.fail(msg)
                notify(Lang.s(R.string.notif_fetch_failed, msg), -1, done = true)
                return
            }
            // Every fetch becomes its own persistent project: video and
            // transcript move into its folder, old projects stay untouched.
            val project = ProjectStore.create(applicationContext, src, r.transcript, url)
            val stored = src.copy(file = File(project.dir, project.videoFile).absolutePath)
            JobBus.finishFetch(stored, r.transcript, project.id, project.name)
            JobBus.log(Lang.s(R.string.log_project_saved, project.name))
            JobBus.log(Lang.s(R.string.log_file, File(stored.file).name))
            notify(Lang.s(R.string.notif_video_ready, src.title), 100, done = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            JobBus.fail(e.message ?: Lang.s(R.string.err_fetch))
            notify(Lang.s(R.string.notif_fetch_failed, e.message ?: ""), -1, done = true)
        }
    }

    /** Copies a picked video into the work dir, then hands it to the normal flow. */
    private suspend fun runImport(uriText: String) {
        if (uriText.isBlank()) {
            JobBus.fail(Lang.s(R.string.err_video_missing))
            return
        }
        JobBus.begin(JobBus.Kind.FETCH, Lang.s(R.string.stage_importing))
        notify(Lang.s(R.string.stage_importing), -1)
        try {
            val src = Storage.importVideo(applicationContext, Uri.parse(uriText))
            val project = ProjectStore.create(applicationContext, src, "", "")
            val stored = src.copy(file = File(project.dir, project.videoFile).absolutePath)
            JobBus.finishFetch(stored, "", project.id, project.name)
            JobBus.log(Lang.s(R.string.log_project_saved, project.name))
            JobBus.log(Lang.s(R.string.msg_imported, src.title))
            notify(Lang.s(R.string.notif_video_ready, src.title), 100, done = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            JobBus.fail(e.message ?: Lang.s(R.string.msg_import_failed, ""))
            notify(Lang.s(R.string.notif_fetch_failed, e.message ?: ""), -1, done = true)
        }
    }

    private suspend fun runAnalyze(
        count: Int, target: Int, strict: Boolean, autoCut: Boolean, prompt: String = ""
    ) {
        val src = JobBus.state.value.source
        if (src == null) {
            JobBus.fail(Lang.s(R.string.err_no_video_fetch))
            return
        }
        val key = Prefs.apiKey(this)
        val model = Prefs.model(this)
        if (key.isBlank()) {
            JobBus.fail(Lang.s(R.string.err_no_key))
            return
        }
        if (model.isBlank()) {
            JobBus.fail(Lang.s(R.string.err_no_model))
            return
        }
        currentProject()?.let { ProjectStore.savePrompt(it, prompt) }
        if (prompt.isNotBlank()) JobBus.log("Instruksi momen: ${prompt.take(120)}")
        JobBus.begin(JobBus.Kind.ANALYZE, Lang.s(R.string.stage_timeline))
        notify(Lang.s(R.string.stage_timeline), 0)
        try {
            val analysis = StoryClipper.run(
                applicationContext,
                StoryClipper.Config(
                    baseUrl = Prefs.baseUrl(this),
                    apiKey = key,
                    model = model,
                    count = count,
                    targetSeconds = target,
                    qc = Prefs.qualityCheck(this),
                    strict = strict,
                    autoCut = autoCut,
                    customPrompt = prompt
                ),
                src,
                JobBus.state.value.transcript,
                onLog = { JobBus.log(it) },
                onProgress = { p ->
                    JobBus.progress(p.pct, p.stage)
                    notify(p.stage, p.pct)
                }
            )
            currentProject()?.let {
                ProjectStore.saveAnalysis(it, analysis.clips, analysis.advice)
            }
            JobBus.finishAnalyze(analysis)
            JobBus.log(
                Lang.s(
                    R.string.log_ai_picked, analysis.clips.size,
                    "%.0f".format(analysis.clips.sumOf { it.duration })
                )
            )
            if (analysis.advice.suggested != analysis.advice.requested) {
                JobBus.log(
                    Lang.s(
                        R.string.log_advice_ready,
                        analysis.advice.requested, analysis.advice.suggested
                    )
                )
            }
            notify(Lang.s(R.string.stage_analyzed, analysis.clips.size), 100, done = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            JobBus.fail(e.message ?: Lang.s(R.string.err_analyze))
            JobBus.log(Lang.s(R.string.log_error, e.message ?: ""))
            notify(Lang.s(R.string.notif_analyze_failed), -1, done = true)
        }
    }

    /**
     * [seconds] and [count] are the budget the user picked in the result card
     * (requested or suggested). 0 means "use the clips exactly as analysed".
     */
    private suspend fun runRender(
        layout: String,
        crop: String,
        size: String,
        seconds: Int,
        count: Int,
        autoCut: Boolean = false
    ) {
        val src = JobBus.state.value.source
        val analysed = JobBus.state.value.clips
        if (src == null) {
            JobBus.fail(Lang.s(R.string.err_video_missing))
            return
        }
        if (analysed.isEmpty()) {
            JobBus.fail(Lang.s(R.string.err_no_clips_analyze))
            return
        }
        // The chosen budget is applied here, not at analysis time, so the user
        // can switch between the request and the AI's suggestion without
        // re-running the whole analysis.
        val clips = if (seconds > 0) {
            DurationAdvice.apply(analysed, seconds, count)
        } else {
            analysed
        }
        if (clips.isEmpty()) {
            JobBus.fail(Lang.s(R.string.err_no_clips_analyze))
            return
        }
        if (seconds > 0) {
            JobBus.log(
                Lang.s(
                    R.string.log_render_budget,
                    clips.size, "%.0f".format(clips.sumOf { it.duration }), seconds
                )
            )
        }
        JobBus.begin(JobBus.Kind.RENDER, Lang.s(R.string.stage_render_start, clips.size))
        notify(Lang.s(R.string.stage_render_start, clips.size), 0)
        try {
            val result = VideoRenderer.render(
                applicationContext, src.file, clips, layout, crop, size,
                onLog = { JobBus.log(it) },
                onProgress = { p, stage ->
                    JobBus.progress(p, stage)
                    notify(stage, p)
                },
                autoCut = autoCut
            )
            // Results are copied into the project folder too, so reopening
            // the session later still shows them.
            val proj = currentProject()
            val savedOutputs = if (proj != null) {
                ProjectStore.saveOutputs(applicationContext, proj, result.clips)
            } else result.clips
            val savedCombined = savedOutputs.firstOrNull { it.name == result.combined.name }
                ?: result.combined
            JobBus.finishRender(savedCombined, savedOutputs)
            JobBus.log(Lang.s(R.string.log_merged, result.combined.displayPath))
            JobBus.log(Lang.s(R.string.log_separate, result.clips.size))
            notify(Lang.s(R.string.notif_render_done, result.clips.size), 100, done = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            JobBus.fail(e.message ?: Lang.s(R.string.err_render))
            JobBus.log(Lang.s(R.string.log_error, e.message ?: ""))
            notify(Lang.s(R.string.notif_render_failed), -1, done = true)
        }
    }

    private fun currentProject(): ProjectStore.Project? {
        val id = JobBus.state.value.projectId ?: return null
        return ProjectStore.list(applicationContext).firstOrNull { it.id == id }
    }

    // ---- locks -------------------------------------------------------------

    private fun acquireLocks() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kamiclip:job").apply {
                setReferenceCounted(false)
                acquire(60L * 60 * 1000)
            }
        } catch (_: Exception) {
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "kamiclip:wifi").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        wakeLock = null
        wifiLock = null
    }

    // ---- notification ------------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL,
            Lang.s(R.string.notif_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        ch.setShowBadge(false)
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(text: String, pct: Int, done: Boolean = false): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(!done)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (pct >= 0) b.setProgress(100, pct, false)
        return b.build()
    }

    private fun notify(text: String, pct: Int, done: Boolean = false) {
        // Throttle: the statistics callback fires many times per second.
        if (!done && pct >= 0 && pct == lastNotified) return
        lastNotified = pct
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(if (done) DONE_ID else NOTIF_ID, buildNotification(text, pct, done))
    }

    private fun startForegroundCompat(n: Notification) {
        if (foregroundStarted) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, n)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
        foregroundStarted = true
    }

    private fun stopEverything() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {
        }
        foregroundStarted = false
        stopSelf()
    }

    override fun onDestroy() {
        releaseLocks()
        scope.cancel()
        super.onDestroy()
    }
}
