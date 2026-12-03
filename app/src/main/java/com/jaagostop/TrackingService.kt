package com.jaagostop

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Foreground service: phone lock ho tab bhi GPS track karta hai.
 *
 * Battery strategy:
 *  - ECO: destination door ho to BALANCED power (wifi/cell + kabhi-kabhi GPS), interval 10–90 s
 *    (low battery par 150 s). Interval itna rakha gaya hai ki 120 km/h par bhi alarm zone miss na ho.
 *  - PRECISE: radius ke ~3x andar ya ETA < 4 min par HIGH accuracy GPS har 3 s.
 *  - Alarm bajte hi GPS band.
 */
class TrackingService : Service() {

    companion object {
        const val ACTION_START = "com.jaagostop.START"
        const val ACTION_STOP = "com.jaagostop.STOP"
        const val ACTION_STOP_ALARM = "com.jaagostop.STOP_ALARM"
        private const val NOTIF_TRACK = 1
        private const val NOTIF_UPDATE = 2
        private const val NOTIF_ALARM = 3
        private const val MAX_SPEED = 33.0 // m/s (~120 km/h) safety assumption
        private const val PRECISE_MS = 3000L

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, TrackingService::class.java).setAction(ACTION_START))
        }

        fun send(ctx: Context, action: String) {
            try {
                ctx.startService(Intent(ctx, TrackingService::class.java).setAction(action))
            } catch (e: Exception) {
            }
        }
    }

    private lateinit var prefs: Prefs
    private lateinit var fused: FusedLocationProviderClient
    private var dest: Stop? = null
    private var currentPrecise: Boolean? = null
    private var currentInterval = 0L
    private var prevLoc: Location? = null
    private var minDist = Double.MAX_VALUE
    private var insideCount = 0
    private val notified = mutableSetOf<Int>()
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var alarmOn = false
    private var lastNotifText = ""

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { onLocation(it) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        fused = LocationServices.getFusedLocationProviderClient(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // intent null = system ne service restart ki (process kill ke baad)
        val action = intent?.action ?: if (prefs.tracking) ACTION_START else ACTION_STOP
        when (action) {
            ACTION_START -> startTrip()
            else -> {
                stopAll()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    /* ---------- start / stop ---------- */

    private fun startTrip() {
        val d = prefs.dest
        if (d == null || !hasLocationPermission()) {
            stopAll(); return
        }
        val fresh = !TripState.active || dest != d
        dest = d
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        try {
            ServiceCompat.startForeground(this, NOTIF_TRACK, buildTrackNotif("Searching for GPS signal…"), type)
        } catch (e: Exception) {
            stopAll(); return
        }
        if (fresh) {
            TripState.reset()
            minDist = Double.MAX_VALUE; insideCount = 0; notified.clear(); prevLoc = null
            alarmOn = false
            postUpdate("Tracking started", "The alarm will ring within ${Geo.fmtDist(prefs.radius.toDouble())} of ${d.name}.", force = true)
        }
        TripState.active = true
        prefs.tracking = true
        currentPrecise = null
        request(true, PRECISE_MS) // pehla fix jaldi mile
        TripState.changed()
    }

    private fun stopAll() {
        if (::fused.isInitialized) fused.removeLocationUpdates(callback)
        silenceAlarm()
        NotificationManagerCompat.from(this).cancel(NOTIF_ALARM)
        TripState.active = false
        TripState.alarmOn = false
        TripState.mode = "—"
        if (::prefs.isInitialized) prefs.tracking = false
        currentPrecise = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        TripState.changed()
    }

    override fun onDestroy() {
        fused.removeLocationUpdates(callback)
        silenceAlarm()
        TripState.active = false
        TripState.changed()
        super.onDestroy()
    }

    /* ---------- location requests ---------- */

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun request(precise: Boolean, intervalMs: Long) {
        if (currentPrecise == precise && (precise || abs(intervalMs - currentInterval) < currentInterval / 5)) return
        currentPrecise = precise
        currentInterval = intervalMs
        val req = if (precise) {
            LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, intervalMs)
                .setMinUpdateIntervalMillis(1000)
                .build()
        } else {
            LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, intervalMs)
                .setMinUpdateIntervalMillis(intervalMs / 2)
                .build()
        }
        fused.removeLocationUpdates(callback)
        fused.requestLocationUpdates(req, callback, Looper.getMainLooper())
        TripState.mode = if (precise) "Precise" else "Eco"
        TripState.intervalSec = intervalMs / 1000
    }

    @SuppressLint("MissingPermission")
    private fun oneShotPrecise() {
        fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
            .addOnSuccessListener { loc: Location? -> if (loc != null && loc.accuracy <= 1500f) onLocation(loc) }
    }

    private fun isLowBattery(): Boolean {
        val bm = getSystemService(BatteryManager::class.java) ?: return false
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return level in 1..19 && !bm.isCharging
    }

    /* ---------- core logic ---------- */

    private fun onLocation(loc: Location) {
        val d = dest ?: return
        if (alarmOn) return
        val radius = prefs.radius
        val dist = Geo.distance(loc.latitude, loc.longitude, d.lat, d.lng)

        // speed: device ka value, warna pichhle fix se calculate
        var sp: Double? = if (loc.hasSpeed()) loc.speed.toDouble() else null
        val p = prevLoc
        if (sp == null && p != null) {
            val dt = (loc.time - p.time) / 1000.0
            if (dt > 2) sp = p.distanceTo(loc) / dt
        }
        if (sp != null && sp < 120) {
            TripState.speed = if (TripState.speed.isNaN()) sp else TripState.speed * 0.6 + sp * 0.4
        }
        prevLoc = loc

        TripState.lat = loc.latitude
        TripState.lng = loc.longitude
        TripState.acc = loc.accuracy
        TripState.dist = dist
        if (TripState.startDist.isNaN()) TripState.startDist = dist

        evaluate(dist, loc.accuracy, radius, d.name)
        if (alarmOn) { TripState.changed(); return }

        // adaptive tracking
        val buffer = max(radius * 3.0, radius + 1500.0)
        val speed = TripState.speed
        val eta = if (!speed.isNaN() && speed > 1) (dist - radius) / speed else Double.MAX_VALUE
        val precise = !prefs.eco || dist <= buffer || eta < 240
        if (precise) {
            request(true, PRECISE_MS)
        } else {
            val cap = if (isLowBattery()) 150.0 else 90.0
            val ivSec = ((dist - buffer) / MAX_SPEED / 2).coerceIn(10.0, cap)
            request(false, (ivSec * 1000).toLong())
            if (loc.accuracy > 1500f) oneShotPrecise()
        }
        updateTrackNotif(dist)
        TripState.changed()
    }

    private fun evaluate(dist: Double, acc: Float, radius: Int, name: String) {
        minDist = min(minDist, dist)

        // geofence ke andar (kharab accuracy ho to 2 fix se confirm)
        if (dist <= radius) {
            insideCount++
            if (acc <= max(radius, 150) || insideCount >= 2) {
                fireAlarm("Your stop is here!", "$name is only ${Geo.fmtDist(dist)} away. Get ready to get off.")
                return
            }
        } else {
            insideCount = 0
        }

        // stop ke paas aakar ab door ja rahe hain = stop nikal gaya
        if (minDist < radius * 2.5 && dist > minDist + max(radius, 500)) {
            fireAlarm("You may have passed your stop!", "You are moving away from $name (${Geo.fmtDist(dist)}).")
            return
        }

        // raste ki updates
        for (km in intArrayOf(10, 5, 2)) {
            val m = km * 1000.0
            if (dist <= m && m > radius * 1.2 && km !in notified && TripState.startDist > m) {
                notified.add(km)
                val sp = TripState.speed
                val eta = if (!sp.isNaN() && sp > 1) " · ~${Geo.fmtTime((dist - radius) / sp)}" else ""
                postUpdate("$km km left", "$name is ${Geo.fmtDist(dist)} away$eta")
            }
        }
    }

    /* ---------- alarm ---------- */

    private fun fireAlarm(title: String, msg: String) {
        alarmOn = true
        TripState.alarmOn = true
        TripState.alarmTitle = title
        TripState.alarmMsg = msg
        fused.removeLocationUpdates(callback)
        currentPrecise = null
        TripState.mode = "—"

        val full = Intent(this, AlarmActivity::class.java)
            .putExtra("title", title).putExtra("msg", msg)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val fullPi = PendingIntent.getActivity(this, 10, full, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, App.CH_ALARM)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(msg)
            .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setFullScreenIntent(fullPi, true)
            .setContentIntent(fullPi)
            .setOngoing(true)
            .addAction(0, "Stop alarm", servicePi(ACTION_STOP_ALARM, 11))
            .build()
        notifySafe(NOTIF_ALARM, n)

        if (prefs.sound) playSound()
        if (prefs.vibrate) startVibration()
        try { startActivity(full) } catch (e: Exception) { } // app khula ho to seedha screen
    }

    private fun playSound() {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: return
        ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
            audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            if (Build.VERSION.SDK_INT >= 28) isLooping = true
            play()
        }
    }

    @Suppress("DEPRECATION")
    private fun getVibrator(): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator
        else getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    private fun startVibration() {
        vibrator = getVibrator()
        vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 300, 800, 300, 800, 1000), 0))
    }

    private fun silenceAlarm() {
        ringtone?.stop(); ringtone = null
        vibrator?.cancel(); vibrator = null
        alarmOn = false
    }

    /* ---------- notifications ---------- */

    private fun servicePi(action: String, code: Int): PendingIntent =
        PendingIntent.getService(
            this, code, Intent(this, TrackingService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun openAppPi(): PendingIntent =
        PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun buildTrackNotif(text: String): Notification =
        NotificationCompat.Builder(this, App.CH_TRACK)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("→ ${dest?.name ?: "Destination"}")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPi())
            .addAction(0, "Stop tracking", servicePi(ACTION_STOP, 2))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    private fun updateTrackNotif(dist: Double) {
        val sp = TripState.speed
        val eta = if (!sp.isNaN() && sp > 1) " · ~${Geo.fmtTime((dist - prefs.radius) / sp)}" else ""
        val text = "${Geo.fmtDist(dist)} left$eta · ${TripState.mode}"
        if (text == lastNotifText) return
        lastNotifText = text
        notifySafe(NOTIF_TRACK, buildTrackNotif(text))
    }

    private fun postUpdate(title: String, body: String, force: Boolean = false) {
        if (!prefs.notif && !force) return
        val n = NotificationCompat.Builder(this, App.CH_UPDATE)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(openAppPi())
            .build()
        notifySafe(NOTIF_UPDATE, n)
    }

    @SuppressLint("MissingPermission")
    private fun notifySafe(id: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        NotificationManagerCompat.from(this).notify(id, n)
    }
}
