package com.quantumbilling.screenrecorder.record

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.quantumbilling.screenrecorder.R
import com.quantumbilling.screenrecorder.data.Prefs

/**
 * Invisible activity used by the record button, app shortcuts and the
 * Quick Settings tile. It asks for the permissions it needs and for screen
 * capture consent, then hands the result to [RecorderService].
 */
class CaptureRequestActivity : ComponentActivity() {
    private var action: String = Actions.RECORD
    private var fromApp = false

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { askConsent() }

    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            val svc = Intent(this, RecorderService::class.java)
                .setAction(if (action == Actions.SCREENSHOT) Actions.SHOT_WITH_CONSENT else Actions.START_WITH_CONSENT)
                .putExtra(Actions.EXTRA_RESULT_CODE, r.resultCode)
                .putExtra(Actions.EXTRA_RESULT_DATA, r.data)
                .putExtra(Actions.EXTRA_NO_COUNTDOWN, action == Actions.RECORD_NOW)
            ContextCompat.startForegroundService(this, svc)
            if (action != Actions.SCREENSHOT && fromApp && Prefs.get(this).hideAppOnStart) {
                startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } else {
            Toast.makeText(this, R.string.msg_need_consent, Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent, savedInstanceState == null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent, true)
    }

    private fun handle(intent: Intent?, fresh: Boolean) {
        action = intent?.action ?: Actions.RECORD
        android.util.Log.i("QRecCapture", "action $action busy=${RecorderState.isBusy} fresh=$fresh")
        fromApp = intent?.getBooleanExtra(Actions.EXTRA_FROM_APP, false) ?: false
        when (action) {
            Actions.STOP, Actions.PAUSE, Actions.RESUME, Actions.TOGGLE_DRAW, Actions.TOGGLE_FACECAM, Actions.TOGGLE_MIC -> {
                if (RecorderState.isBusy) RecorderService.send(this, action)
                finish()
            }
            Actions.RECORD, Actions.RECORD_NOW, Actions.SCREENSHOT -> {
                if (RecorderState.isBusy) {
                    if (action == Actions.SCREENSHOT && RecorderState.isRecording) RecorderService.send(this, Actions.TAKE_SHOT)
                    else Toast.makeText(this, R.string.msg_busy, Toast.LENGTH_SHORT).show()
                    finish()
                    return
                }
                if (fresh) requestNeeded()
            }
            else -> finish()
        }
    }

    private fun requestNeeded() {
        val s = Prefs.get(this)
        val need = mutableListOf<String>()
        fun missing(p: String) = ContextCompat.checkSelfPermission(this, p) != PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= 33 && missing(Manifest.permission.POST_NOTIFICATIONS)) need += Manifest.permission.POST_NOTIFICATIONS
        if (action != Actions.SCREENSHOT) {
            if (s.audio != com.quantumbilling.screenrecorder.data.AudioSource.NONE && missing(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
            if (s.facecam && missing(Manifest.permission.CAMERA)) need += Manifest.permission.CAMERA
        }
        if (Build.VERSION.SDK_INT < 29 && missing(Manifest.permission.WRITE_EXTERNAL_STORAGE)) need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (need.isEmpty()) askConsent() else permissions.launch(need.toTypedArray())
    }

    private fun askConsent() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        runCatching { consent.launch(mpm.createScreenCaptureIntent()) }.onFailure { finish() }
    }
}
