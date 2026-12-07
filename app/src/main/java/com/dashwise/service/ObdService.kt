package com.dashwise.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.dashwise.AppContainer
import com.dashwise.ObdApp
import com.dashwise.R
import com.dashwise.ble.BleTransport
import com.dashwise.elm.ObdSession
import com.dashwise.i18n.t
import com.dashwise.ui.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Keeps the process (BLE link, logger, scanner, recorder) alive with the screen off.
 * Holds a partial wake lock while running so coroutine timers keep ticking in the car.
 */
class ObdService : Service() {

    private lateinit var c: AppContainer
    private val scope = MainScope()
    private var wakeLock: PowerManager.WakeLock? = null
    private var observer: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        c = (application as ObdApp).container
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, t("OBD connection"), NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            c.disconnect()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, notification("Starting…"),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
        } catch (e: Exception) {
            Log.e(TAG, "startForeground failed", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DashWise:link")
                .apply { acquire(12 * 60 * 60 * 1000L) }
        }
        // Restarted by the system after the process was killed: reconnect to the last adapter.
        if (intent == null && c.transport.state.value is BleTransport.LinkState.Idle) {
            c.prefs.lastAddress?.let { c.transport.connect(it) }
        }
        if (observer == null) {
            observer = scope.launch {
                combine(c.transport.state, c.session.state, c.logger.state, combine(c.scanner.progress, c.deepScan.state) { a, b -> a to b }, c.recorder.state) { link, s, log, scans, rec ->
                    val (scan, deep) = scans
                    buildString {
                        append(
                            when (link) {
                                is BleTransport.LinkState.Idle -> t("Off")
                                is BleTransport.LinkState.Connecting -> link.step + "…"
                                is BleTransport.LinkState.Waiting -> t("Reconnecting (attempt %1\$s)", link.attempt)
                                is BleTransport.LinkState.Ready -> when (s) {
                                    is ObdSession.State.Ready -> t("Connected")
                                    is ObdSession.State.Initializing -> t("Initializing adapter")
                                    is ObdSession.State.InitFailed -> t("Adapter connected, ECU not answering")
                                    ObdSession.State.Offline -> t("Connected")
                                }
                            },
                        )
                        if (log.recording) append(" · " + t("logging %1\$s rows", log.rows))
                        if (rec.recording) append(" · " + t("decode recording"))
                        if (scan.running) append(" · " + t("scan %1\$s", "${(scan.fraction * 100).toInt()} %"))
                        // "Help add your car" keeps going with the screen off; show where it is.
                        when {
                            deep?.recording?.running == true -> append(" · " + t("recording for your make"))
                            deep?.status == com.dashwise.deepscan.DeepScanState.Status.RUNNING ->
                                append(" · " + t("deep scan %1\$s", "${(deep.fraction * 100).toInt()} %"))
                            deep?.status == com.dashwise.deepscan.DeepScanState.Status.WAITING -> append(" · " + t("deep scan waits (park, engine idling)"))
                        }
                    }
                }.distinctUntilChanged().collect { text ->
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
                }
            }
        }
        return START_STICKY
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_stat_obd)
        .setContentTitle("DashWise")
        .setContentText(text)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        .addAction(
            0, t("Disconnect"),
            PendingIntent.getService(
                this, 1, Intent(this, ObdService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        .build()

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ObdService"
        private const val CHANNEL = "obd"
        private const val NOTIFICATION_ID = 1
        const val ACTION_STOP = "com.dashwise.STOP"
    }
}
