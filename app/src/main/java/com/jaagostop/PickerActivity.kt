package com.jaagostop

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.FloatingActionButton
import org.json.JSONObject
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.TilesOverlay
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.max

/**
 * Full-screen OpenStreetMap for choosing the destination without typing.
 * The pin stays fixed in the centre; the user moves the map, or taps a nearby
 * railway station / bus stop icon (loaded from OpenStreetMap via the free Overpass API).
 */
class PickerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_LAT = "lat"
        const val EXTRA_LNG = "lng"
        const val EXTRA_NAME = "name"
        const val EXTRA_RADIUS = "radius"
        private const val OVERPASS = "https://overpass-api.de/api/interpreter"
    }

    private data class TransitStop(val name: String, val lat: Double, val lng: Double, val train: Boolean)

    private lateinit var map: MapView
    private lateinit var tvTitle: TextView
    private lateinit var tvSub: TextView
    private lateinit var tvTip: TextView
    private lateinit var setBtn: MaterialButton

    private val ui = Handler(Looper.getMainLooper())
    private var circle: Polygon? = null
    private val stopMarkers = mutableListOf<Marker>()
    private var poiName: String? = null
    private var poiPoint: GeoPoint? = null
    private var chosenName: String? = null
    private var geoSeq = 0
    private var radius = 1000
    private var gestureSinceLocate = false

    private var stopsLoading = false
    private var lastStopsCenter: GeoPoint? = null
    private var lastStopsTime = 0L

    private val idleRunnable = Runnable { onIdle() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_picker)
        radius = intent.getIntExtra(EXTRA_RADIUS, 1000)
        map = findViewById(R.id.pickMap)
        tvTitle = findViewById(R.id.pickTitle)
        tvSub = findViewById(R.id.pickSub)
        tvTip = findViewById(R.id.pickTip)
        setBtn = findViewById(R.id.setBtn)

        findViewById<MaterialButton>(R.id.backBtn).setOnClickListener { finish() }
        findViewById<FloatingActionButton>(R.id.myLocBtn).setOnClickListener { goToMyLocation(animate = true) }
        findViewById<MaterialButton>(R.id.stopsBtn).setOnClickListener { showStopsHere() }
        setBtn.setOnClickListener { confirm() }

        setupMap()
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
    }

    override fun onPause() {
        map.onPause()
        super.onPause()
    }

    private fun hasLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun center(): GeoPoint = GeoPoint(map.mapCenter.latitude, map.mapCenter.longitude)

    @SuppressLint("ClickableViewAccessibility")
    private fun setupMap() {
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.isTilesScaledToDpi = true
        map.minZoomLevel = 3.0
        if (isNight()) map.overlayManager.tilesOverlay.setColorFilter(TilesOverlay.INVERT_COLORS)

        val lat = intent.getDoubleExtra(EXTRA_LAT, Double.NaN)
        val lng = intent.getDoubleExtra(EXTRA_LNG, Double.NaN)
        if (!lat.isNaN() && !lng.isNaN()) {
            map.controller.setZoom(16.0)
            map.controller.setCenter(GeoPoint(lat, lng))
        } else {
            map.controller.setZoom(5.0)
            map.controller.setCenter(GeoPoint(20.59, 78.96))
            goToMyLocation(animate = false)
        }

        // tap anywhere = move the pin there
        map.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                if (p == null) return false
                poiName = null
                map.controller.animateTo(p)
                return true
            }

            override fun longPressHelper(p: GeoPoint?): Boolean = false
        }))

        // a finger on the map means the user is choosing by hand
        map.setOnTouchListener { _, _ ->
            gestureSinceLocate = true
            false
        }

        map.addMapListener(object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean { onMoved(); return false }
            override fun onZoom(event: ZoomEvent?): Boolean { onMoved(); return false }
        })

        map.post { onIdle() }
    }

    private fun drawCircle(c: GeoPoint) {
        val green = ContextCompat.getColor(this, R.color.go)
        val pg = circle ?: Polygon(map).also {
            it.fillPaint.color = (green and 0x00FFFFFF) or 0x22000000
            it.outlinePaint.color = green
            it.outlinePaint.strokeWidth = 3f
            it.infoWindow = null
            it.setOnClickListener { _, _, _ -> false }
            map.overlays.add(1, it)
            circle = it
        }
        pg.points = Polygon.pointsAsCircle(c, radius.toDouble())
        map.invalidate()
    }

    private fun onMoved() {
        drawCircle(center())
        chosenName = null
        setBtn.isEnabled = false
        tvTitle.text = "Locating…"
        ui.removeCallbacks(idleRunnable)
        ui.postDelayed(idleRunnable, 600)
    }

    private fun onIdle() {
        val c = center()
        drawCircle(c)
        val coords = String.format(Locale.US, "%.5f, %.5f", c.latitude, c.longitude)

        // forget the selected station once the pin has been moved away from it
        val pp = poiPoint
        if (pp != null && Geo.distance(pp.latitude, pp.longitude, c.latitude, c.longitude) > 20) {
            poiName = null; poiPoint = null
        }

        if (map.zoomLevelDouble < 11.0) {
            tvTitle.text = "Zoom in to place the pin exactly"
            tvSub.text = coords
            setBtn.isEnabled = false
            return
        }
        setBtn.isEnabled = true
        val poi = poiName
        chosenName = poi ?: "Pinned location"
        tvTitle.text = poi ?: "Finding address…"
        tvSub.text = coords

        val seq = ++geoSeq
        Thread {
            val a = address(c.latitude, c.longitude)
            runOnUiThread {
                if (seq != geoSeq) return@runOnUiThread
                if (a != null) {
                    val name = poi ?: bestName(a)
                    chosenName = name
                    tvTitle.text = name
                    val line = a.getAddressLine(0)
                    tvSub.text = if (line.isNullOrBlank()) coords else "$line\n$coords"
                } else {
                    tvTitle.text = poi ?: "Pinned location"
                    tvSub.text = "$coords\n(Address not available offline — the pin position is still exact.)"
                }
            }
        }.start()

        maybeLoadStops(c)
    }

    private fun bestName(a: Address): String {
        val f = a.featureName
        val bad = f == null || f.contains('+') || f.all { it.isDigit() || it == '-' || it == '/' || it == ' ' }
        return if (!bad && f != null) f else (a.subLocality ?: a.thoroughfare ?: a.locality ?: "Pinned location")
    }

    @Suppress("DEPRECATION")
    private fun address(lat: Double, lng: Double): Address? {
        if (!Geocoder.isPresent()) return null
        return try {
            Geocoder(this, Locale.getDefault()).getFromLocation(lat, lng, 1)?.firstOrNull()
        } catch (e: Exception) {
            null
        }
    }

    /* ---------------- nearby stations & bus stops ---------------- */

    private fun showStopsHere() {
        if (map.zoomLevelDouble < 14.0) map.controller.setZoom(15.0)
        lastStopsCenter = null
        lastStopsTime = 0
        maybeLoadStops(center(), force = true)
    }

    private fun maybeLoadStops(c: GeoPoint, force: Boolean = false) {
        if (stopsLoading) return
        if (!force && map.zoomLevelDouble < 14.0) return
        val last = lastStopsCenter
        if (!force && last != null && Geo.distance(last.latitude, last.longitude, c.latitude, c.longitude) < 800) return
        if (!force && System.currentTimeMillis() - lastStopsTime < 4000) return
        stopsLoading = true
        lastStopsTime = System.currentTimeMillis()
        tvTip.text = "Loading nearby stations and bus stops…"
        Thread {
            val stops = fetchStops(c.latitude, c.longitude)
            runOnUiThread {
                stopsLoading = false
                if (stops == null) {
                    tvTip.text = "Could not load nearby stops (offline?). Move the map under the pin instead."
                    return@runOnUiThread
                }
                lastStopsCenter = c
                showStopMarkers(stops)
                val trains = stops.count { it.train }
                val buses = stops.size - trains
                tvTip.text = if (stops.isEmpty())
                    "No stations or bus stops found nearby. Move the map under the pin."
                else "$trains station(s) and $buses bus stop(s) nearby — tap an icon to select it exactly."
            }
        }.start()
    }

    private fun fetchStops(lat: Double, lng: Double): List<TransitStop>? {
        val a = String.format(Locale.US, "around:1500,%.6f,%.6f", lat, lng)
        val q = """
            [out:json][timeout:15];
            (
              node($a)["railway"~"^(station|halt)$"];
              node($a)["public_transport"="station"];
              node($a)["amenity"="bus_station"];
              node($a)["highway"="bus_stop"];
              way($a)["railway"="station"];
              way($a)["amenity"="bus_station"];
            );
            out center 120;
        """.trimIndent()
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(OVERPASS).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 20000
                doOutput = true
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                setRequestProperty("User-Agent", "$packageName (Location Alarm app)")
            }
            conn.outputStream.use { it.write(("data=" + URLEncoder.encode(q, "UTF-8")).toByteArray()) }
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val els = JSONObject(body).optJSONArray("elements") ?: return emptyList()
            val out = mutableListOf<TransitStop>()
            val seen = mutableSetOf<String>()
            for (i in 0 until els.length()) {
                val e = els.getJSONObject(i)
                val tags = e.optJSONObject("tags") ?: JSONObject()
                val ctr = e.optJSONObject("center")
                val la = if (e.has("lat")) e.getDouble("lat") else ctr?.optDouble("lat", Double.NaN) ?: Double.NaN
                val lo = if (e.has("lon")) e.getDouble("lon") else ctr?.optDouble("lon", Double.NaN) ?: Double.NaN
                if (la.isNaN() || lo.isNaN()) continue
                val railway = tags.optString("railway")
                val train = railway == "station" || railway == "halt" || tags.optString("train") == "yes"
                val nm = tags.optString("name:en").ifBlank { tags.optString("name") }
                    .ifBlank { if (train) "Railway station" else "Bus stop" }
                val key = nm + String.format(Locale.US, "%.3f%.3f", la, lo)
                if (!seen.add(key)) continue
                out += TransitStop(nm, la, lo, train)
            }
            out
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun showStopMarkers(stops: List<TransitStop>) {
        stopMarkers.forEach { map.overlays.remove(it) }
        stopMarkers.clear()
        val trainIcon = ContextCompat.getDrawable(this, R.drawable.ic_train)
        val busIcon = ContextCompat.getDrawable(this, R.drawable.ic_bus)
        // bus stops first so stations are drawn on top
        for (s in stops.sortedBy { it.train }) {
            val m = Marker(map)
            m.position = GeoPoint(s.lat, s.lng)
            m.icon = if (s.train) trainIcon else busIcon
            m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            m.title = s.name
            m.infoWindow = null
            m.setOnMarkerClickListener { mk, _ ->
                poiName = s.name
                poiPoint = mk.position
                gestureSinceLocate = true
                map.controller.animateTo(mk.position, max(map.zoomLevelDouble, 17.0), 500L)
                Toast.makeText(this, s.name, Toast.LENGTH_SHORT).show()
                true
            }
            map.overlays.add(m)
            stopMarkers += m
        }
        map.invalidate()
    }

    /* ---------------- my location / confirm ---------------- */

    @SuppressLint("MissingPermission")
    private fun goToMyLocation(animate: Boolean) {
        if (!hasLocation()) {
            Toast.makeText(this, "Allow location permission on the main screen first", Toast.LENGTH_LONG).show()
            return
        }
        gestureSinceLocate = false
        val fused = LocationServices.getFusedLocationProviderClient(this)
        val move = move@{ l: Location ->
            if (gestureSinceLocate) return@move
            val p = GeoPoint(l.latitude, l.longitude)
            if (animate) map.controller.animateTo(p, 16.0, 700L)
            else { map.controller.setZoom(16.0); map.controller.setCenter(p) }
        }
        fused.lastLocation.addOnSuccessListener { l: Location? -> if (l != null) move(l) }
        fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
            .addOnSuccessListener { l: Location? -> if (l != null) move(l) }
    }

    private fun confirm() {
        val c = center()
        setResult(
            RESULT_OK,
            Intent()
                .putExtra(EXTRA_LAT, c.latitude)
                .putExtra(EXTRA_LNG, c.longitude)
                .putExtra(EXTRA_NAME, chosenName ?: "Pinned location")
        )
        finish()
    }
}
