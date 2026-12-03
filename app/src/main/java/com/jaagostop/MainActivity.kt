package com.jaagostop

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.location.Address
import android.location.Geocoder
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import android.location.Location
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.textfield.TextInputEditText
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var map: MapView
    private var destMarker: Marker? = null
    private var circle: Polygon? = null
    private var meMarker: Marker? = null
    private var line: Polyline? = null
    private var offlineRunning = false
    private lateinit var offlineInfo: TextView
    private lateinit var offlineBtn: MaterialButton
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var fused: FusedLocationProviderClient
    private lateinit var fromLabel: TextView

    // user's own current location (auto-detected, used before tracking starts)
    private var myLat = Double.NaN
    private var myLng = Double.NaN
    private var myAcc = 0f
    private var myTime = 0L
    private var myPlace: String? = null
    private var flyAfterFix = false

    private lateinit var tvDist: TextView
    private lateinit var pill: TextView
    private lateinit var tvDest: TextView
    private lateinit var prog: LinearProgressIndicator
    private lateinit var sEta: TextView
    private lateinit var sSpeed: TextView
    private lateinit var sAcc: TextView
    private lateinit var sMode: TextView
    private lateinit var dirHint: TextView
    private lateinit var startBtn: MaterialButton
    private lateinit var stopBtn: MaterialButton
    private lateinit var etQ: TextInputEditText
    private lateinit var etLat: TextInputEditText
    private lateinit var etLng: TextInputEditText
    private lateinit var etName: TextInputEditText
    private lateinit var results: LinearLayout
    private lateinit var slider: Slider
    private lateinit var rLabel: TextView
    private lateinit var chips: ChipGroup
    private lateinit var savedList: LinearLayout
    private lateinit var savedEmpty: TextView
    private lateinit var batInfo: TextView
    private lateinit var batteryBtn: MaterialButton
    private lateinit var fullScreenBtn: MaterialButton

    private val presets = intArrayOf(300, 500, 1000, 2000, 5000)

    private val listener: () -> Unit = {
        ui.post {
            render()
            drawMe()
        }
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val ok = res[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            res[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            hasLocation()
        if (ok) beginTracking()
        else toast("The alarm needs location permission. Please allow it in Settings.")
    }

    private val locPermLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasLocation()) locateMe(fly = flyAfterFix)
        else fromLabel.text = "From: location permission denied. Tap \"Locate me\" to allow."
    }

    private val pickLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == RESULT_OK && data != null) {
            val lat = data.getDoubleExtra(PickerActivity.EXTRA_LAT, Double.NaN)
            val lng = data.getDoubleExtra(PickerActivity.EXTRA_LNG, Double.NaN)
            val name = data.getStringExtra(PickerActivity.EXTRA_NAME) ?: "Pinned location"
            if (!lat.isNaN() && !lng.isNaN()) {
                etName.setText(name)
                setDest(Stop(name, lat, lng, prefs.radius), fly = true)
                toast("Destination set: $name")
            }
        }
    }

    private val gpsOnLauncher = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == RESULT_OK) fetchMyLocation(flyAfterFix)
        else fromLabel.text = "From: GPS is off. Turn on Location and tap \"Locate me\"."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        fused = LocationServices.getFusedLocationProviderClient(this)
        setContentView(R.layout.activity_main)
        bindViews()
        setupMap()
        setupRadius()
        setupSearch()
        setupSettings()

        startBtn.setOnClickListener { onStartClick() }
        stopBtn.setOnClickListener {
            TrackingService.send(this, TrackingService.ACTION_STOP)
            toast("Tracking stopped")
        }
        findViewById<MaterialButton>(R.id.saveBtn).setOnClickListener { saveStop() }
        findViewById<MaterialButton>(R.id.pickBtn).setOnClickListener { openPicker() }
        findViewById<MaterialButton>(R.id.mapPickBtn).setOnClickListener { openPicker() }
        offlineBtn.setOnClickListener { prepareOffline() }
        findViewById<MaterialButton>(R.id.coordBtn).setOnClickListener { setFromCoords() }

        prefs.dest?.let { d ->
            etName.setText(d.name)
            setDest(d, fly = true)
        }
        renderSaved()
        render()

        // Automatic current location: detect on launch, ask permission once
        findViewById<MaterialButton>(R.id.locateBtn).setOnClickListener {
            flyAfterFix = true
            if (hasLocation()) locateMe(fly = true)
            else locPermLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
        flyAfterFix = true
        if (hasLocation()) {
            locateMe(fly = true)
        } else if (!prefs.askedLocation) {
            prefs.askedLocation = true
            locPermLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        } else {
            fromLabel.text = "From: location not set. Tap \"Locate me\"."
        }
    }

    private fun bindViews() {
        fromLabel = findViewById(R.id.fromLabel)
        map = findViewById(R.id.map)
        offlineInfo = findViewById(R.id.offlineInfo)
        offlineBtn = findViewById(R.id.offlineBtn)
        tvDist = findViewById(R.id.distBig)
        pill = findViewById(R.id.pill)
        tvDest = findViewById(R.id.destLabel)
        prog = findViewById(R.id.prog)
        sEta = findViewById(R.id.sEta)
        sSpeed = findViewById(R.id.sSpeed)
        sAcc = findViewById(R.id.sAcc)
        sMode = findViewById(R.id.sMode)
        dirHint = findViewById(R.id.dirHint)
        startBtn = findViewById(R.id.startBtn)
        stopBtn = findViewById(R.id.stopBtn)
        etQ = findViewById(R.id.q)
        etLat = findViewById(R.id.lat)
        etLng = findViewById(R.id.lng)
        etName = findViewById(R.id.dname)
        results = findViewById(R.id.results)
        slider = findViewById(R.id.radius)
        rLabel = findViewById(R.id.rLabel)
        chips = findViewById(R.id.chips)
        savedList = findViewById(R.id.savedList)
        savedEmpty = findViewById(R.id.savedEmpty)
        batInfo = findViewById(R.id.batInfo)
        batteryBtn = findViewById(R.id.batteryBtn)
        fullScreenBtn = findViewById(R.id.fullScreenBtn)
    }

    /* ---------------- lifecycle ---------------- */

    override fun onResume() {
        super.onResume()
        map.onResume()
        TripState.addListener(listener)
        render()
        drawMe()
        updateSystemInfo()
        // refresh current location if it is older than 1 minute (only when not tracking)
        if (!TripState.active && myTime > 0 && hasLocation() && System.currentTimeMillis() - myTime > 60_000) {
            fetchMyLocation(fly = false)
        }
    }

    /* ---------------- automatic current location ---------------- */

    /** Makes sure device Location (GPS) is on, then gets the current position. */
    private fun locateMe(fly: Boolean) {
        flyAfterFix = fly
        fromLabel.text = "From: detecting your location…"
        val req = LocationSettingsRequest.Builder()
            .addLocationRequest(LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5000).build())
            .build()
        LocationServices.getSettingsClient(this).checkLocationSettings(req)
            .addOnSuccessListener { fetchMyLocation(fly) }
            .addOnFailureListener { e ->
                if (e is ResolvableApiException) {
                    try {
                        gpsOnLauncher.launch(IntentSenderRequest.Builder(e.resolution).build())
                    } catch (ex: Exception) {
                        fetchMyLocation(fly)
                    }
                } else {
                    fetchMyLocation(fly)
                }
            }
    }

    @SuppressLint("MissingPermission")
    private fun fetchMyLocation(fly: Boolean) {
        if (!hasLocation()) return
        // quick: last known position first, then a fresh GPS fix
        fused.lastLocation.addOnSuccessListener { l: Location? ->
            if (l != null && myTime == 0L) applyMyLocation(l, fly)
        }
        fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
            .addOnSuccessListener { l: Location? ->
                if (l != null) applyMyLocation(l, fly)
                else if (myLat.isNaN()) fromLabel.text = "From: no GPS fix yet. Go near a window and tap \"Locate me\"."
            }
            .addOnFailureListener {
                if (myLat.isNaN()) fromLabel.text = "From: could not get your location. Tap \"Locate me\"."
            }
    }

    private fun applyMyLocation(l: Location, fly: Boolean) {
        val moved = myLat.isNaN() || Geo.distance(myLat, myLng, l.latitude, l.longitude) > 200
        myLat = l.latitude
        myLng = l.longitude
        myAcc = l.accuracy
        myTime = System.currentTimeMillis()
        if (moved) myPlace = null
        updateFromLabel()
        drawMe()
        if (fly) zoomToFit()
        render()
        if (moved || myPlace == null) reverseGeocode(l.latitude, l.longitude)
    }

    @Suppress("DEPRECATION")
    private fun placeName(lat: Double, lng: Double): String? = try {
        val a = Geocoder(this, Locale.getDefault()).getFromLocation(lat, lng, 1)?.firstOrNull()
        a?.subLocality ?: a?.locality ?: a?.featureName
    } catch (e: Exception) {
        null
    }

    private fun reverseGeocode(lat: Double, lng: Double) {
        if (!isOnline() || !Geocoder.isPresent()) return
        Thread {
            val name = placeName(lat, lng)
            runOnUiThread {
                if (name != null && lat == myLat && lng == myLng) {
                    myPlace = name
                    updateFromLabel()
                }
            }
        }.start()
    }

    private fun updateFromLabel() {
        if (myLat.isNaN()) return
        val where = myPlace ?: String.format(Locale.US, "%.5f, %.5f", myLat, myLng)
        val d = prefs.dest
        val toDest = if (d != null) " · ${Geo.fmtDist(Geo.distance(myLat, myLng, d.lat, d.lng))} to destination" else ""
        fromLabel.text = "From: $where (±${myAcc.roundToInt()} m)$toDest"
    }

    /** Shows both your location and the destination on the map. */
    private fun zoomToFit() {
        val d = prefs.dest
        val me = mePoint()
        map.post {
            when {
                me != null && d != null && Geo.distance(me.latitude, me.longitude, d.lat, d.lng) >= 300 -> {
                    val bb = BoundingBox.fromGeoPointsSafe(listOf(me, GeoPoint(d.lat, d.lng)))
                    map.zoomToBoundingBox(bb, false, dp(56))
                }
                me != null -> { map.controller.setZoom(15.0); map.controller.setCenter(me) }
                d != null -> { map.controller.setZoom(14.0); map.controller.setCenter(GeoPoint(d.lat, d.lng)) }
            }
        }
    }

    override fun onPause() {
        TripState.removeListener(listener)
        map.onPause()
        super.onPause()
    }

    /* ---------------- map (OpenStreetMap) ---------------- */

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun setupMap() {
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT)
        map.isTilesScaledToDpi = true
        map.minZoomLevel = 3.0
        map.controller.setZoom(5.0)
        map.controller.setCenter(GeoPoint(20.59, 78.96))
        if (isNight()) map.overlayManager.tilesOverlay.setColorFilter(TilesOverlay.INVERT_COLORS)

        // tap the small map = open the full-screen picker; long-press = set destination right here
        map.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                openPicker()
                return true
            }

            override fun longPressHelper(p: GeoPoint?): Boolean {
                if (p == null) return false
                val name = etName.text?.toString()?.trim().orEmpty().ifEmpty { "Stop from map" }
                setDest(Stop(name, p.latitude, p.longitude, prefs.radius), fly = false)
                toast("Destination set: $name")
                return true
            }
        }))
    }

    private fun openPicker() {
        val i = Intent(this, PickerActivity::class.java).putExtra(PickerActivity.EXTRA_RADIUS, prefs.radius)
        val d = prefs.dest
        when {
            d != null -> i.putExtra(PickerActivity.EXTRA_LAT, d.lat).putExtra(PickerActivity.EXTRA_LNG, d.lng)
            !myLat.isNaN() -> i.putExtra(PickerActivity.EXTRA_LAT, myLat).putExtra(PickerActivity.EXTRA_LNG, myLng)
        }
        pickLauncher.launch(i)
    }

    private fun drawDest() {
        val d = prefs.dest ?: return
        val gp = GeoPoint(d.lat, d.lng)
        val m = destMarker ?: Marker(map).also {
            it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            it.icon = ContextCompat.getDrawable(this, R.drawable.ic_pin)
            map.overlays.add(it)
            destMarker = it
        }
        m.position = gp
        m.title = d.name

        circle?.let { map.overlays.remove(it) }
        val green = ContextCompat.getColor(this, R.color.go)
        val c = Polygon(map).apply {
            points = Polygon.pointsAsCircle(gp, prefs.radius.toDouble())
            fillPaint.color = (green and 0x00FFFFFF) or 0x26000000
            outlinePaint.color = green
            outlinePaint.strokeWidth = 4f
            infoWindow = null
            setOnClickListener { _, _, _ -> false }
        }
        circle = c
        map.overlays.add(1, c) // above the tap overlay, below markers
        drawLine()
        map.invalidate()
    }

    /** Live tracking position if tracking, otherwise the auto-detected current location. */
    private fun mePoint(): GeoPoint? {
        val tracking = (TripState.active || TripState.alarmOn) && !TripState.lat.isNaN()
        return when {
            tracking -> GeoPoint(TripState.lat, TripState.lng)
            !myLat.isNaN() -> GeoPoint(myLat, myLng)
            else -> null
        }
    }

    private fun drawMe() {
        val p = mePoint()
        if (p == null) {
            meMarker?.let { map.overlays.remove(it) }; meMarker = null
            line?.let { map.overlays.remove(it) }; line = null
            map.invalidate()
            return
        }
        val m = meMarker ?: Marker(map).also {
            it.icon = ContextCompat.getDrawable(this, R.drawable.dot_me)
            it.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            it.title = "You are here"
            map.overlays.add(it)
            meMarker = it
        }
        m.position = p
        drawLine()
        map.invalidate()
    }

    private fun drawLine() {
        val d = prefs.dest ?: return
        val me = mePoint() ?: return
        if (meMarker == null) return
        val pts = listOf(me, GeoPoint(d.lat, d.lng))
        val l = line ?: Polyline(map).also {
            it.outlinePaint.color = ContextCompat.getColor(this, R.color.me)
            it.outlinePaint.strokeWidth = 6f
            it.infoWindow = null
            map.overlays.add(1, it)
            line = it
        }
        l.setPoints(pts)
    }

    /* ---------------- destination ---------------- */

    private fun setDest(s: Stop, fly: Boolean) {
        val changed = prefs.dest != s
        prefs.dest = s
        etLat.setText(String.format(Locale.US, "%.6f", s.lat))
        etLng.setText(String.format(Locale.US, "%.6f", s.lng))
        drawDest()
        updateFromLabel()
        if (fly) zoomToFit()
        if (TripState.active && changed) toast("The new destination applies to your next trip — restart tracking")
        render()
    }

    private fun setFromCoords() {
        val lat = etLat.text?.toString()?.toDoubleOrNull()
        val lng = etLng.text?.toString()?.toDoubleOrNull()
        if (lat == null || lng == null || lat !in -90.0..90.0 || lng !in -180.0..180.0) {
            toast("Enter a valid latitude and longitude"); return
        }
        val name = etName.text?.toString()?.trim().orEmpty().ifEmpty { "Custom stop" }
        setDest(Stop(name, lat, lng, prefs.radius), fly = true)
    }

    private fun currentName(): String =
        etName.text?.toString()?.trim().orEmpty().ifEmpty { prefs.dest?.name ?: "Stop" }

    /* ---------------- radius ---------------- */

    private fun setupRadius() {
        presets.forEach { r ->
            val c = Chip(this).apply {
                text = Geo.fmtDist(r.toDouble())
                isCheckable = true
                tag = r
                setOnClickListener { setRadius(r) }
            }
            chips.addView(c)
        }
        slider.addOnChangeListener { _, value, fromUser -> if (fromUser) setRadius(value.roundToInt()) }
        setRadius(prefs.radius)
    }

    private fun setRadius(r0: Int) {
        val r = (((r0.coerceIn(100, 10000) - 100) / 50) * 50) + 100 // snap to slider step
        prefs.radius = r
        if (slider.value.roundToInt() != r) slider.value = r.toFloat()
        rLabel.text = "Alarm radius: ${Geo.fmtDist(r.toDouble())}"
        for (i in 0 until chips.childCount) {
            val c = chips.getChildAt(i) as Chip
            c.isChecked = c.tag == r
        }
        prefs.dest?.let { prefs.dest = it.copy(radius = r) }
        drawDest()
        render()
    }

    /* ---------------- search ---------------- */

    private fun setupSearch() {
        findViewById<MaterialButton>(R.id.searchBtn).setOnClickListener { search() }
        etQ.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) { search(); true } else false
        }
    }

    @Suppress("DEPRECATION")
    private fun geocode(q: String): List<Address>? =
        try { Geocoder(this, Locale.getDefault()).getFromLocationName(q, 6) ?: emptyList() } catch (e: Exception) { null }

    private fun search() {
        val q = etQ.text?.toString()?.trim().orEmpty()
        if (q.isEmpty()) return
        if (!isOnline()) { toast("You are offline — tap the map or enter coordinates"); return }
        if (!Geocoder.isPresent()) { toast("Search is not available on this phone — tap the map instead"); return }
        results.removeAllViews()
        addResultRow("Searching…", null)
        Thread {
            val list = geocode(q)
            runOnUiThread {
                results.removeAllViews()
                when {
                    list == null -> addResultRow("Search failed. Check your internet connection.", null)
                    list.isEmpty() -> addResultRow("No results. Try another name.", null)
                    else -> list.forEach { a ->
                        val full = (0..a.maxAddressLineIndex).mapNotNull { a.getAddressLine(it) }.joinToString(", ")
                        addResultRow(full.ifBlank { a.featureName ?: q }) {
                            etName.setText(q.replaceFirstChar { it.uppercase() })
                            setDest(Stop(currentName(), a.latitude, a.longitude, prefs.radius), fly = true)
                            results.removeAllViews()
                        }
                    }
                }
            }
        }.start()
    }

    private fun addResultRow(text: String, onClick: (() -> Unit)?) {
        val tv = TextView(this).apply {
            this.text = text
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
            textSize = 14f
            setPadding(dp(8), dp(12), dp(8), dp(12))
            minHeight = dp(44)
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                val attrs = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = attrs.getDrawable(0)
                attrs.recycle()
                setOnClickListener { onClick() }
            }
        }
        results.addView(tv)
    }

    /* ---------------- saved stops ---------------- */

    private fun saveStop() {
        val d = prefs.dest ?: run { toast("Choose a destination first"); return }
        val name = currentName()
        val s = Stop(name, d.lat, d.lng, prefs.radius)
        prefs.dest = s
        prefs.saved = (listOf(s) + prefs.saved.filter { it.name != name }).take(30)
        renderSaved()
        render()
        toast("\"$name\" saved")
    }

    private fun renderSaved() {
        savedList.removeAllViews()
        val list = prefs.saved
        savedEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        list.forEachIndexed { i, s ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val tv = TextView(this).apply {
                text = "${s.name}\n${Geo.fmtDist(s.radius.toDouble())} radius"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                textSize = 15f
                maxLines = 2
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val use = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Select"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink))
                setOnClickListener {
                    etName.setText(s.name)
                    prefs.radius = s.radius
                    setDest(s, fly = true)
                    setRadius(s.radius)
                    toast("${s.name} selected")
                }
            }
            val del = MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = "✕"
                contentDescription = "Delete ${s.name}"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.mute))
                setOnClickListener {
                    prefs.saved = prefs.saved.filterIndexed { j, _ -> j != i }
                    renderSaved()
                }
            }
            row.addView(tv); row.addView(use); row.addView(del)
            savedList.addView(row)
        }
    }

    /* ---------------- settings ---------------- */

    private fun setupSettings() {
        fun bind(id: Int, get: () -> Boolean, set: (Boolean) -> Unit) {
            val sw = findViewById<MaterialSwitch>(id)
            sw.isChecked = get()
            sw.setOnCheckedChangeListener { _, v -> set(v) }
        }
        bind(R.id.optSound, { prefs.sound }, { prefs.sound = it })
        bind(R.id.optVib, { prefs.vibrate }, { prefs.vibrate = it })
        bind(R.id.optNotif, { prefs.notif }, { prefs.notif = it })
        bind(R.id.optEco, { prefs.eco }, { prefs.eco = it })

        val themeBtn = findViewById<MaterialButton>(R.id.themeBtn)
        themeBtn.text = when (prefs.themeMode) {
            AppCompatDelegate.MODE_NIGHT_YES -> "Theme: Dark"
            AppCompatDelegate.MODE_NIGHT_NO -> "Theme: Light"
            else -> "Theme: Auto"
        }
        themeBtn.setOnClickListener {
            val next = when (prefs.themeMode) {
                AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM -> AppCompatDelegate.MODE_NIGHT_YES
                AppCompatDelegate.MODE_NIGHT_YES -> AppCompatDelegate.MODE_NIGHT_NO
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            prefs.themeMode = next
            AppCompatDelegate.setDefaultNightMode(next) // activity recreates itself
        }

        batteryBtn.setOnClickListener { requestBatteryExemption() }
        fullScreenBtn.setOnClickListener {
            if (Build.VERSION.SDK_INT >= 34) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    toast("Could not open Settings")
                }
            }
        }
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm != null && pm.isIgnoringBatteryOptimizations(packageName)) {
            toast("Already unrestricted ✓"); return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (e2: Exception) { toast("Could not open Settings") }
        }
    }

    private fun updateSystemInfo() {
        val pm = getSystemService(PowerManager::class.java)
        val unrestricted = pm?.isIgnoringBatteryOptimizations(packageName) == true
        batteryBtn.text = if (unrestricted) "Battery: unrestricted ✓" else "Remove battery restriction (recommended)"

        if (Build.VERSION.SDK_INT >= 34) {
            val nm = getSystemService(NotificationManager::class.java)
            fullScreenBtn.visibility = if (nm?.canUseFullScreenIntent() == false) View.VISIBLE else View.GONE
        }

        val bm = getSystemService(BatteryManager::class.java)
        val level = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
        batInfo.text = if (level > 0) {
            "Battery: $level%" + if (level < 20 && bm?.isCharging == false) " — low battery: extra saver mode on" else ""
        } else ""
    }

    /* ---------------- start tracking ---------------- */

    private fun hasLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun onStartClick() {
        if (prefs.dest == null) { toast("Choose a destination first (search, tap the map or enter coordinates)"); return }
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        permLauncher.launch(perms.toTypedArray())
    }

    private fun beginTracking() {
        prefs.dest = prefs.dest?.copy(name = currentName(), radius = prefs.radius)
        TrackingService.start(this)
        toast("Tracking started! You can lock your phone now.")
        ui.postDelayed({ render() }, 400)
    }

    /* ---------------- render ---------------- */

    private fun d0(): Stop? = prefs.dest

    private fun render() {
        val active = TripState.active
        startBtn.visibility = if (active) View.GONE else View.VISIBLE
        stopBtn.visibility = if (active) View.VISIBLE else View.GONE

        val go = ContextCompat.getColor(this, R.color.go)
        val goSoft = ContextCompat.getColor(this, R.color.go_soft)
        val mute = ContextCompat.getColor(this, R.color.mute)
        val lineC = ContextCompat.getColor(this, R.color.line)
        pill.text = when {
            TripState.alarmOn -> "Alarm!"
            active && TripState.mode == "Eco" -> "● Tracking · Eco"
            active -> "● Tracking live"
            d0() != null && !myLat.isNaN() -> "Ready"
            else -> "Idle"
        }
        pill.setTextColor(if (active) go else mute)
        pill.backgroundTintList = ColorStateList.valueOf(if (active) goSoft else lineC)

        val d = prefs.dest
        tvDest.text = if (d != null) "→ ${currentName()} · alarm ${Geo.fmtDist(prefs.radius.toDouble())} before"
        else "No destination set"
        sMode.text = if (active) TripState.mode else "—"

        if (active && d != null && !TripState.dist.isNaN()) {
            val dist = TripState.dist
            val (v, u) = Geo.distParts(dist)
            tvDist.text = "$v $u"
            val toFence = max(0.0, dist - prefs.radius)
            val sp = TripState.speed
            sEta.text = if (!sp.isNaN() && sp > 1) Geo.fmtTime(toFence / sp) else "—"
            sSpeed.text = if (!sp.isNaN()) "${(sp * 3.6).roundToInt()} km/h" else "—"
            sAcc.text = "±${TripState.acc.roundToInt()} m"
            val sd = TripState.startDist
            val pct = if (!sd.isNaN() && sd > prefs.radius) (1 - toFence / (sd - prefs.radius)) * 100 else 0.0
            prog.setProgressCompat(pct.coerceIn(0.0, 100.0).roundToInt(), true)
            val dir = Geo.dirName(Geo.bearing(TripState.lat, TripState.lng, d.lat, d.lng))
            dirHint.text = "Destination is to the $dir" +
                if (TripState.mode == "Eco") " · GPS every ~${TripState.intervalSec}s (battery saver)" else ""
        } else if (!active && d != null && !myLat.isNaN()) {
            // preview from the auto-detected current location
            val dist = Geo.distance(myLat, myLng, d.lat, d.lng)
            val (v, u) = Geo.distParts(dist)
            tvDist.text = "$v $u"
            sEta.text = "—"; sSpeed.text = "—"
            sAcc.text = "±${myAcc.roundToInt()} m"
            prog.setProgressCompat(0, false)
            val dir = Geo.dirName(Geo.bearing(myLat, myLng, d.lat, d.lng))
            dirHint.text = if (dist <= prefs.radius)
                "You are already inside the alarm radius. Pick a farther stop or a smaller radius."
            else "Destination is to the $dir. Tap Start alarm when you board."
        } else {
            tvDist.text = "—"
            sEta.text = "—"; sSpeed.text = "—"
            sAcc.text = if (!active && !myLat.isNaN()) "±${myAcc.roundToInt()} m" else "—"
            prog.setProgressCompat(0, false)
            dirHint.text = when {
                active -> "Searching for GPS signal…"
                !myLat.isNaN() -> "Your location is set ✓ Now pick your destination on the map."
                else -> "Pick a stop, set the radius and start the alarm. It rings even when your phone is locked."
            }
        }
    }

    /* ---------------- offline map ---------------- */

    /**
     * Loads the map around the destination at zoom 11–16 so it is cached on the phone for offline use.
     * (OSM does not allow bulk downloads, so the map is panned over the area and tiles load normally.)
     */
    private fun prepareOffline() {
        val d = prefs.dest ?: run { toast("Choose a destination first"); return }
        if (!isOnline()) { toast("You need internet to save the map"); return }
        if (offlineRunning) return
        offlineRunning = true
        offlineBtn.isEnabled = false

        val steps = mutableListOf<Pair<GeoPoint, Double>>()
        val w = max(map.width, 300)
        val h = max(map.height, 300)
        val density = resources.displayMetrics.density
        for (z in 11..16) {
            val grid = if (z >= 14) 1 else 0
            // degrees covered by one screen (approx, 256 px tiles scaled to dpi)
            val lngSpan = (w / density) * 360.0 / (256.0 * 2.0.pow(z)) * 0.9
            val latSpan = lngSpan * (h.toDouble() / w) * cos(Math.toRadians(d.lat))
            for (gx in -grid..grid) for (gy in -grid..grid) {
                steps += Pair(GeoPoint(d.lat + gy * latSpan, d.lng + gx * lngSpan), z.toDouble())
            }
        }
        val oldZoom = map.zoomLevelDouble
        val oldCenter = map.mapCenter
        var i = 0
        val runner = object : Runnable {
            override fun run() {
                if (i >= steps.size) {
                    map.controller.setZoom(oldZoom)
                    map.controller.setCenter(oldCenter)
                    offlineRunning = false
                    offlineBtn.isEnabled = true
                    offlineInfo.text = "Done ✓ The map around ${d.name} is saved for offline use."
                    return
                }
                val (c, z) = steps[i]
                map.controller.setZoom(z)
                map.controller.setCenter(c)
                i++
                offlineInfo.text = "Saving map… ${i * 100 / steps.size}% (the map will move on screen)"
                ui.postDelayed(this, 1400)
            }
        }
        ui.post(runner)
    }

    /* ---------------- utils ---------------- */

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    @Suppress("unused")
    private fun clamp(v: Double, a: Double, b: Double) = min(max(v, a), b)
}
