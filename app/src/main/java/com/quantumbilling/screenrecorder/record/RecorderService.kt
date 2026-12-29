package com.quantumbilling.screenrecorder.record

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.quantumbilling.screenrecorder.App
import com.quantumbilling.screenrecorder.R
import com.quantumbilling.screenrecorder.core.NativeCore
import com.quantumbilling.screenrecorder.data.Prefs
import com.quantumbilling.screenrecorder.data.Recordings
import com.quantumbilling.screenrecorder.data.Settings
import com.quantumbilling.screenrecorder.overlay.BubbleOverlay
import com.quantumbilling.screenrecorder.overlay.CountdownOverlay
import com.quantumbilling.screenrecorder.overlay.DrawOverlay
import com.quantumbilling.screenrecorder.overlay.FacecamOverlay
import com.quantumbilling.screenrecorder.overlay.canDrawOverlays
import com.quantumbilling.screenrecorder.ui.MainActivity
import com.quantumbilling.screenrecorder.util.ShakeDetector
import com.quantumbilling.screenrecorder.util.ShowTouches
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Foreground service that owns the MediaProjection, the VirtualDisplay, the
 * native recorder and all overlays for one recording (or one screenshot).
 */
class RecorderService : LifecycleService() {

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var handle = 0L
    private var encoderSurface: Surface? = null
    private var pfd: ParcelFileDescriptor? = null
    private var outUri: Uri? = null
    private var audio: AudioCapture? = null
    private var micIndex = -1
    private var micMuted = false
    private var paused = false
    private var videoW = 0
    private var videoH = 0
    private var dpi = 0
    private var ticker: Job? = null
    private var skipCountdown: CompletableDeferred<Unit>? = null
    private var countdownJob: Job? = null
    private var settings: Settings = Settings()
    private var stopping = false

    private val countdown by lazy { CountdownOverlay(this, onSkip = { skipCountdown?.complete(Unit) }, onCancel = { cancelCountdown() }) }
    private val bubble by lazy {
        BubbleOverlay(this, object : BubbleOverlay.Listener {
            override fun onStop() = stopRecording()
            override fun onTogglePause() = togglePause()
            override fun onScreenshot() = takeScreenshotWhileRecording()
            override fun onDraw() = toggleDraw()
            override fun onFacecam() = toggleFacecam()
            override fun onToggleMic() = toggleMic()
        })
    }
    private val draw by lazy { DrawOverlay(this) {} }
    private val facecam by lazy { FacecamOverlay(this, this) }
    private val touches by lazy { ShowTouches(this) }
    private val shake by lazy { ShakeDetector(this) { main.post { stopRecording() } } }
    private var screenOffReceiver: BroadcastReceiver? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        Log.i(TAG, "command ${intent?.action}")
        when (intent?.action) {
            Actions.START_WITH_CONSENT -> startFromConsent(intent, screenshotOnly = false)
            Actions.SHOT_WITH_CONSENT -> startFromConsent(intent, screenshotOnly = true)
            Actions.STOP -> if (handle != 0L) stopRecording() else if (RecorderState.state.value is RecState.Countdown) cancelCountdown()
            Actions.PAUSE -> if (!paused) togglePause()
            Actions.RESUME -> if (paused) togglePause()
            Actions.TOGGLE_PAUSE -> togglePause()
            Actions.TAKE_SHOT -> takeScreenshotWhileRecording()
            Actions.TOGGLE_DRAW -> toggleDraw()
            Actions.TOGGLE_FACECAM -> toggleFacecam()
            Actions.TOGGLE_MIC -> toggleMic()
            Actions.SKIP_COUNTDOWN -> skipCountdown?.complete(Unit)
            Actions.CANCEL -> cancelCountdown()
        }
        return START_NOT_STICKY
    }

    // ---- starting ----

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun startFromConsent(intent: Intent, screenshotOnly: Boolean) {
        if (projection != null) {
            RecorderState.messages.tryEmit(R.string.msg_busy)
            return
        }
        settings = Prefs.get(this)
        val code = intent.getIntExtra(Actions.EXTRA_RESULT_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Actions.EXTRA_RESULT_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(Actions.EXTRA_RESULT_DATA)
        if (data == null) {
            finish()
            return
        }
        // The service must be in the foreground with the right types before
        // the projection is created (required from Android 10, enforced on 14).
        var types = 0
        if (Build.VERSION.SDK_INT >= 29) types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (!screenshotOnly && Build.VERSION.SDK_INT >= 30) {
            if (settings.audio.usesMic && granted(Manifest.permission.RECORD_AUDIO)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (settings.facecam && granted(Manifest.permission.CAMERA)) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        RecorderState.state.value = RecState.Starting
        runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(getString(R.string.preparing), null), types)
        }.onFailure {
            Log.e(TAG, "startForeground", it)
            toast(R.string.msg_start_failed)
            finish()
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = runCatching { mpm.getMediaProjection(code, data) }.getOrNull()
        if (mp == null) {
            toast(R.string.msg_need_consent)
            finish()
            return
        }
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post { if (handle != 0L) stopRecording() else if (!screenshotOnly) cancelCountdown() }
            }
        }, main)
        readMetrics()
        if (screenshotOnly) {
            lifecycleScope.launch { oneShotScreenshot() }
            return
        }
        val noCountdown = intent.getBooleanExtra(Actions.EXTRA_NO_COUNTDOWN, false)
        countdownJob = lifecycleScope.launch {
            val n = if (noCountdown) 0 else settings.countdown
            if (n > 0) runCountdown(n)
            beginRecording()
        }
    }

    private fun readMetrics() {
        val wm = getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            videoW = b.width(); videoH = b.height()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(dm)
            videoW = dm.widthPixels; videoH = dm.heightPixels
        }
        dpi = resources.displayMetrics.densityDpi
    }

    private suspend fun runCountdown(seconds: Int) {
        val skip = CompletableDeferred<Unit>()
        skipCountdown = skip
        val overlay = canDrawOverlays(this)
        if (overlay) countdown.show(seconds)
        for (i in seconds downTo 1) {
            RecorderState.state.value = RecState.Countdown(i)
            if (overlay) countdown.update(i)
            notify(buildNotification(getString(R.string.notif_countdown, i), null))
            if (withTimeoutOrNull(1000) { skip.await() } != null) break
        }
        countdown.hide()
        skipCountdown = null
        delay(150) // let the overlay leave the screen before the first frame
    }

    private fun cancelCountdown() {
        countdownJob?.cancel()
        countdown.hide()
        if (handle == 0L) finish()
    }

    private fun beginRecording() {
        val mp = projection ?: return finish()
        val s = settings
        val cfg = NativeCore.computeConfig(videoW, videoH, s.resolution, s.fps, s.bitrateKbps, s.orientation)
        val name = Screenshots.fileStem("Screen") + ".mp4"
        val uri = Recordings.createVideo(this, name)
        val fd = uri?.let { runCatching { contentResolver.openFileDescriptor(it, "rw") }.getOrNull() }
        if (uri == null || fd == null) {
            uri?.let { Recordings.delete(this, it) }
            toast(R.string.msg_start_failed)
            return finish()
        }
        outUri = uri
        pfd = fd

        val micOk = granted(Manifest.permission.RECORD_AUDIO)
        if (s.audio.usesMic && !micOk) toast(R.string.msg_no_mic)
        val capture = AudioCapture.create(mp, internal = s.audio.usesInternal && micOk, mic = s.audio.usesMic && micOk)
        audio = capture
        micIndex = capture.indexOf(AudioCapture.Kind.MIC)

        handle = NativeCore.recorderCreate(
            fd.fd, cfg[0], cfg[1], cfg[2], cfg[3], s.hevc,
            AudioCapture.SAMPLE_RATE, 2, s.audioBitrateKbps * 1000,
            if (capture.isEmpty) null else capture.channelCounts,
        )
        if (handle == 0L) {
            toast(R.string.msg_encoder)
            cleanupFailed()
            return
        }
        val actual = NativeCore.recorderConfig(handle)
        val surface = NativeCore.recorderSurface(handle)
        if (actual == null || surface == null || !NativeCore.recorderStart(handle)) {
            NativeCore.recorderRelease(handle)
            handle = 0
            toast(R.string.msg_encoder)
            cleanupFailed()
            return
        }
        encoderSurface = surface
        val (w, h) = actual[0] to actual[1]
        display = runCatching {
            mp.createVirtualDisplay("QuantumRecorder", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main)
        }.getOrNull()
        if (display == null) {
            NativeCore.recorderStop(handle)
            handle = 0
            toast(R.string.msg_start_failed)
            cleanupFailed()
            return
        }
        if (micIndex >= 0) NativeCore.recorderSetGain(handle, micIndex, s.micGain)
        capture.start(handle)

        if (s.showTouches && !touches.enable()) RecorderState.messages.tryEmit(R.string.msg_touches_failed)
        if (canDrawOverlays(this)) {
            if (s.showBubble) {
                bubble.hasMic = micIndex >= 0
                bubble.show()
            }
            if (s.facecam && granted(Manifest.permission.CAMERA)) facecam.show()
        }
        if (s.shakeToStop) shake.start()
        if (s.stopOnScreenOff) registerScreenOff()

        paused = false
        publishState()
        ticker = lifecycleScope.launch {
            while (true) {
                publishState()
                delay(500)
            }
        }
    }

    private fun registerScreenOff() {
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (handle != 0L) {
                    RecorderState.messages.tryEmit(R.string.msg_stopped_screen_off)
                    stopRecording()
                }
            }
        }
        ContextCompat.registerReceiver(this, r, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        screenOffReceiver = r
    }

    // ---- while recording ----

    private var lastNotifiedPaused: Boolean? = null

    private fun publishState() {
        if (handle == 0L) return
        val elapsed = NativeCore.recorderElapsedMs(handle)
        val stats = NativeCore.recorderStats(handle)
        RecorderState.state.value = RecState.Recording(elapsed, paused, micMuted, stats?.getOrNull(1) ?: 0)
        bubble.update(NativeCore.formatDuration(elapsed), paused, micMuted)
        if (lastNotifiedPaused != paused) {
            lastNotifiedPaused = paused
            notify(buildNotification(getString(if (paused) R.string.notif_paused_title else R.string.notif_recording_title), elapsed))
        }
    }

    private fun togglePause() {
        if (handle == 0L) return
        paused = !paused
        if (paused) {
            NativeCore.recorderPause(handle)
            display?.surface = null
        } else {
            display?.surface = encoderSurface
            NativeCore.recorderResume(handle)
        }
        lastNotifiedPaused = null
        publishState()
    }

    private fun toggleMic() {
        if (handle == 0L || micIndex < 0) return
        micMuted = !micMuted
        NativeCore.recorderSetMuted(handle, micIndex, micMuted)
        publishState()
    }

    private fun toggleDraw() {
        if (!canDrawOverlays(this)) return
        if (draw.isShowing) draw.hide() else draw.show()
        Log.i(TAG, "draw overlay showing=${draw.isShowing}")
    }

    private fun toggleFacecam() {
        if (!canDrawOverlays(this) || !granted(Manifest.permission.CAMERA)) return
        if (facecam.isShowing) facecam.hide() else facecam.show()
    }

    /**
     * Points the VirtualDisplay at an ImageReader for one frame, then back.
     * A VirtualDisplay only draws when the screen changes, so a tiny overlay
     * is shown and removed to make sure a frame arrives.
     */
    private fun takeScreenshotWhileRecording() {
        val vd = display ?: return
        lifecycleScope.launch {
            val w = readerW()
            val h = readerH()
            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            bubble.setVisible(false)
            vd.surface = reader.surface
            var bmp: Bitmap? = null
            for (attempt in 0 until 3) {
                val pending = lifecycleScope.launch {
                    delay(60)
                    nudgeScreen()
                }
                bmp = grab(reader, w, h, timeoutMs = 1200)
                pending.cancel()
                if (bmp != null) break
            }
            vd.surface = if (paused) null else encoderSurface
            reader.close()
            bubble.setVisible(true)
            saveShot(bmp)
        }
    }

    /** Adds and removes an almost invisible 2x2 px overlay so the screen redraws. */
    private suspend fun nudgeScreen() {
        if (!canDrawOverlays(this)) return
        val wm = getSystemService(WindowManager::class.java)
        val v = android.view.View(this).apply { setBackgroundColor(0x01000000) }
        val p = com.quantumbilling.screenrecorder.overlay.overlayParams(2, 2, touchable = false)
        if (runCatching { wm.addView(v, p) }.isSuccess) {
            delay(80)
            runCatching { wm.removeViewImmediate(v) }
        }
    }

    private fun readerW() = NativeCore.recorderConfig(handle)?.get(0) ?: videoW
    private fun readerH() = NativeCore.recorderConfig(handle)?.get(1) ?: videoH

    private suspend fun grab(reader: ImageReader, w: Int, h: Int, skipFirst: Boolean = false, timeoutMs: Long = 2000): Bitmap? =
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                var skipped = !skipFirst
                reader.setOnImageAvailableListener({ r ->
                    val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                    if (!skipped) {
                        skipped = true
                        img.close()
                        return@setOnImageAvailableListener
                    }
                    val bmp = runCatching { Screenshots.imageToBitmap(img, w, h) }.getOrNull()
                    img.close()
                    r.setOnImageAvailableListener(null, null)
                    if (cont.isActive) cont.resume(bmp)
                }, main)
            }
        }

    private suspend fun saveShot(bmp: Bitmap?) {
        val uri = bmp?.let { withContext(Dispatchers.IO) { Screenshots.save(this@RecorderService, it) } }
        if (uri != null) {
            RecorderState.messages.tryEmit(R.string.msg_shot_saved)
            notifySaved(uri, isVideo = false)
        } else toast(R.string.msg_shot_failed)
    }

    private suspend fun oneShotScreenshot() {
        val mp = projection ?: return finish()
        delay(350) // the consent dialog needs a moment to leave the screen
        val reader = ImageReader.newInstance(videoW, videoH, PixelFormat.RGBA_8888, 2)
        val vd = runCatching {
            mp.createVirtualDisplay("QuantumShot", videoW, videoH, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, main)
        }.getOrNull()
        var bmp: Bitmap? = null
        if (vd != null) {
            for (attempt in 0 until 3) {
                bmp = grab(reader, videoW, videoH, timeoutMs = 1200)
                if (bmp != null) break
                nudgeScreen()
            }
        }
        vd?.release()
        reader.close()
        saveShot(bmp)
        finish()
    }

    // ---- stopping ----

    fun stopRecording() {
        if (handle == 0L || stopping) return
        stopping = true
        ticker?.cancel()
        RecorderState.state.value = RecState.Saving
        bubble.hide(); draw.hide(); facecam.hide()
        shake.stop()
        touches.restore()
        screenOffReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenOffReceiver = null
        val h = handle
        handle = 0
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                audio?.stop()
                display?.release()
                display = null
                NativeCore.recorderStop(h)
            }
            runCatching { pfd?.close() }
            pfd = null
            val uri = outUri
            outUri = null
            if (uri != null) {
                if (result > 0) {
                    Recordings.publish(this@RecorderService, uri, result)
                    RecorderState.lastSaved.value = uri
                    RecorderState.messages.tryEmit(R.string.msg_saved)
                    notifySaved(uri, isVideo = true)
                } else {
                    Recordings.delete(this@RecorderService, uri)
                    toast(R.string.msg_empty)
                }
            }
            finish()
        }
    }

    private fun cleanupFailed() {
        audio?.stop()
        audio = null
        runCatching { pfd?.close() }
        pfd = null
        outUri?.let { Recordings.delete(this, it) }
        outUri = null
        finish()
    }

    private fun finish() {
        runCatching { projection?.stop() }
        projection = null
        countdown.hide()
        RecorderState.state.value = RecState.Idle
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (handle != 0L) {
            // Service killed while recording: still try to finish the file.
            audio?.stop()
            display?.release()
            val r = NativeCore.recorderStop(handle)
            handle = 0
            runCatching { pfd?.close() }
            outUri?.let { if (r > 0) Recordings.publish(this, it, r) else Recordings.delete(this, it) }
        }
        bubble.hide(); draw.hide(); facecam.hide(); countdown.hide()
        shake.stop()
        touches.restore()
        runCatching { projection?.stop() }
        RecorderState.state.value = RecState.Idle
        super.onDestroy()
    }

    // ---- notifications ----

    private fun servicePi(action: String, req: Int): PendingIntent =
        PendingIntent.getService(this, req, Intent(this, RecorderService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun buildNotification(title: String, elapsedMs: Long?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = NotificationCompat.Builder(this, App.CH_RECORDING)
            .setSmallIcon(R.drawable.ic_record)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        val state = RecorderState.state.value
        if (state is RecState.Countdown) {
            b.addAction(R.drawable.ic_play, getString(R.string.countdown_tap), servicePi(Actions.SKIP_COUNTDOWN, 10))
            b.addAction(R.drawable.ic_close, getString(R.string.cancel), servicePi(Actions.CANCEL, 11))
        } else if (elapsedMs != null) {
            if (!paused) {
                b.setUsesChronometer(true).setWhen(System.currentTimeMillis() - elapsedMs).setShowWhen(true)
            } else b.setContentText(NativeCore.formatDuration(elapsedMs))
            b.addAction(R.drawable.ic_stop, getString(R.string.stop), servicePi(Actions.STOP, 1))
            b.addAction(
                if (paused) R.drawable.ic_play else R.drawable.ic_pause,
                getString(if (paused) R.string.resume else R.string.pause),
                servicePi(Actions.TOGGLE_PAUSE, 2),
            )
            b.addAction(R.drawable.ic_screenshot, getString(R.string.screenshot), servicePi(Actions.TAKE_SHOT, 3))
            if (canDrawOverlays(this)) b.addAction(R.drawable.ic_brush, getString(R.string.draw), servicePi(Actions.TOGGLE_DRAW, 4))
        }
        return b.build()
    }

    private fun notify(n: Notification) {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n) }
    }

    private fun notifySaved(uri: Uri, isVideo: Boolean) {
        val id = (System.currentTimeMillis() % 100000).toInt() + 100
        val mime = if (isVideo) "video/mp4" else "image/png"
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        val share = Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
            getString(R.string.share),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val delete = Intent(this, ControlReceiver::class.java).setAction(ControlReceiver.ACTION_DELETE)
            .putExtra(ControlReceiver.EXTRA_URI, uri).putExtra(ControlReceiver.EXTRA_NOTIF, id)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val n = NotificationCompat.Builder(this, App.CH_SAVED)
            .setSmallIcon(R.drawable.ic_record)
            .setContentTitle(getString(if (isVideo) R.string.notif_saved_title else R.string.notif_shot_saved))
            .setContentText(getString(R.string.notif_saved_text))
            .setContentIntent(PendingIntent.getActivity(this, id, view, flags))
            .setAutoCancel(true)
            .addAction(R.drawable.ic_share, getString(R.string.share), PendingIntent.getActivity(this, id + 1, share, flags))
            .addAction(R.drawable.ic_delete, getString(R.string.delete), PendingIntent.getBroadcast(this, id + 2, delete, flags))
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(id, n) }
    }

    private fun toast(res: Int) {
        main.post { Toast.makeText(applicationContext, res, Toast.LENGTH_LONG).show() }
        RecorderState.messages.tryEmit(res)
    }

    companion object {
        private const val TAG = "RecorderService"
        const val NOTIF_ID = 1

        fun send(ctx: Context, action: String) {
            runCatching { ctx.startService(Intent(ctx, RecorderService::class.java).setAction(action)) }
        }
    }
}
