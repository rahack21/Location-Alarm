package com.jaagostop

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.config.Configuration
import java.io.File
import java.util.Locale
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/* ---------------- Application ---------------- */
class App : Application() {
    companion object {
        const val CH_TRACK = "tracking"
        const val CH_UPDATE = "updates"
        const val CH_ALARM = "alarm"
    }

    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setDefaultNightMode(Prefs(this).themeMode)

        // OpenStreetMap (osmdroid): no API key. Every tile you view is saved on the phone for offline use.
        val cfg = Configuration.getInstance()
        cfg.load(this, getSharedPreferences("osmdroid", MODE_PRIVATE))
        cfg.userAgentValue = packageName
        val base = File(filesDir, "osmdroid")
        cfg.osmdroidBasePath = base
        cfg.osmdroidTileCache = File(base, "tiles")
        cfg.tileFileSystemCacheMaxBytes = 600L * 1024 * 1024
        cfg.tileFileSystemCacheTrimBytes = 500L * 1024 * 1024
        cfg.expirationOverrideDuration = 30L * 24 * 60 * 60 * 1000 // cached tiles stay valid for 30 days

        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_TRACK, "Live tracking", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Ongoing notification while a trip is tracked"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_UPDATE, "Journey updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Updates when 10 / 5 / 2 km are left"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM, "Destination alarm", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Alarm when you reach your stop"
                setSound(null, null) // sound service khud alarm volume par bajata hai
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
        )
    }
}

/* ---------------- Data ---------------- */
data class Stop(val name: String, val lat: Double, val lng: Double, val radius: Int) {
    fun toJson(): JSONObject = JSONObject()
        .put("name", name).put("lat", lat).put("lng", lng).put("radius", radius)

    companion object {
        fun fromJson(o: JSONObject) = Stop(
            o.optString("name", "Stop"), o.getDouble("lat"), o.getDouble("lng"), o.optInt("radius", 1000)
        )
    }
}

class Prefs(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("jaago", Context.MODE_PRIVATE)

    var dest: Stop?
        get() = p.getString("dest", null)?.let { runCatching { Stop.fromJson(JSONObject(it)) }.getOrNull() }
        set(v) { p.edit().putString("dest", v?.toJson()?.toString()).apply() }

    var radius: Int
        get() = p.getInt("radius", 1000)
        set(v) { p.edit().putInt("radius", v).apply() }

    var saved: List<Stop>
        get() = runCatching {
            val a = JSONArray(p.getString("saved", "[]"))
            (0 until a.length()).map { Stop.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        set(v) {
            val a = JSONArray()
            v.forEach { a.put(it.toJson()) }
            p.edit().putString("saved", a.toString()).apply()
        }

    var sound: Boolean
        get() = p.getBoolean("sound", true)
        set(v) { p.edit().putBoolean("sound", v).apply() }
    var vibrate: Boolean
        get() = p.getBoolean("vibrate", true)
        set(v) { p.edit().putBoolean("vibrate", v).apply() }
    var notif: Boolean
        get() = p.getBoolean("notif", true)
        set(v) { p.edit().putBoolean("notif", v).apply() }
    var eco: Boolean
        get() = p.getBoolean("eco", true)
        set(v) { p.edit().putBoolean("eco", v).apply() }
    var tracking: Boolean
        get() = p.getBoolean("tracking", false)
        set(v) { p.edit().putBoolean("tracking", v).apply() }
    var askedLocation: Boolean
        get() = p.getBoolean("askedLoc", false)
        set(v) { p.edit().putBoolean("askedLoc", v).apply() }
    var themeMode: Int
        get() = p.getInt("theme", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        set(v) { p.edit().putInt("theme", v).apply() }
}

/* ---------------- Live trip state (service -> UI) ---------------- */
object TripState {
    @Volatile var active = false
    @Volatile var alarmOn = false
    var alarmTitle = ""
    var alarmMsg = ""
    var lat = Double.NaN
    var lng = Double.NaN
    var acc = 0f
    var speed = Double.NaN      // m/s
    var dist = Double.NaN       // m
    var startDist = Double.NaN
    var mode = "—"
    var intervalSec = 0L

    private val listeners = mutableSetOf<() -> Unit>()
    fun addListener(l: () -> Unit) { synchronized(listeners) { listeners.add(l) } }
    fun removeListener(l: () -> Unit) { synchronized(listeners) { listeners.remove(l) } }
    fun changed() {
        val copy = synchronized(listeners) { listeners.toList() }
        copy.forEach { it() }
    }

    fun reset() {
        lat = Double.NaN; lng = Double.NaN; acc = 0f; speed = Double.NaN
        dist = Double.NaN; startDist = Double.NaN; mode = "—"; intervalSec = 0
        alarmOn = false
    }
}

/* ---------------- Geo helpers ---------------- */
object Geo {
    private const val R = 6371000.0
    private fun rad(d: Double) = Math.toRadians(d)

    fun distance(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = rad(lat2 - lat1)
        val dLng = rad(lng2 - lng1)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(rad(lat1)) * cos(rad(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * R * asin(sqrt(h))
    }

    fun bearing(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val y = sin(rad(lng2 - lng1)) * cos(rad(lat2))
        val x = cos(rad(lat1)) * sin(rad(lat2)) - sin(rad(lat1)) * cos(rad(lat2)) * cos(rad(lng2 - lng1))
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    private val DIRS = arrayOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
    fun dirName(b: Double): String = DIRS[(b / 45).roundToInt() % 8]

    /** value aur unit alag-alag */
    fun distParts(m: Double): Pair<String, String> = when {
        m >= 10000 -> Pair(String.format(Locale.US, "%.0f", m / 1000), "km")
        m >= 1000 -> Pair(String.format(Locale.US, "%.1f", m / 1000), "km")
        else -> Pair(m.roundToInt().toString(), "m")
    }

    fun fmtDist(m: Double): String = distParts(m).let { "${it.first} ${it.second}" }

    fun fmtTime(sec: Double): String {
        if (sec.isNaN() || sec.isInfinite()) return "—"
        if (sec < 60) return "<1 min"
        val m = (sec / 60).roundToInt()
        return if (m < 60) "$m min" else "${m / 60}h ${m % 60}m"
    }
}
