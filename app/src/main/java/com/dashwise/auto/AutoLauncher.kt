package com.dashwise.auto

import com.dashwise.i18n.t

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.car.app.connection.CarConnection
import androidx.car.app.notification.CarAppExtender
import androidx.car.app.notification.CarPendingIntent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.dashwise.AppContainer
import com.dashwise.DebugLog
import com.dashwise.R

/**
 * Opening DashWise when Android Auto starts.
 *
 * If DashWise isn't on the car screen a few seconds after Android Auto starts, this puts a heads-up
 * "Tap to open DashWise" on the car screen.
 * Android Auto only lets an app open itself through such a tap – there is no silent way.
 */
object AutoLauncher {
    private const val CHANNEL = "car_open"
    private const val NOTIFICATION_ID = 77
    private const val WAIT_MS = 8_000L

    /** Open DashWise sessions on the car screen: the tiles and the dashboard each have their own. */
    private val sessions = java.util.concurrent.atomic.AtomicInteger()
    val sessionOpen: Boolean get() = sessions.get() > 0

    fun sessionOpened() {
        sessions.incrementAndGet()
        appContext?.let { NotificationManagerCompat.from(it).cancel(NOTIFICATION_ID) }
    }

    fun sessionClosed() {
        sessions.updateAndGet { maxOf(0, it - 1) }
    }

    private var appContext: Context? = null
    private val main = Handler(Looper.getMainLooper())
    private var lastType = CarConnection.CONNECTION_TYPE_NOT_CONNECTED

    fun start(context: Context, c: AppContainer) {
        appContext = context.applicationContext
        main.post {
            runCatching {
                CarConnection(context).type.observeForever { type ->
                    if (type == lastType) return@observeForever
                    lastType = type
                    c.parking.projecting = type == CarConnection.CONNECTION_TYPE_PROJECTION
                    if (type == CarConnection.CONNECTION_TYPE_PROJECTION) {
                        carLog("Android Auto started")
                        main.postDelayed({ maybePrompt(context, c) }, WAIT_MS)
                    } else {
                        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
                    }
                }
            }.onFailure { carError("could not watch the Android Auto connection", it) }
        }
    }

    private fun maybePrompt(context: Context, c: AppContainer) {
        carGuard("open-on-car prompt", {}) { prompt(context, c) }
    }

    private fun prompt(context: Context, c: AppContainer) {
        if (sessionOpen || lastType != CarConnection.CONNECTION_TYPE_PROJECTION || !c.prefs.autoOpen) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Open on the car screen", NotificationManager.IMPORTANCE_HIGH))
        val open = CarPendingIntent.getCarApp(
            context, 0,
            Intent(Intent.ACTION_VIEW).setComponent(ComponentName(context, carService(c.prefs.autoDashboard))),
            0,
        )
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_obd)
            .setContentTitle(t("DashWise"))
            .setContentText(t("Tap to open DashWise"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .extend(
                CarAppExtender.Builder()
                    .setContentTitle(t("DashWise"))
                    .setContentText(t("Tap to open DashWise"))
                    .setContentIntent(open)
                    .setImportance(NotificationManager.IMPORTANCE_HIGH)
                    .build(),
            )
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n) }
            .onSuccess { carLog("asked on the car screen to open DashWise") }
            .onFailure { carError("could not post the open-on-car notification", it) }
    }
}

/**
 * Wakes the app when the phone connects to a Bluetooth device (wireless Android Auto starts over
 * Bluetooth), so [AutoLauncher] is watching when Android Auto comes up. Does nothing else.
 */
class BluetoothWakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED) return
        // Creating the Application (ObdApp) already starts AutoLauncher.
    }
}
