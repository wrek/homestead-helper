package com.homesteadhelper

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class MainActivity : Activity() {

    private lateinit var store: Store
    private lateinit var stats: Stats
    private lateinit var screens: Map<String, View>
    private var dashView: View? = null
    private lateinit var stage: FrameLayout
    private lateinit var scrollWrap: ScrollView
    // Layout arithmetic (v3.8), computed from the real display
    // metrics in onCreate; shown on the Settings screen.
    private var layoutSummary = ""
    private lateinit var sensorText: TextView
    private lateinit var sensorState: TextView
    private lateinit var chart: ChartView
    private lateinit var trafficList: LinearLayout
    private lateinit var trackerList: LinearLayout
    private lateinit var trackingName: TextView
    private lateinit var trackingRssi: TextView
    private lateinit var trackingTrend: TextView
    private lateinit var trackingBand: TextView
    private lateinit var trackingAge: TextView
    private var trackAddress: String? = null
    private lateinit var victronOnly: CheckBox
    private lateinit var innerText: TextView
    private lateinit var sensorsText: TextView
    private lateinit var heaterStateText: TextView
    private lateinit var heaterTempsText: TextView
    private lateinit var heaterOwnText: TextView
    private lateinit var heaterCmdText: TextView
    private lateinit var heaterBattText: TextView
    private lateinit var heaterBattBtn: Button
    private lateinit var heaterLevelLabel: TextView
    // The level a stepper tap last queued, while its
    // read-back is still in flight (v3.48): rapid taps
    // A heater command's round-trip state (v3.57, the user's
    // honesty requirement, 2026-12-25): set when a command
    // is queued from this screen, cleared when its result
    // lands. While it stands, the heater controls show
    // the sending state and stay disabled, and the level
    // figure keeps the standing confirmed value — the
    // display changes only on the heater's read-back.
    // (This replaces the v3.48 rapid-tap accumulation,
    // which stepped from an unconfirmed target: three
    // quick taps could stack three levels before the
    // first answer came back. One command at a time now,
    // each answered before the next can be queued.)
    private var heaterCmdInFlightSince = 0L
    private lateinit var heaterLevelControl: LevelControlView
    private lateinit var policySaveBtn: Button
    private lateinit var resumeAutoBtn: Button
    private lateinit var heaterPolicyStatus: TextView
    private lateinit var policyModeText: TextView
    private lateinit var masterStatus: TextView
    private lateinit var masterCandidates: LinearLayout
    // The house brain board (dash.brains) from the last
    // feed fetch: the newest brain-heartbeat per brain,
    // which the master card reads eligibility from.
    private var feedBrains: org.json.JSONObject? = null
    private lateinit var updateStatus: TextView
    private lateinit var updateNowBtn: Button
    private var pendingUpdate: Updater.Manifest? = null
    private lateinit var dayTargetValue: TextView
    private lateinit var nightTargetValue: TextView
    private lateinit var overrideSetBtn: Button
    // Editor target state (v3.68, the two-target law):
    // the steppers report whole degrees here; the save
    // reads these, never a text field.
    private var edDayTarget = 71
    private var edNightTarget = 68
    private lateinit var overrideInput: EditText
    private var heaterFetching = false
    // The house feed's heater block, parsed by fetchHeaterState
    // and composed into the tab's lead state block by
    // refreshHeater (v3.35). The tab leads with the heater's
    // ACTUAL read-back state, never with a picker value.
    private var feedHeaterOk = false
    private var feedHeaterFailed = false
    private var feedState = ""
    private var feedMode = ""
    private var feedSetpoint = -1
    private var feedCaseF = Double.NaN
    private var feedUnitCabinF = Double.NaN
    private var feedSupplyV = Double.NaN
    private var feedAgeS = -1L
    private var heaterEditorFilled = false
    private lateinit var settingsStatus: TextView
    private lateinit var heaterStatus: TextView
    private lateinit var tempProStatus: TextView
    private lateinit var truckStatus: TextView
    private lateinit var cabinStatus: TextView
    private lateinit var cabinSaveStatus: TextView
    private lateinit var detailText: TextView
    // The approved face (v3.37): palette, density, and the
    // new faces' views. pal is set in onCreate before any
    // screen builds; every helper below reads it.
    private lateinit var pal: Palette
    private var densityF = 1f
    private val tabViews = mutableMapOf<String, TextView>()
    private lateinit var tabStrip: HorizontalScrollView
    private lateinit var headerLink: TextView
    private lateinit var heroGauge: ArcGaugeView
    private lateinit var heroReadTime: TextView
    private lateinit var heroStale: TextView
    private lateinit var heroSub: TextView
    private lateinit var heroTrend: TextView
    private lateinit var blkCabinV: TextView
    private lateinit var blkCabinS: TextView
    private lateinit var blkAirV: TextView
    private lateinit var blkAirS: TextView
    private lateinit var blkHeatV: TextView
    private lateinit var blkHeatS: TextView
    private lateinit var blkIbcV: TextView
    private lateinit var blkIbcS: TextView
    private lateinit var sparkNow: TextView
    private lateinit var sparkLabel: TextView
    private lateinit var trackSwitch: android.widget.Switch
    private lateinit var trackStateWord: TextView
    private var trackSwitchGuard = false
    // Sensor detail (drill-down) views, v3.40.
    private var detailSubject = "home"
    private lateinit var detailTitle: TextView
    private lateinit var detailValue: TextView
    private lateinit var detailChart: ChartView
    private lateinit var detailBody: TextView
    private lateinit var detailList: TextView
    private var lastFeedFetchMs = 0L
    private lateinit var heaterHeroTemp: TextView
    private lateinit var heaterHeroSub: TextView
    private lateinit var heaterHeroLabel: TextView
    private lateinit var heaterBandBar: BandBarView
    private lateinit var heaterSteps: LevelStepsView
    private lateinit var bandLabel: TextView
    private lateinit var heaterReadTime: TextView
    private lateinit var bannerState: TextView
    private lateinit var bannerCase: TextView
    private lateinit var blkTruthV: TextView
    private lateinit var blkTruthS: TextView
    private lateinit var blkUnitV: TextView
    private lateinit var blkUnitS: TextView
    private lateinit var blkBandV: TextView
    private lateinit var blkBandS: TextView
    private lateinit var blkIbcHV: TextView
    private lateinit var blkIbcHS: TextView
    private lateinit var bannerCard: LinearLayout
    private lateinit var heaterPowerBtn: Button

    private fun dp(v: Int): Int = (v * densityF).toInt()

    /** Status dots (v3.79, the user's spec): a glanceable
     *  dot in front of a tracked device's name or
     *  state — green when the device has been seen or
     *  reached inside its freshness window, red when
     *  it has not. The windows per device class are
     *  named in the build note: TempPro sensors
     *  300 s, Victron banks 300 s, the heater 240 s,
     *  tracker sightings 120 s (the list's own
     *  window), master-board heartbeats 900 s (the
     *  designation law's window). */
    private fun dotSpanned(text: String, fresh: Boolean): SpannableString {
        val out = SpannableString("● " + text)
        out.setSpan(
            ForegroundColorSpan(if (fresh) pal.ok else pal.alert),
            0, 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return out
    }

    private fun dotView(fresh: Boolean): View {
        return View(this).apply {
            val g = GradientDrawable()
            g.shape = GradientDrawable.OVAL
            g.setColor(if (fresh) pal.ok else pal.alert)
            background = g
            layoutParams = LinearLayout.LayoutParams(
                dp(10), dp(10)
            ).apply { marginEnd = dp(8) }
        }
    }

    private fun roundRect(fill: Int, radiusDp: Int, stroke: Boolean = true): GradientDrawable {
        val g = GradientDrawable()
        g.shape = GradientDrawable.RECTANGLE
        g.cornerRadius = dp(radiusDp).toFloat()
        g.setColor(fill)
        if (stroke) g.setStroke(dp(1), pal.border)
        return g
    }

    private fun blend(a: Int, b: Int, f: Float): Int {
        fun ch(ca: Int, cb: Int) = (ca + (cb - ca) * f).toInt()
        return android.graphics.Color.rgb(
            ch(android.graphics.Color.red(a),
                android.graphics.Color.red(b)),
            ch(android.graphics.Color.green(a),
                android.graphics.Color.green(b)),
            ch(android.graphics.Color.blue(a),
                android.graphics.Color.blue(b))
        )
    }

    /** A card face with depth (v3.66): a soft vertical
     *  gradient from the surface toward the background,
     *  a thin border, 16dp corners. Every card and block
     *  in the app draws from this one helper, so the
     *  depth is the same everywhere. */
    private fun cardBg(): GradientDrawable {
        val g = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(pal.surface, blend(pal.surface, pal.bg, 0.45f))
        )
        g.shape = GradientDrawable.RECTANGLE
        g.cornerRadius = dp(16).toFloat()
        g.setStroke(dp(1), pal.border)
        return g
    }

    private fun resId(name: String, type: String): Int =
        resources.getIdentifier(name, type, packageName)

    /** The mode's icon resource (v3.66): sun for day,
     *  moon for night, none when no band is in force or
     *  the mode is unknown. */
    private fun modeIconRes(mode: String): Int = when (mode) {
        "day" -> resId("ic_sun", "drawable")
        "night" -> resId("ic_moon", "drawable")
        else -> 0
    }

    /** A design card: gradient fill, thin border, 16dp
     *  corners, 18dp inside. Vertical column. */
    private fun card(marginTopDp: Int = 14): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        c.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(marginTopDp) }
        return c
    }

    private fun labelTv(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(pal.textSecondary)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.06f
    }

    private fun monoTv(sp: Float, bold: Boolean = true): TextView =
        TextView(this).apply {
            textSize = sp
            setTextColor(pal.textPrimary)
            typeface = Typeface.create(
                Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL
            )
        }

    private fun bodyTv(sp: Float = 17f): TextView = TextView(this).apply {
        textSize = sp
        setTextColor(pal.textPrimary)
    }

    /** One VRM-Brief block: name, big value, state word.
     *  Returns (value view, state view); the card is added
     *  to the parent grid row by the caller. */
    private fun blockCard(name: String): Triple<LinearLayout, TextView, TextView> {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        c.addView(labelTv(name))
        val v = monoTv(30f)
        v.setPadding(0, dp(4), 0, 0)
        c.addView(v)
        val s = bodyTv(14f)
        s.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        c.addView(s)
        return Triple(c, v, s)
    }

    private fun gridRow(blocks: List<LinearLayout>): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        row.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        blocks.forEachIndexed { i, b ->
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            if (i > 0) lp.leftMargin = dp(12)
            b.layoutParams = lp
            row.addView(b)
        }
        return row
    }

    /** A real button face (v3.67): the color as a soft
     *  gradient easing toward the background, a thin
     *  border, 16dp corners — the card depth carried
     *  onto the controls, so buttons read as instruments
     *  rather than form widgets. */
    private fun btnFace(color: Int): GradientDrawable {
        val g = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(color, blend(color, pal.bg, 0.28f))
        )
        g.shape = GradientDrawable.RECTANGLE
        g.cornerRadius = dp(16).toFloat()
        g.setStroke(dp(1), pal.border)
        return g
    }

    private fun bigButton(text: String, primary: Boolean): Button =
        Button(this).apply {
            this.text = text
            textSize = 20f
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (primary) {
                background = btnFace(pal.primaryAction)
                setTextColor(pal.onPrimaryAction)
            } else {
                background = btnFace(pal.raised)
                setTextColor(pal.textPrimary)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(64)
            ).apply { topMargin = dp(12) }
        }

    /** The legacy screens' tree walk (v3.37): the old faces
     *  were built for the default light theme; on the navy
     *  ground their text would vanish. Every unstyled
     *  TextView/Button/EditText/CheckBox in a legacy screen
     *  takes the palette. Views the new faces built carry
     *  the tag "d37" and keep their own styling. */
    private fun restyleTree(v: View) {
        if (v.tag == "d37") return
        when (v) {
            is Button -> {
                v.setTextColor(pal.textPrimary)
                v.background = roundRect(pal.raised, 10)
                if (v.minHeight < dp(48)) v.minHeight = dp(48)
            }
            is EditText -> {
                v.setTextColor(pal.textPrimary)
                v.setHintTextColor(pal.textSecondary)
                v.background = roundRect(pal.raised, 10)
            }
            is CheckBox -> v.setTextColor(pal.textPrimary)
            is TextView -> v.setTextColor(pal.textPrimary)
        }
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) restyleTree(v.getChildAt(i))
        }
    }

    private var current = "sensor"
    private var detailAddress: String? = null
    private var trafficScanner: BluetoothLeScanner? = null
    private var trafficScanning = false
    private val timeFmt = DateTimeFormatter.ofPattern("HH:mm:ss")

    private val uiHandler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refreshCurrent()
            uiHandler.postDelayed(this, 1000)
        }
    }

    private val trafficCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val rec = result.scanRecord
            var company = -1
            var hex = ""
            val mfr = rec?.manufacturerSpecificData
            if (mfr != null && mfr.size() > 0) {
                company = mfr.keyAt(0)
                val value = mfr.valueAt(0)
                if (value != null) hex = TrafficRegistry.toHex(value)
            }
            TrafficRegistry.note(
                result.device?.address ?: "?", result.rssi,
                rec?.deviceName, company, hex,
                LocalDateTime.now().format(timeFmt)
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Config.init(this)
        store = Store(this)
        stats = Stats(this)
        // The approved face (v3.37): palette and density are
        // seated before any screen builds; every helper and
        // face below reads them.
        pal = Design.palette(store.face())
        densityF = resources.displayMetrics.density
        // The watchdog chain is armed on every open too
        // (v3.38), so an install that lands before the
        // service next runs still leaves the chain standing.
        WatchdogReceiver.arm(this)
        BrainWakeReceiver.arm(this)
        // House seat fetch (v3.23): opening the app also pulls the
        // cabin seat from the house, so the seating can land
        // without the service having restarted.
        Thread { Uploader.fetchHouseSeat(store) }.start()
        // Self-update launch check (v3.68): throttled to
        // once per six hours, silent unless a newer build
        // is seated on the server.
        Updater.maybeAutoCheck(this)
        // First open (v3.26, the user's acceptance ruling): a fresh
        // install has never set tracking-desired — the first open
        // sets it and the resume below starts tracking on its
        // own, so all he does is open the app. An explicit Stop
        // writes false, which is respected forever.
        if (!store.trackingDesiredEverSet()) {
            store.setTrackingDesired(true)
        }
        // Permissions before any service start (v3.41, the
        // 2026-12-23 crash): a fresh install under the new
        // package holds no grants, and the service's
        // foreground start enforces BLUETOOTH_CONNECT — so
        // the first open asks first, and the resume below
        // starts the service only once the grant stands.
        // The grant's arrival starts it from
        // onRequestPermissionsResult. Under the old package
        // the grants predated this code, which is why the
        // order never mattered until the package changed.
        val btGranted = Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        if (!btGranted) ensurePermissions()
        // Auto-resume (v3.21): if tracking was on and an install
        // or a restart stopped the service, opening the app brings
        // it back. The Stop button is the only thing that clears
        // the desire; silence never does.
        try {
            val sp = getSharedPreferences("stats", Context.MODE_PRIVATE)
            // Judged by the heartbeat, not the flag (v3.25): the
            // flag survives the kill that stops the service, so a
            // flag-only check waves a dead service through — the
            // exact shape of the 2026-12-21 silence.
            val alive = sp.getBoolean("tracking_on", false) &&
                System.currentTimeMillis() -
                    sp.getLong("alive_ms", 0) < 180_000L
            if (btGranted && store.trackingDesired() && !alive) {
                startForegroundService(
                    Intent(this, BleService::class.java)
                )
            }
        } catch (e: Exception) {
            // A failed resume leaves the Start button as the road.
        }
        val bt = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        trafficScanner = bt.adapter?.bluetoothLeScanner

        // Layout by arithmetic from the real display metrics
        // (v3.8, the user's order 2026-12-21: "Use math to figure out
        // where to put things so they fit on my screen"). Every
        // element gets an explicit pixel size computed here; nothing
        // is left to weights or wrap-content guessing. The two
        // failures this replaces: five wrap-content tab buttons
        // overflowed the screen width so Inner workings and
        // Settings were laid out off-screen and unreachable, and
        // the dashboard never got the full content height.
        val metrics = resources.displayMetrics
        val bounds = if (Build.VERSION.SDK_INT >= 30) {
            windowManager.currentWindowMetrics.bounds
        } else {
            android.graphics.Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        }
        val screenW = bounds.width()
        val screenH = bounds.height()
        val density = metrics.density
        fun barHeight(name: String, fallbackDp: Int): Int {
            val id = resources.getIdentifier(name, "dimen", "android")
            return if (id != 0) resources.getDimensionPixelSize(id)
            else (fallbackDp * density).toInt()
        }
        val statusH = barHeight("status_bar_height", 24)
        val navH = barHeight("navigation_bar_height", 24)
        // The approved strip (v3.37): a 52dp header and an
        // 80dp tab band (60dp pills, 10dp breathing room top
        // and bottom). The old equal-division buttons — the
        // small buttons at the top the user named — are gone:
        // pills are at least 104dp wide and the strip
        // scrolls sideways instead of shrinking them.
        val titleH = (52 * density).toInt()
        val tabH = (80 * density).toInt()
        val sidePad = 32 // px each side, as the layout has always used
        val contentH = screenH - statusH - navH - titleH - tabH
        // Tab order and labels (v3.45, the user's order
        // 2026-12-24): the sensor face is labeled "Battery",
        // Heater runs second, the rest keep their order.
        // v3.46 (the user's order, same day): Sensors, Bluetooth
        // and Tracker fold under Settings — the strip keeps
        // five tabs; the folded screens are reached from
        // entries at the top of Settings and carry a back
        // button to it. v3.58 (the user's order, 2026-12-25):
        // Inner folds under Settings the same way; the
        // strip keeps four tabs.
        // The Dashboard tab exists only when the
        // dashboard module is layered onto the build
        // (v3.81, the user's public-boundary ruling
        // 2026-12-30: the hosted dashboard is a
        // house-only optional mod, never part of the
        // public core); ModHooks answers by
        // reflection and the core runs complete
        // without it.
        val tabIds = mutableListOf(
            "sensor" to "Battery", "heater" to "Heater"
        )
        if (ModHooks.hasDashboard()) {
            tabIds.add("dashboard" to "Dashboard")
        }
        tabIds.add("settings" to "Settings")
        layoutSummary = "screen ${screenW}x$screenH px, density $density; " +
            "status $statusH + title $titleH + tabs $tabH + content $contentH " +
            "+ nav $navH = $screenH; pill tab strip, ${tabIds.size} tabs"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pal.bg)
            // Edge-to-edge is handled by the arithmetic itself: the
            // root's top and bottom padding are exactly the system
            // bar heights read above, and the content height already
            // excludes them, so the parts sum to the screen height.
            setPadding(sidePad, statusH, sidePad, navH)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, titleH
            )
        }
        header.addView(TextView(this).apply {
            text = "Homestead Helper"
            textSize = 18f
            setTextColor(pal.textPrimary)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        headerLink = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.ok)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        header.addView(headerLink)
        root.addView(header)
        val tabsInner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(2), dp(10), dp(2), dp(10))
        }
        for ((id, label) in tabIds) {
            val tv = TextView(this).apply {
                text = label
                textSize = 16f
                gravity = Gravity.CENTER
                minWidth = dp(104)
                setPadding(dp(18), 0, dp(18), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, dp(60)
                ).apply { if (tabViews.isNotEmpty()) leftMargin = dp(8) }
                setOnClickListener { show(id) }
            }
            tabViews[id] = tv
            tabsInner.addView(tv)
        }
        tabStrip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, tabH
            )
            addView(tabsInner)
        }
        root.addView(tabStrip)

        val built = mutableMapOf<String, View>()
        built["sensor"] = buildSensor()
        built["graph"] = buildGraph()
        built["sensordetail"] = buildSensorDetail()
        built["sensors"] = buildSensors()
        built["heater"] = buildHeater()
        built["traffic"] = buildTraffic()
        built["tracker"] = buildTracker()
        built["tracking"] = buildTracking()
        built["inner"] = buildInner()
        built["settings"] = buildSettings()
        built["detail"] = buildDetail()
        screens = built
        // The legacy screens take the palette by tree walk;
        // the two new faces style themselves.
        for (k in listOf(
            "sensors", "traffic", "tracker", "tracking",
            "inner", "settings", "detail"
        )) {
            built[k]?.let { restyleTree(it) }
        }
        styleTabs()
        val scroll = ScrollView(this)
        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for ((_, v) in built) {
            v.visibility = View.GONE
            holder.addView(v)
        }
        scroll.addView(holder)
        scrollWrap = scroll
        // The content stage gets exactly contentH pixels: screen
        // height minus status bar, title, tab bar and nav bar, all
        // computed above. The scroll area fills it, and the
        // dashboard WebView (created lazily on first show, below)
        // fills it too, so the visible one takes the whole content
        // area top to bottom by construction.
        stage = FrameLayout(this)
        stage.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, contentH
        )
        scroll.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        stage.addView(scroll)
        root.addView(stage)
        setContentView(root)
        show("sensor")
    }

    private fun buildSensor(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // The running state at a glance (v3.21, the user's defect):
        // the first screen says TRACKING ON or OFF in its own
        // line, above everything, refreshed every second.
        sensorState = TextView(this).apply {
            textSize = 15f
            setTextColor(pal.textSecondary)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(4), 0, dp(4))
        }
        col.addView(sensorState)
        // HERO (Tesla pattern, approved mockup): one number,
        // huge and calm — the home bank's voltage, with its
        // charge state in one quiet line under it.
        val hero = card(marginTopDp = 6)
        val labRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labRow.addView(labelTv("HOME BANK"))
        heroStale = TextView(this).apply {
            text = "STALE"
            textSize = 12f
            setTextColor(pal.staleBadgeText)
            background = roundRect(pal.staleBadgeBg, 6, stroke = false)
            setPadding(dp(7), dp(2), dp(7), dp(2))
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            visibility = View.GONE
        }
        labRow.addView(heroStale)
        heroReadTime = TextView(this).apply {
            textSize = 13f
            setTextColor(pal.textSecondary)
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        labRow.addView(heroReadTime)
        hero.addView(labRow)
        // THE ARC GAUGE (v3.66): the web dashboard's dial
        // language brought into the app — the voltage rides
        // a 240-degree arc across the bank's 23–28 V range,
        // the figure itself in the dial's center. The arc's
        // color carries the charge band (ok / warn / alert)
        // and the words under it carry it too — never color
        // alone. It replaces the hero figure and the
        // fullness bar, which said the same thing twice.
        heroGauge = ArcGaugeView(this).apply {
            trackColor = pal.raised
            textColor = pal.textPrimary
            subColor = pal.textSecondary
            arcColor = pal.accent
        }
        hero.addView(heroGauge)
        heroSub = bodyTv(17f)
        hero.addView(heroSub)
        heroTrend = TextView(this).apply {
            textSize = 15f
            setTextColor(pal.textSecondary)
            setPadding(0, dp(6), 0, 0)
        }
        hero.addView(heroTrend)
        // Drill-down: tapping the hero opens the voltage's
        // graph over time (v3.66, the served series).
        hero.setOnClickListener { openGraph("bank_v") }
        col.addView(hero)
        // BRIEF BLOCKS (Victron VRM pattern): one block per
        // source — name, primary value, state in words.
        val (cabinCard, cv, cs) = blockCard("CABIN ONE BANK")
        blkCabinV = cv; blkCabinS = cs
        val (airCard, av, as_) = blockCard("CABIN AIR")
        blkAirV = av; blkAirS = as_
        // Drill-downs (v3.66): the second bank card carries
        // two metrics — its value is the voltage, its
        // sub-line the temperature — and each drills to
        // its own graph. The cabin air card is the cabin
        // temperature.
        cabinCard.setOnClickListener { openGraph("cabin1_v") }
        cv.setOnClickListener { openGraph("cabin1_v") }
        cs.setOnClickListener { openGraph("cabin1_temp_f") }
        airCard.setOnClickListener { openGraph("cabin_temp_f") }
        col.addView(gridRow(listOf(cabinCard, airCard)))
        val (heatCard, hv, hs) = blockCard("HEATER")
        blkHeatV = hv; blkHeatS = hs
        val (ibcCard, iv, is_) = blockCard("IBC OUTDOOR")
        blkIbcV = iv; blkIbcS = is_
        // the user's order (2026-12-24): tapping the heater on
        // the Battery page goes to the Heater tab, not the
        // drill-down the other cards open.
        heatCard.setOnClickListener { show("heater") }
        ibcCard.setOnClickListener { openGraph("outside_temp_f") }
        col.addView(gridRow(listOf(heatCard, ibcCard)))
        // THE ONE CHART CARD (v3.39, the user's ruling: the
        // graph was drawn twice — a sparkline tile and the
        // full chart under it, same series, same low/high.
        // One chart only): the label, the current figure on
        // its own line, and the full ChartView, which draws
        // the 25.0 V dashed generator line and the low/high
        // itself. The sparkline tile is gone.
        val tile = card()
        sparkLabel = labelTv("HOME VOLTAGE")
        tile.addView(sparkLabel)
        sparkNow = monoTv(34f)
        sparkNow.isSingleLine = true
        sparkNow.setAutoSizeTextTypeUniformWithConfiguration(
            22, 34, 2, android.util.TypedValue.COMPLEX_UNIT_SP
        )
        sparkNow.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) }
        tile.addView(sparkNow)
        chart = ChartView(this)
        chart.lineColor = pal.accent
        chart.labelColor = pal.textSecondary
        chart.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 420
        ).apply { topMargin = dp(8) }
        tile.addView(chart)
        tile.setOnClickListener { openGraph("bank_v") }
        col.addView(tile)
        // ONE TOGGLE, NOT TWO BUTTONS (v3.39, the user's
        // ruling): a single switch that shows the tracking
        // state and flips it. The word beside it carries
        // the state in words; the switch's position agrees.
        // The refresh syncs both under a guard so a
        // programmatic set never fires the handler.
        val toggleCard = card()
        val tRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
        }
        val tCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        tCol.addView(labelTv("TRACKING"))
        trackStateWord = bodyTv(17f)
        tCol.addView(trackStateWord)
        tRow.addView(tCol)
        trackSwitch = android.widget.Switch(this)
        trackSwitch.textSize = 20f
        trackSwitch.setOnCheckedChangeListener { _, checked ->
            if (trackSwitchGuard) return@setOnCheckedChangeListener
            if (checked) startTracking() else stopTracking()
        }
        tRow.addView(trackSwitch)
        toggleCard.addView(tRow)
        col.addView(toggleCard)
        // The prose lives here (v3.28, the user's design rule):
        // the fullness method and the full-charge references,
        // behind the collapsed toggle, composed from the same
        // constants the math uses so the text cannot drift.
        col.addView(infoBox(
            "Fullness is an estimate from voltage alone — the " +
                "sense reports no current. The band is the curve " +
                "read at ±0.10 V. Full charge on this bank: " +
                "${ChargeMath.TRUE_FULL_LOW_V}–" +
                "${ChargeMath.TRUE_FULL_HIGH_V} V on charge, " +
                "resting full about ${ChargeMath.RESTING_FULL_V} V. " +
                "The generator charger stops at about " +
                "${ChargeMath.CHARGER_CUTOFF_V} V, so true full " +
                "is not reachable on this charger."
        ))
        return col
    }

    /** The one toggle's two roads (v3.39), lifted whole
     *  from the old Start/Stop buttons so the behavior —
     *  the tap answers at once, a start that throws says
     *  why — survives the control's change of shape. */
    /** The permission grant is a start road too (v3.41):
     *  when the user grants Bluetooth on a fresh install, a
     *  standing tracking desire starts the service at
     *  once — he should not have to tap anything twice. */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 7) return
        val granted = Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(
                Manifest.permission.BLUETOOTH_CONNECT
            ) == PackageManager.PERMISSION_GRANTED
        if (granted && store.trackingDesired()) {
            try {
                startForegroundService(
                    Intent(this, BleService::class.java)
                )
                getSharedPreferences("stats", Context.MODE_PRIVATE)
                    .edit()
                    .putLong(
                        "start_requested_ms",
                        System.currentTimeMillis()
                    )
                    .remove("start_error")
                    .apply()
            } catch (e: Exception) {
                // The state line names a failed start; the
                // toggle remains as the manual road.
            }
        }
    }

    private fun startTracking() {
        ensurePermissions()
        // Never start the service into a refused foreground
        // start (v3.41): without the Bluetooth grant the
        // service's startForeground throws. Ask, record why
        // in the state line's own keys, and let the grant
        // (or a later tap with the grant standing) start it.
        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(
                Manifest.permission.BLUETOOTH_CONNECT
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            val sp0 = getSharedPreferences("stats", Context.MODE_PRIVATE)
            sp0.edit()
                .putString(
                    "start_error",
                    "Bluetooth permission missing — allow it to start tracking"
                )
                .putLong("start_error_ms", System.currentTimeMillis())
                .apply()
            if (::sensorState.isInitialized) {
                sensorState.text =
                    "CANNOT START — Bluetooth permission missing"
            }
            return
        }
        val sp = getSharedPreferences("stats", Context.MODE_PRIVATE)
        try {
            startForegroundService(
                Intent(this, BleService::class.java)
            )
            sp.edit()
                .putLong("start_requested_ms", System.currentTimeMillis())
                .remove("start_error")
                .apply()
            if (::sensorState.isInitialized) {
                sensorState.text = "STARTING…"
            }
        } catch (e: Exception) {
            val why = e.message ?: e.javaClass.simpleName
            sp.edit()
                .putString("start_error", why)
                .putLong("start_error_ms", System.currentTimeMillis())
                .apply()
            if (::sensorState.isInitialized) {
                sensorState.text = "CANNOT START — " + why
            }
        }
    }

    private fun stopTracking() {
        store.setTrackingDesired(false)
        stopService(Intent(this, BleService::class.java))
    }

    private fun openDetail(subject: String) {
        detailSubject = subject
        show("sensordetail")
    }

    // The drill-down graph (v3.66, the user's order): every
    // value readout in the app drills here — one metric
    // over time from the server's served series
    // (series.json, built on the server from the fleet
    // stores), with range chips and the window's low,
    // high, and average. The graph breaks its line where
    // the record is silent; nothing is interpolated.
    private data class GraphMetric(
        val title: String, val unit: String,
        val decimals: Int, val gapMin: Long, val step: Boolean
    )

    private val graphMetrics = mapOf(
        "bank_v" to GraphMetric(
            "Home bank voltage", "V", 2, 20, false),
        "bank_temp_f" to GraphMetric(
            "Home bank temperature", "°F", 0, 20, false),
        "cabin_temp_f" to GraphMetric(
            "Cabin temperature", "°F", 1, 20, false),
        "cabin1_v" to GraphMetric(
            "Second bank voltage", "V", 2, 30, false),
        "cabin1_temp_f" to GraphMetric(
            "Second bank temperature", "°F", 0, 30, false),
        "heater_level" to GraphMetric(
            "Heater level", "", 0, 30, true),
        "heater_case_f" to GraphMetric(
            "Heater case temperature", "°F", 0, 30, false),
        "heater_unit_f" to GraphMetric(
            "Heater unit temperature", "°F", 0, 30, false),
        "outside_temp_f" to GraphMetric(
            "Outside temperature", "°F", 1, 20, false)
    )
    private var graphMetric = "cabin_temp_f"
    private var graphRangeH = 24
    private var graphReturn = "sensor"
    private var seriesJson: org.json.JSONObject? = null
    private var seriesFetchedMs = 0L
    private lateinit var graphTitle: TextView
    private lateinit var graphValue: TextView
    private lateinit var graphStats: TextView
    private lateinit var graphView: GraphView
    private val graphChips = mutableListOf<Button>()

    private fun buildGraph(): View {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(bigButton("‹ Back", primary = false).apply {
            setOnClickListener { show(graphReturn) }
        })
        val c = card()
        graphTitle = labelTv("")
        c.addView(graphTitle)
        graphValue = monoTv(40f)
        c.addView(graphValue)
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        chips.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }
        for (h in listOf(6, 24, 48, 168)) {
            val b = Button(this).apply {
                text = when (h) {
                    6 -> "6H"
                    24 -> "24H"
                    48 -> "48H"
                    else -> "7D"
                }
                isAllCaps = false
                textSize = 15f
                layoutParams = LinearLayout.LayoutParams(
                    0, dp(48), 1f
                ).apply { if (h != 6) leftMargin = dp(8) }
                setOnClickListener {
                    graphRangeH = h
                    renderGraph()
                }
            }
            graphChips.add(b)
            chips.addView(b)
        }
        c.addView(chips)
        graphView = GraphView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(280)
            ).apply { topMargin = dp(10) }
        }
        c.addView(graphView)
        graphStats = bodyTv(15f).apply {
            setPadding(0, dp(10), 0, 0)
        }
        c.addView(graphStats)
        col.addView(c)
        col.addView(bodyTv(13f).apply {
            setTextColor(pal.textSecondary)
            text = "Served from the house record: two-minute " +
                "averages for the last two days, fifteen-minute " +
                "before that. A break in the line is a silence " +
                "in the record — nothing is filled in, and " +
                "silent spans are shaded."
            setPadding(0, dp(10), 0, 0)
        })
        return col
    }

    private fun openGraph(metric: String) {
        graphMetric = metric
        graphReturn = current
        show("graph")
        renderGraph()
        if (seriesJson == null ||
            System.currentTimeMillis() - seriesFetchedMs > 300_000
        ) {
            fetchSeries()
        }
    }

    private fun fetchSeries() {
        Thread {
            var obj: org.json.JSONObject? = null
            try {
                val url = java.net.URL(
                    Config.dashboardUrl() + "series.json"
                )
                val conn = url.openConnection()
                    as java.net.HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 12000
                obj = org.json.JSONObject(
                    conn.inputStream.bufferedReader().readText()
                )
            } catch (e: Exception) {
                obj = null
            }
            runOnUiThread {
                if (obj != null) {
                    seriesJson = obj
                    seriesFetchedMs = System.currentTimeMillis()
                }
                if (current == "graph") renderGraph()
            }
        }.start()
    }

    private fun renderGraph() {
        if (!::graphView.isInitialized) return
        val m = graphMetrics[graphMetric] ?: return
        graphTitle.text = m.title.uppercase()
        fun fmt(v: Double): String {
            val s = String.format("%." + m.decimals + "f", v)
            return if (m.unit.isEmpty()) s else "$s ${m.unit}"
        }
        val now = System.currentTimeMillis()
        val start = now - graphRangeH * 3600_000L
        val all = mutableListOf<Pair<Long, Double>>()
        val arr = seriesJson?.optJSONObject("metrics")
            ?.optJSONArray(graphMetric)
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val p = arr.optJSONArray(i) ?: continue
                all.add(p.optLong(0) * 1000L to p.optDouble(1))
            }
        }
        val win = all.filter { it.first in start..now + 300_000 }
        graphView.points = win
        graphView.windowStartMs = start
        graphView.windowEndMs = now
        graphView.gapMs = m.gapMin * 60_000L
        graphView.stepMode = m.step
        graphView.lineColor = pal.accent
        graphView.gridColor = pal.border
        graphView.textColor = pal.textSecondary
        graphView.formatValue = { v -> fmt(v) }
        graphView.invalidate()
        val ranges = listOf(6, 24, 48, 168)
        graphChips.forEachIndexed { i, b ->
            val sel = ranges[i] == graphRangeH
            b.background = roundRect(
                if (sel) pal.primaryAction else pal.raised, 10
            )
            b.setTextColor(
                if (sel) pal.onPrimaryAction else pal.textPrimary
            )
        }
        val lastPt = all.lastOrNull()
        if (lastPt == null) {
            graphValue.text = "—"
            graphStats.text = if (seriesJson == null) {
                "Loading the served series…"
            } else {
                "No readings for this metric yet."
            }
            return
        }
        graphValue.text = fmt(lastPt.second)
        val lastWhen = java.text.SimpleDateFormat(
            "MMM d HH:mm", java.util.Locale.US
        ).format(java.util.Date(lastPt.first))
        graphStats.text = if (win.size >= 2) {
            val lo = win.minOf { it.second }
            val hi = win.maxOf { it.second }
            val avg = win.sumOf { it.second } / win.size
            "Last reading $lastWhen · ${fmt(lastPt.second)}\n" +
                "Window: low ${fmt(lo)} · high ${fmt(hi)} · " +
                "average ${fmt(avg)}"
        } else {
            "Last reading $lastWhen · ${fmt(lastPt.second)}\n" +
                "Not enough readings inside this window for " +
                "low / high / average."
        }
    }

    /** The drill-down view (v3.40, the user's layout, exactly):
     *  a larger graph of the tapped series at the top, the
     *  details beneath it — current value, low and high,
     *  trend, read times, and the readings themselves. */
    private fun buildSensorDetail(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val back = Button(this).apply {
            text = "‹ Battery"
            textSize = 18f
            setTextColor(pal.textPrimary)
            background = roundRect(pal.raised, 14)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            )
            setOnClickListener { show("sensor") }
        }
        col.addView(back)
        detailTitle = labelTv("DETAIL")
        detailTitle.setPadding(0, dp(14), 0, 0)
        col.addView(detailTitle)
        detailValue = monoTv(48f)
        detailValue.isSingleLine = true
        detailValue.setAutoSizeTextTypeUniformWithConfiguration(
            28, 48, 2, android.util.TypedValue.COMPLEX_UNIT_SP
        )
        col.addView(detailValue)
        val chartCard = card()
        detailChart = ChartView(this)
        detailChart.lineColor = pal.accent
        detailChart.labelColor = pal.textSecondary
        detailChart.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 560
        )
        chartCard.addView(detailChart)
        col.addView(chartCard)
        detailBody = bodyTv(16f)
        detailBody.setPadding(0, dp(6), 0, 0)
        col.addView(detailBody)
        detailList = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.textSecondary)
            typeface = Typeface.MONOSPACE
            setPadding(0, dp(10), 0, 0)
        }
        col.addView(detailList)
        return col
    }

    private fun refreshSensorDetail() {
        if (!::detailChart.isInitialized) return
        val now = System.currentTimeMillis()
        fun seriesNote(n: Int): String =
            if (n < 2) "\nThe graph grows as this phone hears more — " +
                "$n reading(s) so far." else ""
        fun listText(rows: List<Pair<Long, Double>>, fmt: String): String =
            rows.takeLast(12).reversed().joinToString("\n") {
                timeOfDay(it.first) + " · " + fmt.format(it.second)
            }
        when (detailSubject) {
            "cabin" -> {
                detailTitle.text = "CABIN ONE BANK — VOLTAGE"
                val ring = store.ring("cabin")
                detailChart.thresholdV = 24.5
                detailChart.points = ring.map { it.second }
                detailChart.invalidate()
                val cab = store.cabinLatest()
                if (cab == null) {
                    detailValue.text = "—"
                    detailBody.text = "No second bank reading yet." + seriesNote(ring.size)
                    detailList.text = ""
                } else {
                    val v = cab.optDouble("volts", Double.NaN)
                    val tc = cab.optDouble("temp_c", Double.NaN)
                    val t = cab.optLong("t", 0)
                    detailValue.text = if (v.isNaN()) "—" else "%.1f V".format(v)
                    val lo = if (ring.isEmpty()) null else ring.minOf { it.second }
                    val hi = if (ring.isEmpty()) null else ring.maxOf { it.second }
                    detailBody.text = "Second bank battery bank" +
                        (if (!tc.isNaN()) " · %.0f °F at the Victron sensor".format(tc * 9.0 / 5.0 + 32.0) else "") +
                        (if (lo != null && hi != null) "\nLow %.2f · high %.2f (this phone's record)".format(lo, hi) else "") +
                        (if (t > 0) "\nLast read " + timeOfDay(t) + readAgeSuffix(now - t) else "") +
                        "\nThe dashed line is 24.5 V, the low-battery alert level." +
                        seriesNote(ring.size)
                    detailList.text = listText(ring, "%.2f V")
                }
            }
            "air" -> {
                detailTitle.text = "CABIN AIR — TP357S"
                val ring = store.ring("air")
                detailChart.thresholdV = null
                detailChart.points = ring.map { it.second }
                detailChart.invalidate()
                val e = store.tempProLatest().optJSONObject(Config.cabinMac())
                if (e == null) {
                    detailValue.text = "—"
                    detailBody.text = "No cabin air reading yet." + seriesNote(ring.size)
                    detailList.text = ""
                } else {
                    val f = e.optDouble("temp_f", Double.NaN)
                    val t = e.optLong("t", 0)
                    detailValue.text = if (f.isNaN()) "—" else "%.0f °F".format(f)
                    val lo = if (ring.isEmpty()) null else ring.minOf { it.second }
                    val hi = if (ring.isEmpty()) null else ring.maxOf { it.second }
                    detailBody.text = "The cabin truth sensor — the heater loop holds 68–72 °F against this read." +
                        (if (lo != null && hi != null) "\nLow %.0f · high %.0f °F (this phone's record)".format(lo, hi) else "") +
                        (if (t > 0) "\nLast read " + timeOfDay(t) + readAgeSuffix(now - t) else "") +
                        seriesNote(ring.size)
                    detailList.text = listText(ring, "%.1f °F")
                }
            }
            "ibc" -> {
                detailTitle.text = "IBC OUTDOOR"
                val ring = store.ring("ibc")
                detailChart.thresholdV = null
                detailChart.points = ring.map { it.second }
                detailChart.invalidate()
                val e = store.tempProLatest().optJSONObject(Config.outdoorMac())
                if (e == null) {
                    detailValue.text = "—"
                    detailBody.text = "No outdoor reading yet." + seriesNote(ring.size)
                    detailList.text = ""
                } else {
                    val f = e.optDouble("temp_f", Double.NaN)
                    val t = e.optLong("t", 0)
                    detailValue.text = if (f.isNaN()) "—" else "%.0f °F".format(f)
                    val lo = if (ring.isEmpty()) null else ring.minOf { it.second }
                    val hi = if (ring.isEmpty()) null else ring.maxOf { it.second }
                    detailBody.text = "Outside air at the IBC tote." +
                        (if (lo != null && hi != null) "\nLow %.0f · high %.0f °F (this phone's record)".format(lo, hi) else "") +
                        (if (t > 0) "\nLast read " + timeOfDay(t) + readAgeSuffix(now - t) else "") +
                        "\nIts humidity figure is bagged at the tote, not ambient." +
                        seriesNote(ring.size)
                    detailList.text = listText(ring, "%.1f °F")
                }
            }
            "heater" -> {
                detailTitle.text = "HEATER — CASE TEMPERATURE"
                val ring = store.ring("heatercase")
                detailChart.thresholdV = null
                detailChart.points = ring.map { it.second }
                detailChart.invalidate()
                val hr = heaterRead()
                if (hr == null) {
                    detailValue.text = "—"
                    detailBody.text = "No heater read yet — not from this phone, not from the house feed." +
                        seriesNote(ring.size)
                    detailList.text = ""
                } else {
                    detailValue.text = when {
                        hr.state.startsWith("error") ->
                            Regex("E\\d+").find(hr.state)?.value ?: "FAULT"
                        hr.mode == "off" || hr.state.startsWith("off") ||
                            hr.state.startsWith("turning off") -> "OFF"
                        hr.mode == "level" && hr.setpoint in 1..10 -> "L${hr.setpoint}"
                        else -> "ON"
                    }
                    detailBody.text = "State: " + hr.state +
                        "\nMode: " + hr.mode +
                        (if (hr.setpoint in 1..10) " · level ${hr.setpoint}" else "") +
                        (if (!hr.caseF.isNaN()) "\nCase %.0f °F".format(hr.caseF) else "") +
                        (if (!hr.unitCabinF.isNaN()) "\nAt the unit %.0f °F (not cabin air)".format(hr.unitCabinF) else "") +
                        (if (!hr.supplyV.isNaN()) "\nSupply %.1f V".format(hr.supplyV) else "") +
                        "\nRead via " + hr.src +
                        (if (hr.ageMs >= 0) " · " + ageTextShort(hr.ageMs) + " ago" else "") +
                        seriesNote(ring.size)
                    detailList.text = listText(ring, "%.0f °F")
                }
            }
            else -> {
                detailTitle.text = "HOME BANK — VOLTAGE"
                val hist = store.history()
                detailChart.thresholdV = 25.0
                detailChart.points = hist.map { it.second }
                detailChart.invalidate()
                val last = hist.lastOrNull()
                if (last == null) {
                    detailValue.text = "—"
                    detailBody.text = "No home bank reading decoded yet."
                    detailList.text = ""
                } else {
                    detailValue.text = "%.1f V".format(last.second)
                    val lo = hist.minOf { it.second }
                    val hi = hist.maxOf { it.second }
                    var trend = ""
                    if (hist.size >= 2) {
                        try {
                            val t0 = LocalDateTime.parse(hist.first().first)
                            val t1 = LocalDateTime.parse(last.first)
                            val hrs = java.time.Duration.between(t0, t1).seconds / 3600.0
                            if (hrs > 0.01) {
                                trend = "\nTrend %+.2f V per hour over %d readings".format(
                                    (last.second - hist.first().second) / hrs, hist.size
                                )
                            }
                        } catch (e: Exception) {
                        }
                    }
                    fun tsText(ts: String): String = try {
                        timeOfDay(
                            LocalDateTime.parse(ts).atZone(
                                java.time.ZoneId.systemDefault()
                            ).toInstant().toEpochMilli()
                        )
                    } catch (e: Exception) {
                        ts
                    }
                    detailBody.text = "Low %.2f · high %.2f".format(lo, hi) +
                        (if (!last.third.isNaN())
                            "\nVictron bank temperature %.0f °F".format(
                                last.third * 9.0 / 5.0 + 32.0
                            ) else "") + trend +
                        "\nLast read " + tsText(last.first) +
                        "\nThe dashed line is 25.0 V, the generator line."
                    detailList.text = hist.takeLast(12).reversed().joinToString("\n") {
                        tsText(it.first) + " · %.2f V".format(it.second)
                    }
                }
            }
        }
    }

    private fun buildSensors(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(backToSettingsButton())
        sensorsText = TextView(this).apply { textSize = 15f }
        col.addView(sensorsText)
        return col
    }

    /** Back to Settings (v3.46): the screens folded under
     *  Settings open with this at the top — the tab strip
     *  no longer carries them, so each one keeps its own
     *  road back. Same shape as the drill-down's back
     *  button. */
    private fun backToSettingsButton(): Button {
        return Button(this).apply {
            text = "‹ Settings"
            textSize = 18f
            isAllCaps = false
            setTextColor(pal.textPrimary)
            background = roundRect(pal.raised, 14)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            ).apply { bottomMargin = dp(10) }
            setOnClickListener { show("settings") }
        }
    }

    /** The Sensors screen: latest decoded TempPro reading per
     *  sensor, read from the phone's decoded store (Store's
     *  tempProLatest — the same decoded values the uploaded rows
     *  carry into the house store on the server). Units are labeled
     *  by placement, per the 2026-12-21 app-pair pin: the unit
     *  whose BLE name is "TP357S (F40E)" is the outdoor IBC unit;
     *  its humidity is bagged (not ambient) and is flagged so. */
    private fun refreshSensors() {
        val latest = store.tempProLatest()
        val sb = StringBuilder()
        val dots = mutableListOf<Pair<Int, Boolean>>()
        fun dot(fresh: Boolean) {
            dots.add(sb.length to fresh)
            sb.append("● ")
        }
        sb.append("ThermoPro sensors\n\n")
        val macs = latest.keys().asSequence().toList().sorted()
        if (macs.isEmpty()) {
            sb.append("No decoded readings yet. Readings appear " +
                "here while tracking runs within reach of a sensor.\n")
        }
        // Known units by placement (app-pair pin, 2026-12-21);
        // house-seated labels (v3.26) stand over these defaults.
        val placements = mapOf(
            Config.outdoorMac() to Config.outdoorLabel(),
            Config.cabinMac() to Config.cabinLabel()
        ) + store.tempProLabels()
        for (mac in macs) {
            val e = latest.optJSONObject(mac) ?: continue
            val placed = placements.entries
                .firstOrNull { it.key.equals(mac, true) }?.value
            val name = e.optString("name", "")
            val label = placed ?: if (
                name.isNotEmpty() && name != "null"
            ) {
                name
            } else {
                "ThermoPro sensor"
            }
            val t = e.optLong("t", 0)
            val ageMin = if (t > 0) {
                (System.currentTimeMillis() - t) / 60_000
            } else {
                -1
            }
            val stale = if (ageMin >= 0 && ageMin > 10) {
                "  [STALE — last heard $ageMin min ago]"
            } else {
                ""
            }
            dot(t > 0 &&
                System.currentTimeMillis() - t <= 300_000)
            sb.append("$label  ($mac)$stale\n")
            sb.append(
                "  %.1f F  (%.1f C)   humidity %d%%\n".format(
                    e.optDouble("temp_f", 0.0),
                    e.optDouble("temp_c", 0.0),
                    e.optInt("humidity", 0)
                )
            )
            if (placed == "outdoor sensor") {
                sb.append("  humidity is bagged at the tote — " +
                    "not ambient air.\n")
            }
            sb.append("  tail ${e.optString("tail", "")} " +
                "(battery byte not yet pinned)\n\n")
        }
        for ((mac, label) in placements) {
            if (macs.none { it.equals(mac, true) }) {
                dot(false)
                sb.append("$label: not heard yet on this phone.\n")
            }
        }
        val cabin = store.cabinLatest()
        sb.append("\n")
        val cabinT = cabin?.optLong("t", 0) ?: 0
        dot(cabin != null && cabinT > 0 &&
            System.currentTimeMillis() - cabinT <= 300_000)
        sb.append("Second bank battery sensor\n")
        if (cabin == null) {
            sb.append("  No decoded cabin reading yet. Raw packets " +
                "are logged whenever the phone is in range; decoding " +
                "starts once its key is saved in Settings.\n")
        } else {
            val t = cabin.optLong("t", 0)
            val ageMin = if (t > 0) {
                (System.currentTimeMillis() - t) / 60_000
            } else {
                -1
            }
            sb.append(String.format(
                "  %.2f V, %.1f °C (heard %s)\n",
                cabin.optDouble("volts", Double.NaN),
                cabin.optDouble("temp_c", Double.NaN),
                if (ageMin >= 0) "$ageMin min ago" else "at an unknown time"
            ))
        }
        // The home bank's Victron (v3.79): the second
        // bank joins the device list here so both
        // Victrons carry the status dot in one place;
        // its values live on the Battery tab, its
        // last-heard in the service's stats.
        val statsPrefs = getSharedPreferences(
            "stats", Context.MODE_PRIVATE)
        val vicLast = statsPrefs.getLong("adv_last_ms", 0)
        sb.append("\n")
        dot(vicLast > 0 &&
            System.currentTimeMillis() - vicLast <= 300_000)
        sb.append("Home bank battery sensor\n")
        sb.append(
            if (vicLast > 0) {
                "  last heard " +
                    "${(System.currentTimeMillis() - vicLast) / 60_000} min ago" +
                    " — values on the Battery tab.\n"
            } else {
                "  not heard yet on this phone.\n"
            }
        )
        val spanned = SpannableString(sb.toString())
        for ((i, fresh) in dots) {
            spanned.setSpan(
                ForegroundColorSpan(
                    if (fresh) pal.ok else pal.alert),
                i, i + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        sensorsText.text = spanned
    }

    /** the user's design rule (2026-12-21): explanatory text lives in
     *  a collapsed info box, closed by default, expandable when he
     *  wants to read it. Screens carry labels, fields, buttons,
     *  and status lines only; status lines are data and stay
     *  visible. Applied app-wide in v3.19. */
    private fun infoBox(body: String): View {
        // The collapsed explanation seat (the user's standing
        // rule; v3.37 styling): a 48dp toggle in secondary,
        // the body in secondary beneath it, closed by
        // default, always the last element of its section.
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val bodyView = TextView(this).apply {
            text = body
            textSize = 14f
            setTextColor(pal.textSecondary)
            visibility = View.GONE
        }
        val toggle = TextView(this).apply {
            text = "Info ▸"
            textSize = 15f
            setTextColor(pal.textSecondary)
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)
            )
            setOnClickListener {
                val open = bodyView.visibility == View.VISIBLE
                bodyView.visibility = if (open) View.GONE else View.VISIBLE
                text = if (open) "Info ▸" else "Info ▾"
            }
        }
        col.addView(toggle)
        col.addView(bodyView)
        return col
    }

    /** The Heater screen (v3.13, control surface v3.33): the
     *  diesel heater's state from the house feed (live.json
     *  dash.heater, the the desktop logger poller's minutely read) and from
     *  this phone's own GATT reads, the cabin temperatures side
     *  by side, manual on/off/level controls confirmed by the
     *  heater's read-back, and the policy editor. The loop runs
     *  on the the desktop logger while it is awake and on this phone when
     *  it is not, under the user's rules (band on the TP357S cabin
     *  sensor, presence-gated starts, manual wins). */
    private fun buildHeater(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // HERO (Tesla pattern): the cabin temperature, huge,
        // with the heater's state in one quiet line under it.
        val hero = card(marginTopDp = 6)
        val labRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heaterHeroLabel = labelTv("CABIN ONE AIR")
        heaterHeroLabel.compoundDrawablePadding = dp(6)
        labRow.addView(heaterHeroLabel)
        heaterReadTime = TextView(this).apply {
            textSize = 13f
            setTextColor(pal.textSecondary)
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        labRow.addView(heaterReadTime)
        hero.addView(labRow)
        heaterHeroTemp = monoTv(80f)
        hero.addView(heaterHeroTemp)
        heaterHeroSub = bodyTv(17f)
        hero.addView(heaterHeroSub)
        // THE BAND BAR (v3.66): the cabin temperature
        // against the band in force, drawn — the band as
        // a segment, the temperature as a marker riding
        // it, its color the in-band verdict the words
        // beside it also carry. The mode's sun or moon
        // rides the hero label above.
        heaterBandBar = BandBarView(this).apply {
            segColor = pal.info
            trackColor = pal.raised
            textColor = pal.textSecondary
        }
        hero.addView(heaterBandBar)
        hero.setOnClickListener { openGraph("cabin_temp_f") }
        col.addView(hero)
        // STATE BANNER: the heater's condition in words,
        // with the case temperature and supply beside it.
        bannerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg()
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        bannerCard.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        val bannerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        bannerState = TextView(this).apply {
            textSize = 30f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        bannerRow.addView(bannerState)
        bannerCase = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.END
            setTextColor(pal.textPrimary)
            typeface = Typeface.MONOSPACE
        }
        bannerRow.addView(bannerCase)
        bannerCard.addView(bannerRow)
        // THE LEVEL, DRAWN (v3.66): ten steps under the
        // state word, filled to the heater's level — a
        // visual, not a text line. Tapping the banner
        // drills to the case temperature's graph; the
        // steps drill to the level's.
        heaterSteps = LevelStepsView(this).apply {
            dimColor = pal.raised
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(16)
            ).apply { topMargin = dp(10) }
        }
        bannerCard.addView(heaterSteps)
        bannerCard.setOnClickListener { openGraph("heater_case_f") }
        heaterSteps.setOnClickListener { openGraph("heater_level") }
        col.addView(bannerCard)
        // BRIEF BLOCKS: truth sensor, the unit's own sensor
        // (named as what it is), outdoor sensor, target band.
        val (truthCard, tv, ts) = blockCard("CABIN SENSOR")
        blkTruthV = tv; blkTruthS = ts
        val (unitCard, uv, us) = blockCard("AT THE UNIT")
        blkUnitV = uv; blkUnitS = us
        // Drill-downs (v3.66): the truth sensor is the
        // cabin temperature; the unit card is the unit's
        // own temperature.
        truthCard.setOnClickListener { openGraph("cabin_temp_f") }
        unitCard.setOnClickListener { openGraph("heater_unit_f") }
        col.addView(gridRow(listOf(truthCard, unitCard)))
        val (ibcCard, iv, isx) = blockCard("IBC OUTDOOR")
        blkIbcHV = iv; blkIbcHS = isx
        val (bandCard, bv, bs) = blockCard("TARGET")
        blkBandV = bv; blkBandS = bs
        bandLabel = bandCard.getChildAt(0) as TextView
        bandLabel.compoundDrawablePadding = dp(6)
        ibcCard.setOnClickListener { openGraph("outside_temp_f") }
        col.addView(gridRow(listOf(ibcCard, bandCard)))
        // CONTROLS: one 76dp button whose face is the
        // heater's current state; tapping it asks for the
        // opposite, range-gated and read-back-confirmed as
        // every command here. The stepper picks a TARGET
        // and says so.
        val controls = card()
        controls.addView(labelTv("HEATER CONTROL"))
        heaterPowerBtn = Button(this).apply {
            textSize = 20f
            isAllCaps = false
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(76)
            ).apply { topMargin = dp(10) }
            setOnClickListener {
                val hr = heaterRead()
                val on = hr != null &&
                    (hr.state.startsWith("heating") ||
                        hr.mode == "level" || hr.mode == "temperature")
                queueHeaterCmd(if (on) "off" else "on", null)
            }
        }
        controls.addView(heaterPowerBtn)
        val lvlRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        lvlRow.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        // The level control (v3.67): the banner's ten-step
        // language made tappable. The figure above the
        // steps is the heater's own current level from its
        // read — the only level figure on the screen — and
        // the steps fill to the same confirmed read. A tap
        // on a step asks for that level at once, through
        // the same command road the old −/+ stepper used
        // (v3.48's simplification, v3.57's law): sends only
        // from a confirmed level read, and the control
        // holds a disabled sending state until the result
        // lands.
        heaterLevelLabel = TextView(this).apply {
            text = "Level —"
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(pal.textPrimary)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        lvlRow.addView(heaterLevelLabel)
        controls.addView(lvlRow)
        heaterLevelControl = LevelControlView(this).apply {
            dimColor = pal.raised
            fillColor = pal.accent
            onAccent = pal.onAccent
            dimText = pal.textSecondary
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44)
            ).apply { topMargin = dp(10) }
            onPick = { target ->
                val hr = heaterRead()
                val base = if (hr != null && hr.mode == "level" &&
                    hr.setpoint in 1..10
                ) {
                    hr.setpoint
                } else {
                    null
                }
                if (base != null && target != base) {
                    queueHeaterCmd("level", target)
                }
            }
        }
        controls.addView(heaterLevelControl)
        // Resume automatic control (v3.61, the user's ruling):
        // shown only while the brain stands suspended —
        // a hand set the heater, so the hand is in control;
        // one tap hands control back to the brain at the
        // standing state. No policy cycling, no Settings
        // trip. Visibility is composed in refreshHeater.
        resumeAutoBtn = Button(this).apply {
            text = "Resume automatic control"
            textSize = 17f
            isAllCaps = false
            setTextColor(pal.textPrimary)
            background = btnFace(pal.raised)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            ).apply { topMargin = dp(12) }
            visibility = View.GONE
            setOnClickListener {
                store.resumeAutomaticControl()
                refreshHeater()
            }
        }
        controls.addView(resumeAutoBtn)
        // The manual override (v3.68): out of the policy
        // section under Ticket 901's cleanup — it is a
        // control, so it lives with the controls. Setting
        // it writes the standing policy row with only the
        // override changed, through the same save road.
        controls.addView(labelTv("MANUAL OVERRIDE LEVEL (1-10, BLANK = NONE)"))
        val ovRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        overrideInput = EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setTextColor(pal.textPrimary)
            setHintTextColor(pal.textSecondary)
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    blend(pal.raised, pal.bg, 0.35f), pal.raised
                )
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), pal.border)
            }
            setPadding(dp(14), 0, dp(14), 0)
            minHeight = dp(56)
            textSize = 17f
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        }
        ovRow.addView(overrideInput)
        overrideSetBtn = Button(this).apply {
            text = "Set"
            textSize = 16f
            isAllCaps = false
            setTextColor(pal.textPrimary)
            background = btnFace(pal.raised)
            layoutParams = LinearLayout.LayoutParams(
                dp(96), dp(56)
            ).apply { leftMargin = dp(10) }
            setOnClickListener { saveHeaterOverride() }
        }
        ovRow.addView(overrideSetBtn)
        controls.addView(ovRow)
        col.addView(controls)
        heaterCmdText = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.textSecondary)
            setPadding(0, dp(10), 0, 0)
        }
        col.addView(heaterCmdText)
        // The battery-optimization face (v3.51): the app
        // states its own background standing on the Heater
        // tab, in plain words, with the one step that is
        // the user's alone when Android has not granted the
        // exemption. Composed in refreshHeater.
        heaterBattText = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.textSecondary)
            setPadding(0, dp(4), 0, 0)
        }
        col.addView(heaterBattText)
        heaterBattBtn = Button(this).apply {
            text = "Open the battery setting"
            setOnClickListener { openBatteryOptimization() }
        }
        col.addView(heaterBattBtn)
        heaterOwnText = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.textSecondary)
        }
        col.addView(heaterOwnText)
        col.addView(infoBox(
            "This phone runs the heater itself when the " +
                "laptop is asleep, on the cabin sensor, under " +
                "the same law. Commands send only in Bluetooth " +
                "range and count as done only on the heater's " +
                "own read-back."
        ))
        // The full temperature list keeps its card.
        // (v3.76: the refresh action folds into this
        // card as a compact row — a full-width button
        // between cards was pure page length.)
        val tempsCard = card(marginTopDp = 8)
        tempsCard.addView(labelTv("CABIN TEMPERATURES"))
        heaterTempsText = TextView(this).apply {
            textSize = 15f
            setTextColor(pal.textPrimary)
        }
        tempsCard.addView(heaterTempsText)
        tempsCard.addView(Button(this).apply {
            text = "Refresh heater state"
            setOnClickListener { fetchHeaterState() }
        })
        col.addView(tempsCard)
        // DAY / NIGHT TARGETS (v3.68, Ticket 901): the
        // whole policy is two numbers. The band is the
        // target ±2, derived by every reader; there is no
        // loop switch and nothing else to set.
        val polCard = card(marginTopDp = 8)
        polCard.addView(labelTv("DAY / NIGHT TARGETS"))
        policyModeText = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.textSecondary)
        }
        polCard.addView(policyModeText)
        fun targetRow(
            label: String, isDay: Boolean
        ): View {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(TextView(this).apply {
                text = label
                textSize = 17f
                setTextColor(pal.textPrimary)
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
            })
            val value = TextView(this).apply {
                textSize = 24f
                gravity = Gravity.CENTER
                setTextColor(pal.textPrimary)
                typeface = Typeface.create(
                    "sans-serif-medium", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(
                    dp(76), LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            fun bump(delta: Int) {
                if (isDay) {
                    edDayTarget = (edDayTarget + delta)
                        .coerceIn(50, 85)
                    value.text = "$edDayTarget °F"
                } else {
                    edNightTarget = (edNightTarget + delta)
                        .coerceIn(50, 85)
                    value.text = "$edNightTarget °F"
                }
            }
            val minus = Button(this).apply {
                text = "−"
                textSize = 20f
                background = btnFace(pal.raised)
                layoutParams = LinearLayout.LayoutParams(
                    dp(56), dp(52)
                )
                setOnClickListener { bump(-1) }
            }
            val plus = Button(this).apply {
                text = "+"
                textSize = 20f
                background = btnFace(pal.raised)
                layoutParams = LinearLayout.LayoutParams(
                    dp(56), dp(52)
                ).apply { leftMargin = dp(8) }
                setOnClickListener { bump(1) }
            }
            row.addView(minus)
            row.addView(value)
            row.addView(plus)
            if (isDay) dayTargetValue = value
            else nightTargetValue = value
            return row
        }
        polCard.addView(targetRow("Daytime", true))
        polCard.addView(targetRow("Nighttime", false))
        policySaveBtn = bigButton("Save targets", primary = true).apply {
            setOnClickListener { saveHeaterPolicy() }
        }
        polCard.addView(policySaveBtn)
        heaterPolicyStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(pal.textSecondary)
        }
        polCard.addView(heaterPolicyStatus)
        col.addView(polCard)
        // MASTER CONTROL (v3.75; compact radio list
        // v3.76, the user's revision): the designation of
        // the primary brain is a seat fact, switched
        // here and nowhere else. One line per device;
        // a radio beside each device that can be
        // master (selecting it is the switch — the same
        // single policy write underneath), no radio
        // beside one that cannot, its reason in the
        // same line. Eligibility comes from the house
        // brain board (dash.brains), so a selection can
        // never land on a brain that is not there.
        val masterCard = card(marginTopDp = 8)
        masterCard.addView(labelTv("MASTER CONTROL"))
        masterStatus = TextView(this).apply {
            textSize = 14f
            setTextColor(pal.textSecondary)
        }
        masterCard.addView(masterStatus)
        masterCandidates = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        masterCard.addView(masterCandidates)
        col.addView(masterCard)
        refreshMasterCard()
        return col
    }

    /** Compose the master card (v3.75): the standing
     *  designation from the one policy parse, and the
     *  candidates with eligibility from the brain
     *  board (the newest heartbeat per brain; a
     *  heartbeat is fresh for 900 s, the house's
     *  absence threshold). Honest states only: a
     *  candidate the board has not heard from says so,
     *  a heartbeat that reports not control-eligible
     *  names why for the known brains, and without a
     *  board the remote candidates wait for it. No
     *  switch button is ever offered on a guess. */
    private fun refreshMasterCard() {
        if (!::masterCandidates.isInitialized) return
        val pv = policyView()
        val master = pv?.masterHolder
        val own = "phone:" + store.phoneId()
        fun labelOf(id: String): String = when {
            id == "desktop" -> "the desktop logger laptop"
            id == "pi" -> "the Pi"
            id == own -> "this phone"
            id.startsWith("phone:") -> "the other phone"
            else -> id
        }
        masterStatus.text = when {
            master == null ->
                "No master designated — the standing " +
                    "hierarchy governs."
            master == own -> "Master: this phone."
            else -> "Master: ${labelOf(master)}."
        }
        masterCandidates.removeAllViews()
        val nowS = System.currentTimeMillis() / 1000.0
        val ids = mutableListOf("desktop", own, "pi")
        val brains = feedBrains
        if (brains != null) {
            val keys = brains.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.startsWith("phone:") && k != own &&
                    !ids.contains(k)
                ) ids.add(2, k)
            }
        }
        for (id in ids) {
            val hb = brains?.optJSONObject(id)
            var hbS = 0.0
            if (hb != null) {
                hbS = hb.optDouble("ts_epoch", 0.0)
                if (hbS <= 0) {
                    val ms = isoMs(hb.optString("ts"))
                    if (ms > 0) hbS = ms / 1000.0
                }
            }
            val fresh = hb != null && hbS > 0 &&
                nowS - hbS <= 900
            val eligible = when {
                id == own -> true
                hb == null -> false
                !fresh -> false
                else -> hb.optBoolean("control_eligible", false)
            }
            // The badge vocabulary (v3.80, the user's
            // tap: "Badge those states too."): every
            // state in the row renders as a glanceable
            // pill badge, the explanation states
            // included — no spelled-out sentences
            // remain in the rows. The vocabulary:
            //   MASTER       filled accent — the
            //                designated master.
            //   RUNNING      accent text — its brain
            //                is up and eligible.
            //   WAITING      muted — no board yet.
            //   NOT HEARD    alert text — heard
            //                once, stale since.
            //   SHADOW       warn text — hearing and
            //                judging; control not
            //                authorized.
            //   NOT ELIGIBLE muted — not
            //                control-eligible.
            // The dot carries freshness; the badge
            // carries the state. (History: v3.76 set
            // the compact radio rows, v3.78 badged
            // the two status states, v3.80 completes
            // the language over every state.)
            val badge: String
            val badgeFilled: Boolean
            val badgeColor: Int
            when {
                id == master -> {
                    badge = "MASTER"; badgeFilled = true
                    badgeColor = pal.onAccent
                }
                hb == null -> {
                    badge = "WAITING"; badgeFilled = false
                    badgeColor = pal.textSecondary
                }
                !fresh -> {
                    badge = "NOT HEARD"; badgeFilled = false
                    badgeColor = pal.alert
                }
                !eligible && id == "pi" -> {
                    badge = "SHADOW"; badgeFilled = false
                    badgeColor = pal.warn
                }
                !eligible -> {
                    badge = "NOT ELIGIBLE"
                    badgeFilled = false
                    badgeColor = pal.textSecondary
                }
                else -> {
                    badge = "RUNNING"; badgeFilled = false
                    badgeColor = pal.accent
                }
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            if (eligible) {
                row.addView(RadioButton(this).apply {
                    isChecked = id == master
                    setOnClickListener {
                        if (id != master) writeMaster(id)
                    }
                })
            } else {
                row.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        dp(36), dp(1)
                    )
                })
            }
            // The status dot (v3.79): green while the
            // board's heartbeat for this brain is
            // inside the designation law's own window
            // (900 s), red outside it or unheard.
            row.addView(dotView(
                hb != null &&
                    System.currentTimeMillis() / 1000 -
                    hb.optLong("ts_epoch", 0) <= 900
            ))
            row.addView(TextView(this).apply {
                text = labelOf(id)
                textSize = 14f
                setTextColor(pal.textPrimary)
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
            })
            row.addView(TextView(this).apply {
                text = badge
                textSize = 10f
                letterSpacing = 0.08f
                setPadding(dp(8), dp(3), dp(8), dp(3))
                setTextColor(badgeColor)
                background = roundRect(
                    if (badgeFilled) pal.accent else pal.raised,
                    8
                )
            })
            masterCandidates.addView(row)
        }
    }

    private fun refreshHeater() {
        val nowMs = System.currentTimeMillis()
        // Command round-trip bookkeeping (v3.57): a queued
        // command is in flight until its result lands —
        // the result's own timestamp is the proof — and
        // the controls below compose from cmdInFlight. If
        // no result lands within 150 s, the sending state
        // expires and the command line tells the standing
        // truth (still queued, nothing sent yet) instead
        // of holding "Sending…" forever.
        var cmdStaleNote = false
        if (heaterCmdInFlightSince > 0) {
            if (store.heaterCmdResultMs() > heaterCmdInFlightSince) {
                heaterCmdInFlightSince = 0
            } else if (nowMs - heaterCmdInFlightSince > 150_000L) {
                heaterCmdInFlightSince = 0
                cmdStaleNote = true
            }
        }
        val cmdInFlight = heaterCmdInFlightSince > 0
        if (::heaterLevelControl.isInitialized) {
            heaterLevelControl.isEnabled = !cmdInFlight
        }
        // Temperatures from the phone's own decoded store;
        // the TP357S cabin value is the cabin air truth
        // (the user's ruling) and feeds the hero and the band.
        val latest = store.tempProLatest()
        var truthF = Double.NaN
        var truthT = 0L
        val sb = StringBuilder()
        val placements = mapOf(
            Config.cabinMac() to Config.cabinLabel() + " (truth)",
            Config.outdoorMac() to Config.outdoorLabel()
        ) + store.tempProLabels().mapValues {
            if (it.value.contains("cabin")) it.value + " (truth)"
            else it.value
        }
        var any = false
        val tempDots = mutableListOf<Pair<Int, Boolean>>()
        for ((mac, label) in placements) {
            val e = latest.optJSONObject(mac)
            if (e != null) {
                any = true
                val f = e.optDouble("temp_f", Double.NaN)
                if (label.contains("truth")) {
                    truthF = f
                    truthT = e.optLong("t", 0)
                }
                val et = e.optLong("t", 0)
                tempDots.add(
                    sb.length to (et > 0 && nowMs - et <= 300_000)
                )
                sb.append(String.format("● %s: %.1f °F\n", label, f))
            }
        }
        if (!any) sb.append("  No TempPro readings yet on this phone.\n")
        val tempsSpanned = SpannableString(sb.toString())
        for ((i, fresh) in tempDots) {
            tempsSpanned.setSpan(
                ForegroundColorSpan(if (fresh) pal.ok else pal.alert),
                i, i + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        heaterTempsText.text = tempsSpanned
        // THE FACES (v3.37, on the v3.35 truth rules): hero,
        // banner, and blocks all read from the best heater
        // read — this phone's GATT read when fresh, else
        // the house feed — and the TP357S for cabin air.
        val hr = heaterRead()
        heaterHeroTemp.text =
            if (truthF.isNaN()) "—" else "%.0f °F".format(truthF)
        // The band bar, the mode icon, and the level
        // steps (v3.66), composed from the same reads as
        // the faces they sit beside.
        val pvNow = policyView()
        if (::heaterBandBar.isInitialized) {
            if (pvNow != null && !pvNow.effLo.isNaN()) {
                heaterBandBar.visibility = View.VISIBLE
                heaterBandBar.bandLow = pvNow.effLo
                heaterBandBar.bandHigh = pvNow.effHi
                heaterBandBar.current = truthF
                heaterBandBar.markerColor = when {
                    truthF.isNaN() -> pal.textSecondary
                    truthF >= pvNow.effLo &&
                        truthF <= pvNow.effHi -> pal.ok
                    truthF >= pvNow.effLo - 1.5 &&
                        truthF <= pvNow.effHi + 1.5 -> pal.warn
                    else -> pal.alert
                }
            } else {
                heaterBandBar.visibility = View.GONE
            }
            heaterBandBar.invalidate()
        }
        if (::heaterHeroLabel.isInitialized && pvNow != null) {
            heaterHeroLabel.setCompoundDrawablesWithIntrinsicBounds(
                modeIconRes(pvNow.mode), 0, 0, 0
            )
        }
        if (hr == null) {
            heaterReadTime.text =
                if (feedHeaterFailed) "house feed unreachable" else ""
            heaterHeroSub.text = "No heater read yet"
            bannerState.text = dotSpanned("HEATER —", false)
            bannerState.setTextColor(pal.textSecondary)
            bannerCard.background = roundRect(pal.surface, 14)
            bannerCase.text = ""
            heaterPowerBtn.text = "HEATER —"
            heaterPowerBtn.isEnabled = false
            heaterPowerBtn.background = btnFace(pal.raised)
            heaterPowerBtn.setTextColor(pal.textSecondary)
            if (::heaterSteps.isInitialized) {
                heaterSteps.level = 0
                heaterSteps.invalidate()
            }
            if (::heaterLevelControl.isInitialized) {
                heaterLevelControl.level = 0
                heaterLevelControl.invalidate()
            }
            if (::heaterLevelLabel.isInitialized) {
                heaterLevelLabel.text = "Level —"
            }
        } else {
            heaterReadTime.text = "read " +
                (if (hr.ageMs >= 0) ageText(hr.ageMs) + " ago"
                else "age unknown") +
                " · " + hr.src
            val running = hr.state.startsWith("heating")
            val turningOff = hr.state.startsWith("turning off")
            val fault = hr.state.startsWith("error")
            heaterHeroSub.text = when {
                fault -> hr.state.replaceFirstChar { it.uppercase() }
                turningOff -> "Heater turning off"
                running && hr.mode == "level" && hr.setpoint in 1..10 ->
                    "Heater running · Level ${hr.setpoint}"
                running && hr.mode == "temperature" ->
                    "Heater running · Automatic"
                running -> "Heater running"
                else -> "Heater off"
            }
            bannerState.text = dotSpanned(
                when {
                    fault -> "FAULT " +
                        (Regex("E\\d+").find(hr.state)?.value ?: "")
                    turningOff -> "TURNING OFF"
                    running -> "HEATER ON"
                    else -> "HEATER OFF"
                },
                hr.ageMs >= 0 && hr.ageMs <= 240_000
            )
            bannerState.setTextColor(
                when {
                    fault -> pal.alert
                    running -> pal.accent
                    else -> pal.textSecondary
                }
            )
            bannerCard.background = roundRect(
                if (running) pal.bannerOnBg else pal.surface, 14
            )
            bannerCase.text =
                (if (!hr.caseF.isNaN())
                    "case %.0f °F".format(hr.caseF) else "") +
                    (if (!hr.supplyV.isNaN())
                        "\nsupply %.1f V".format(hr.supplyV) else "")
            if (::heaterSteps.isInitialized) {
                heaterSteps.level =
                    if (running && hr.setpoint in 1..10)
                        hr.setpoint else 0
                heaterSteps.fillColor = when {
                    fault -> pal.alert
                    running -> pal.accent
                    else -> pal.textSecondary
                }
                heaterSteps.invalidate()
            }
            // The power button's face is the state; its tap
            // asks for the opposite. While a command is in
            // flight (v3.57) the face is the sending state
            // and the button is disabled — the state face
            // returns when the result lands.
            when {
                cmdInFlight -> {
                    heaterPowerBtn.text = "Sending…"
                    heaterPowerBtn.isEnabled = false
                    heaterPowerBtn.background = btnFace(pal.raised)
                    heaterPowerBtn.setTextColor(pal.textSecondary)
                }
                fault -> {
                    heaterPowerBtn.text = "FAULT — SEE ABOVE"
                    heaterPowerBtn.isEnabled = false
                    heaterPowerBtn.background = btnFace(pal.raised)
                    heaterPowerBtn.setTextColor(pal.alert)
                }
                turningOff -> {
                    heaterPowerBtn.text = "TURNING OFF"
                    heaterPowerBtn.isEnabled = false
                    heaterPowerBtn.background = btnFace(pal.raised)
                    heaterPowerBtn.setTextColor(pal.textSecondary)
                }
                running -> {
                    heaterPowerBtn.text = "HEATER ON"
                    heaterPowerBtn.isEnabled = true
                    heaterPowerBtn.background = btnFace(pal.accent)
                    heaterPowerBtn.setTextColor(pal.onAccent)
                }
                else -> {
                    heaterPowerBtn.text = "HEATER OFF"
                    heaterPowerBtn.isEnabled = true
                    heaterPowerBtn.background = btnFace(pal.raised)
                    heaterPowerBtn.setTextColor(pal.textPrimary)
                }
            }
            // The level display is the heater's own read
            // (v3.48): the setpoint figure itself, refreshed
            // every cycle — the only level figure on the
            // screen, so it cannot disagree with the status
            // text the way the old "Set to" selector did
            // (it sat on a stale 5 over a setpoint 3).
            if (::heaterLevelLabel.isInitialized) {
                // The figure is the confirmed read, always
                // (v3.57): while a command is in flight it
                // keeps the standing value and carries the
                // sending marker; it changes only when a
                // read-back brings the new value.
                heaterLevelLabel.text =
                    if (hr.mode == "level" && hr.setpoint in 1..10) {
                        "Level ${hr.setpoint}" +
                            if (cmdInFlight) " · Sending…" else ""
                    } else {
                        "Level —"
                    }
            }
            // The tappable steps fill to the same
            // confirmed read the figure states (v3.67) —
            // one level, two renderings, never a step lit
            // that the read has not confirmed.
            if (::heaterLevelControl.isInitialized) {
                heaterLevelControl.level =
                    if (hr.mode == "level" && hr.setpoint in 1..10) {
                        hr.setpoint
                    } else {
                        0
                    }
                heaterLevelControl.fillColor = when {
                    fault -> pal.alert
                    running -> pal.accent
                    else -> pal.textSecondary
                }
                heaterLevelControl.invalidate()
            }
        }
        // Blocks.
        if (truthF.isNaN()) {
            blkTruthV.text = "—"
            blkTruthS.text = "NO READING YET"
            blkTruthS.setTextColor(pal.textSecondary)
        } else {
            blkTruthV.text = "%.0f °F".format(truthF)
            blkTruthS.text = "TRUTH" +
                (if (truthT > 0) " · read " + timeOfDay(truthT) else "")
            blkTruthS.setTextColor(pal.info)
        }
        if (hr == null || hr.unitCabinF.isNaN()) {
            blkUnitV.text = "—"
            blkUnitS.text = "NO READ YET"
            blkUnitS.setTextColor(pal.textSecondary)
        } else {
            blkUnitV.text = "%.0f °F".format(hr.unitCabinF)
            blkUnitS.text = "NOT CABIN AIR"
            blkUnitS.setTextColor(pal.textSecondary)
        }
        val ibcE = latest.optJSONObject(Config.outdoorMac())
        if (ibcE == null && store.feedIbcMs() > 0 &&
            !store.feedIbcF().isNaN()
        ) {
            // House-feed fallback (v3.42), as on the
            // Sensor face.
            val fm = store.feedIbcMs()
            blkIbcHV.text = "%.0f °F".format(store.feedIbcF())
            blkIbcHS.text = "OUTSIDE · HOUSE FEED · read " + timeOfDay(fm)
            blkIbcHS.setTextColor(pal.info)
        } else if (ibcE == null) {
            blkIbcHV.text = "—"
            blkIbcHS.text = "NO READING YET"
            blkIbcHS.setTextColor(pal.textSecondary)
        } else {
            val f = ibcE.optDouble("temp_f", Double.NaN)
            val t = ibcE.optLong("t", 0)
            blkIbcHV.text = if (f.isNaN()) "—" else "%.0f °F".format(f)
            blkIbcHS.text = "OUTSIDE" +
                (if (t > 0) " · read " + timeOfDay(t) else "")
            blkIbcHS.setTextColor(pal.info)
        }
        // The TARGET block (v3.68): the one shared parse
        // gives the target in force and its derived band;
        // the block shows the target as the figure and the
        // band standing as the status line.
        val pvBand = policyView()
        if (::bandLabel.isInitialized) {
            bandLabel.setCompoundDrawablesWithIntrinsicBounds(
                if (pvBand != null) modeIconRes(pvBand.mode) else 0,
                0, 0, 0
            )
        }
        if (pvBand == null) {
            blkBandV.text = "—"
            blkBandS.text = "NO POLICY YET"
            blkBandS.setTextColor(pal.textSecondary)
        } else {
            blkBandV.text = "${pvBand.target} °F"
            val bandWord = when {
                truthF.isNaN() -> "SET"
                truthF < pvBand.effLo -> "BELOW BAND"
                truthF > pvBand.effHi -> "ABOVE BAND"
                else -> "IN BAND"
            }
            blkBandS.text = "$bandWord · " +
                "BAND ${pvBand.effLo.toInt()}–${pvBand.effHi.toInt()}" +
                (if (pvBand.mode == "night") " · NIGHT" else " · DAY")
            blkBandS.setTextColor(
                when (bandWord) {
                    "IN BAND" -> pal.ok
                    "SET" -> pal.textSecondary
                    else -> pal.warn
                }
            )
        }
        // Range evidence: the phone's own read line only
        // when the faces above did not already use it, and
        // the beacon's last-heard age.
        val own = StringBuilder()
        val gattJson = store.heaterGattLatest()
        val gattMs = store.heaterGattLatestMs()
        if (gattJson != null && gattMs > 0 &&
            nowMs - gattMs <= 600_000L &&
            (hr == null || hr.src != "this phone")
        ) {
            // Freshness gate added v3.50: this line exists
            // as range evidence (a recent direct read the
            // faces did not use). At 13 hours old it was
            // not evidence, it was a second, contradictory
            // setpoint printed under the current one —
            // the screen that made the tab look dead.
            try {
                val o = org.json.JSONObject(gattJson)
                own.append(
                    String.format(
                        "This phone's own read (%s ago): %s, mode %s, " +
                            "setpoint %s, case %.0f °F\n",
                        ageText(nowMs - gattMs),
                        o.optString("state", "?"),
                        o.optString("mode", "?"),
                        o.optString("setpoint", "?"),
                        o.optDouble("case_temp_f", Double.NaN)
                    )
                )
            } catch (e: Exception) {
                // Unreadable saved read; the line stays empty.
            }
        }
        val advMs = store.heaterLastMs()
        own.append(
            if (advMs > 0) {
                "Heater beacon last heard on this phone " +
                    ageText(nowMs - advMs) + " ago."
            } else {
                "Heater beacon not heard on this phone yet."
            }
        )
        heaterOwnText.text = own.toString()
        // The Resume button stands exactly while the
        // brain stands suspended (v3.61).
        if (::resumeAutoBtn.isInitialized) {
            resumeAutoBtn.visibility =
                if (store.brainSuspended()) View.VISIBLE
                else View.GONE
        }
        val cmdResult = store.heaterCmdResult()
        val cmdMs = store.heaterCmdResultMs()
        heaterCmdText.text = if (cmdStaleNote) {
            // The sending state expired without a result
            // (v3.57): the command is still queued and
            // nothing has been sent — say exactly that.
            "Still queued: this phone's heater control has " +
                "not picked the command up yet. It will run " +
                "when the control service is awake; nothing " +
                "has been sent yet."
        } else if (cmdResult != null && cmdMs > 0 &&
            nowMs - cmdMs <= 1_800_000L
        ) {
            // The last-command line expires after 30
            // minutes (v3.50): a result from 13 hours ago
            // presented as the controls' current state
            // was half the "the tab does nothing" screen.
            "Last command: $cmdResult" +
                " (" + ageText(nowMs - cmdMs) + " ago)"
        } else if (cmdResult != null) {
            "No recent command from this phone."
        } else {
            "No heater command sent from this phone yet."
        }
        // Battery standing (v3.51): read fresh every
        // refresh — the setting can change while the tab
        // sits open, and the face must follow it.
        val pm = getSystemService(
            android.os.PowerManager::class.java
        )
        val unrestricted = try {
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (e: Exception) {
            false
        }
        if (unrestricted) {
            heaterBattText.text =
                "Background battery: Unrestricted."
            heaterBattBtn.visibility = View.GONE
        } else {
            heaterBattText.text =
                "Background battery: Optimized — set it to " +
                    "Unrestricted or auto control sleeps with " +
                    "the phone."
            heaterBattBtn.visibility = View.VISIBLE
        }
        if (!heaterEditorFilled) fillHeaterEditor()
        updateHeaterPolicyStatus()
        fetchHeaterState()
    }

    /** The one-tap road to the battery exemption
     *  (v3.51): ask the system for it directly; if that
     *  road is closed on this build of Android, land on
     *  the optimization list; if that fails too, the
     *  app's own settings page. */
    private fun openBatteryOptimization() {
        val roads = listOf(
            android.content.Intent(
                android.provider.Settings
                    .ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:$packageName")
            ),
            android.content.Intent(
                android.provider.Settings
                    .ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
            ),
            android.content.Intent(
                android.provider.Settings
                    .ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:$packageName")
            )
        )
        for (road in roads) {
            try {
                startActivity(road)
                return
            } catch (e: Exception) {
                // Try the next road.
            }
        }
    }

    private fun queueHeaterCmd(action: String, value: Int?) {
        val now = System.currentTimeMillis()
        val advAge = now - store.heaterLastMs()
        val gattAge = now - store.heaterGattLatestMs()
        val inRange = (store.heaterLastMs() > 0 && advAge < 120_000L) ||
            (store.heaterGattLatestMs() > 0 && gattAge < 180_000L)
        if (!inRange) {
            heaterCmdText.text =
                "The heater has not been heard on this phone in " +
                    "the last two minutes, so this phone is " +
                    "probably out of range. Nothing was sent."
            return
        }
        val row = org.json.JSONObject()
        row.put("action", action)
        if (value != null) row.put("value", value)
        row.put("ts", now)
        store.setHeaterCmdPending(row.toString())
        // The sending state starts at the tap (v3.57), not
        // at the next refresh: controls disabled and the
        // marker up before the finger lifts.
        heaterCmdInFlightSince = now
        if (::heaterLevelControl.isInitialized) {
            heaterLevelControl.isEnabled = false
        }
        if (::heaterPowerBtn.isInitialized) {
            heaterPowerBtn.text = "Sending…"
            heaterPowerBtn.isEnabled = false
        }
        if (::heaterLevelLabel.isInitialized &&
            heaterLevelLabel.text.startsWith("Level ")
            && !heaterLevelLabel.text.contains("Sending")
        ) {
            heaterLevelLabel.text =
                heaterLevelLabel.text.toString() + " · Sending…"
        }
        heaterCmdText.text =
            "Command queued. This phone's heater control runs " +
                "it within the minute and confirms it from the " +
                "heater itself."
    }

    private fun ageText(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return when {
            s < 90 -> "$s s"
            s < 5400 -> "${s / 60} min"
            else -> "${s / 3600} h"
        }
    }

    private data class PolicyView(
        val dayTarget: Int, val nightTarget: Int,
        val mode: String, val target: Int,
        val effLo: Double, val effHi: Double,
        val loopOn: Boolean, val override: Int?,
        // The master designation (v3.75): the seat fact
        // naming the primary brain, or null when no
        // designation has been set.
        val masterHolder: String? = null
    )

    // The ONE parse of the policy for display (v3.65's
    // law, v3.68's model): the editor's seeding and the
    // target line both read through here. The policy is
    // two targets; the mode is this phone's own clock on
    // the fixed hours (day 06:00–20:00, night 20:00–
    // 06:00); the band in force is the active target ±2,
    // derived. A queued save (this phone's own newest
    // statement) outranks the downloaded seat. A seat
    // from before the target schema speaks bands: its
    // targets are the band midpoints.
    private fun policyView(): PolicyView? {
        val raw = store.policyPending() ?: store.policyCurrent()
            ?: return null
        return try {
            val o = org.json.JSONObject(raw)
            fun mid(loKey: String, hiKey: String,
                    aLo: String, aHi: String, def: Int): Int {
                val lo = when {
                    o.has(loKey) -> o.optDouble(loKey, Double.NaN)
                    o.has(aLo) -> o.optDouble(aLo, Double.NaN)
                    else -> Double.NaN
                }
                val hi = when {
                    o.has(hiKey) -> o.optDouble(hiKey, Double.NaN)
                    o.has(aHi) -> o.optDouble(aHi, Double.NaN)
                    else -> Double.NaN
                }
                return if (!lo.isNaN() && !hi.isNaN() && hi > lo)
                    Math.round((lo + hi) / 2.0).toInt() else def
            }
            val dayT = if (o.has("day_target_f"))
                Math.round(o.optDouble("day_target_f", Config.policyDayDefault().toDouble())).toInt()
            else mid("day_band_low_f", "day_band_high_f",
                "band_low_f", "band_high_f", 71)
            val nightT = if (o.has("night_target_f"))
                Math.round(o.optDouble("night_target_f", Config.policyNightDefault().toDouble())).toInt()
            else mid("night_band_low_f", "night_band_high_f",
                "", "", 68)
            val h = java.time.LocalTime.now().hour
            val mode = if (h in 6 until 20) "day" else "night"
            val target = if (mode == "day") dayT else nightT
            PolicyView(
                dayTarget = dayT, nightTarget = nightT,
                mode = mode, target = target,
                effLo = target - 2.0, effHi = target + 2.0,
                loopOn = o.optBoolean("loop_on", true),
                override = if (o.isNull("override_level")) null
                    else o.optInt("override_level"),
                masterHolder =
                    if (o.isNull("master_holder")) null
                    else o.optString("master_holder", "")
                        .ifEmpty { null }
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun fillHeaterEditor() {
        heaterEditorFilled = true
        // Target seeding (v3.68) through the one shared
        // parse: the steppers take the standing targets.
        val pv = policyView()
        edDayTarget = pv?.dayTarget ?: Config.policyDayDefault()
        edNightTarget = pv?.nightTarget ?: Config.policyNightDefault()
        if (::dayTargetValue.isInitialized) {
            dayTargetValue.text = "$edDayTarget °F"
            nightTargetValue.text = "$edNightTarget °F"
        }
        overrideInput.setText(pv?.override?.toString() ?: "")
    }

    private fun updateHeaterPolicyStatus() {
        // The policy editor carries the same round-trip
        // honesty as the heater controls (v3.57): while a
        // saved policy waits to upload, the status says
        // Saving… and the inputs hold — the values in force
        // are the uploaded ones, and the fields re-open
        // when the upload lands.
        // Day/night mode (v3.64), composed through the
        // one shared parse (v3.65): the same policy state
        // the checkboxes show, refreshed here after every
        // save and on every feed refresh, so the line and
        // the controls can never tell different stories.
        if (::policyModeText.isInitialized) {
            val pv = policyView()
            // One short line (Ticket 896's discipline):
            // the target in force, its derived band, and
            // when the other target takes over.
            val modeLine = if (pv == null) "" else
                if (pv.mode == "day")
                    "Now: day target ${pv.dayTarget}° · band " +
                        "${pv.effLo.toInt()}–${pv.effHi.toInt()} · " +
                        "night ${pv.nightTarget}° from 8 PM"
                else
                    "Now: night target ${pv.nightTarget}° · band " +
                        "${pv.effLo.toInt()}–${pv.effHi.toInt()} · " +
                        "day ${pv.dayTarget}° from 6 AM"
            policyModeText.text = modeLine
            policyModeText.visibility =
                if (modeLine.isEmpty()) View.GONE else View.VISIBLE
            policyModeText.compoundDrawablePadding = dp(6)
            policyModeText.setCompoundDrawablesWithIntrinsicBounds(
                if (pv != null) modeIconRes(pv.mode) else 0,
                0, 0, 0
            )
        }
        val pending = store.policyPending() != null
        heaterPolicyStatus.text = when {
            pending -> "Saving… waiting to upload."
            store.policyCurrent() != null -> ""
            else -> "No policy saved from this phone yet."
        }
        if (::dayTargetValue.isInitialized) {
            overrideInput.isEnabled = !pending
            overrideSetBtn.isEnabled = !pending
            policySaveBtn.isEnabled = !pending
        }
        refreshMasterCard()
    }

    /** Normalizes a sensor address entry to the colon form the
     *  matcher sees (AA:BB:CC:DD:EE:FF, uppercase). Accepts the
     *  colon form as typed and VictronConnect's display form
     *  (twelve hex characters, no colons) — taken in the SAME
     *  byte order as entered: the 2026-12-21 16:32 live capture
     *  settled it, the phone's own Bluetooth tab heard the cabin
     *  sensor at 00:00:00:00:00:21, the exact order VictronConnect
     *  displays. (An earlier build reversed the display form on a
     *  house convention this capture disproved; the matcher still
     *  hedges on the reversal, and the seating self-heals to the
     *  radio-proven address on the first match.) Returns null
     *  when the entry is not an address at all. */
    private fun normalizeMacInput(raw: String): String? {
        val clean = raw.replace(":", "").replace(" ", "").trim()
        if (!clean.matches(Regex("^[0-9A-Fa-f]{12}$"))) return null
        val bytes = (0 until 6).map { clean.substring(it * 2, it * 2 + 2) }
        return bytes.joinToString(":").uppercase()
    }

    /** The cabin save (fixed v3.18 after the user's on-site defect):
     *  the first build's form accepted only the colon form, so the
     *  VictronConnect display form the user pasted was rejected — and
     *  the rejection message was immediately overwritten by the
     *  Settings refresh, leaving the status line reading "not set"
     *  with no reason. Now: both address forms are accepted, the
     *  display form is converted to radio order, and the result —
     *  success or failure, with the reason — is written to the
     *  dedicated save line the refresh never touches. */
    private fun saveCabinSensor(macField: EditText, keyField: EditText) {
        val mac = normalizeMacInput(macField.text.toString())
        if (mac == null) {
            cabinSaveStatus.text =
                "That address does not parse. Paste the address from " +
                "VictronConnect (12 hex characters) or type it as " +
                "AA:BB:CC:DD:EE:FF."
            return
        }
        val keyText = keyField.text.toString().trim()
        if (keyText.isNotEmpty() && VictronDecoder.hexToBytes(keyText) == null) {
            cabinSaveStatus.text =
                "That key is not 32 hex characters; nothing was saved. " +
                "Fix the key, or clear it to log raw until it is seated."
            return
        }
        store.setCabinMac(mac)
        if (keyText.isNotEmpty()) store.setCabinKeyHex(keyText)
        macField.setText("")
        keyField.setText("")
        cabinSaveStatus.text =
            "Saved. This phone now listens for $mac" +
            if (keyText.isNotEmpty()) ", key seated." else " (no key yet: raw logging)."
        if (current == "settings") refreshSettings()
    }

    /** The one policy-row writer (v3.68): every save —
     *  the targets save and the override set — writes the
     *  WHOLE row in the target format, so no save can
     *  clobber the other half of the policy (the defect
     *  behind Ticket 895's night-band loss was a partial
     *  legacy row). The derived band fields ride along
     *  for readers from before the target schema,
     *  including the the desktop logger loop's seated file. */
    private fun writePolicyRow(
        dayT: Int, nightT: Int, override: Int?
    ) = writePolicyRowFull(dayT, nightT, override, null)

    /** The whole-row policy writer (v3.68's law: every
     *  save writes the whole row in the current format).
     *  The master designation (v3.75) rides the row:
     *  a null master arg carries the standing
     *  designation forward untouched — a target save
     *  must never silently drop it (the partial-write
     *  clobber law); a non-null master arg IS the
     *  switch, an explicit act that stamps holder,
     *  time, and who set it. */
    private fun writePolicyRowFull(
        dayT: Int, nightT: Int, override: Int?,
        master: String?
    ) {
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
        val row = org.json.JSONObject()
        row.put("kind", "heater-policy")
        row.put("ts", LocalDateTime.now().format(fmt))
        row.put("day_target_f", dayT.toDouble())
        row.put("night_target_f", nightT.toDouble())
        row.put("day_band_low_f", (dayT - 2).toDouble())
        row.put("day_band_high_f", (dayT + 2).toDouble())
        row.put("night_band_low_f", (nightT - 2).toDouble())
        row.put("night_band_high_f", (nightT + 2).toDouble())
        row.put("day_active", true)
        row.put("night_active", true)
        val h = java.time.LocalTime.now().hour
        val eff = if (h in 6 until 20) dayT else nightT
        row.put("band_low_f", (eff - 2).toDouble())
        row.put("band_high_f", (eff + 2).toDouble())
        row.put("loop_on", true)
        row.put("override_level",
            override ?: org.json.JSONObject.NULL)
        row.put("src", "android-app")
        // The designation block: the switch stamps it
        // fresh; any other save carries it forward from
        // the standing row (pending first, then the
        // seat), or omits it when none has been set.
        if (master != null) {
            row.put("master_holder", master)
            row.put("master_ts",
                System.currentTimeMillis() / 1000.0)
            row.put("master_set_by", "phone:" + store.phoneId())
        } else {
            val raw = store.policyPending()
                ?: store.policyCurrent()
            if (raw != null) {
                try {
                    val o = org.json.JSONObject(raw)
                    if (!o.isNull("master_holder")) {
                        row.put("master_holder",
                            o.optString("master_holder"))
                        row.put("master_ts",
                            o.optDouble("master_ts", 0.0))
                        row.put("master_set_by",
                            o.optString("master_set_by", ""))
                    }
                } catch (e: Exception) {
                    // No standing designation to carry.
                }
            }
        }
        store.savePolicyPending(row.toString())
        updateHeaterPolicyStatus()
        Thread {
            val ok = Uploader.uploadPolicy(store)
            runOnUiThread {
                if (current == "heater") updateHeaterPolicyStatus()
                if (!ok) heaterPolicyStatus.text =
                    "Saved on this phone; upload will retry " +
                    "with the next reading batch."
            }
        }.start()
    }

    /** The switch itself (v3.75): designate holder as
     *  the master brain, keeping the standing targets
     *  and override. Eligibility is gated by the card
     *  that calls this — a switch never lands on a
     *  brain the board does not show as running and
     *  control-eligible. */
    private fun writeMaster(holder: String) {
        val pv = policyView()
        writePolicyRowFull(
            pv?.dayTarget ?: edDayTarget,
            pv?.nightTarget ?: edNightTarget,
            pv?.override, holder
        )
        refreshMasterCard()
    }

    private fun saveHeaterPolicy() {
        // Targets save (v3.68): the steppers' state, with
        // the standing override carried whole.
        val pv = policyView()
        writePolicyRow(edDayTarget, edNightTarget, pv?.override)
    }

    private fun saveHeaterOverride() {
        // The override set (v3.68): the standing targets
        // carried whole, only the override changes.
        val ovText = overrideInput.text.toString().trim()
        val override = if (ovText.isEmpty()) null
            else ovText.toIntOrNull()
        if (ovText.isNotEmpty() &&
            (override == null || override !in 1..10)
        ) {
            heaterPolicyStatus.text =
                "Override must be blank or a level 1-10."
            return
        }
        val pv = policyView()
        writePolicyRow(
            pv?.dayTarget ?: edDayTarget,
            pv?.nightTarget ?: edNightTarget,
            override
        )
    }

    /** Reads dash.heater from the dashboard's live.json (the
     *  poller's minutely state, pushed to the server). */
    /** Parse a feed timestamp (local ISO, no offset) to
     *  epoch milliseconds; -1 when it will not parse. */
    private fun isoMs(s: String?): Long {
        if (s.isNullOrEmpty()) return -1L
        return try {
            java.text.SimpleDateFormat(
                "yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US
            ).parse(s)?.time ?: -1L
        } catch (e: Exception) {
            -1L
        }
    }

    private fun fetchHeaterState() {
        if (heaterFetching) return
        heaterFetching = true
        Thread {
            try {
                val conn = java.net.URL(
                    Config.feedUrl()
                ).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 10000
                conn.readTimeout = 10000
                val body = conn.inputStream.bufferedReader().readText()
                val dash = org.json.JSONObject(body).optJSONObject("dash")
                feedBrains = dash?.optJSONObject("brains")
                val heater = dash?.optJSONObject("heater")
                if (heater == null) {
                    feedHeaterFailed = true
                } else {
                    feedState = heater.optString("state", "")
                    feedMode = heater.optString("mode", "")
                    feedSetpoint = heater.optInt("setpoint", -1)
                    feedCaseF = heater.optDouble("case_temp_f", Double.NaN)
                    // The feed carries the unit's own sensor
                    // as unit_temp_f and the TP357S truth as
                    // cabin_temp_f (v3.44 fix: this field
                    // read cabin_temp_f, which put the cabin
                    // truth on the "at the unit" line).
                    feedUnitCabinF = heater.optDouble("unit_temp_f", Double.NaN)
                    feedSupplyV = heater.optDouble("supply_v", Double.NaN)
                    feedAgeS = heater.optLong("age_s", -1)
                    feedHeaterOk = true
                    feedHeaterFailed = false
                    // Cabin air rides the heater block
                    // (v3.42): the feed's cabin_temp_f is
                    // the TP357S truth read; seat it with
                    // its own read time for the Sensor
                    // face's fallback.
                    val caf = heater.optDouble(
                        "cabin_temp_f", Double.NaN
                    )
                    if (!caf.isNaN()) {
                        var ms = isoMs(heater.optString("cabin_temp_ts"))
                        if (ms < 0 && feedAgeS >= 0) {
                            ms = System.currentTimeMillis() - feedAgeS * 1000
                        }
                        if (ms > 0) store.setFeedCabinAir(caf, ms)
                    }
                }
                // Second bank bank (v3.42): seat for the
                // Sensor face's fallback.
                val cab = dash?.optJSONObject("cabin")
                if (cab != null) {
                    val v = cab.optDouble("volts", Double.NaN)
                    if (!v.isNaN()) {
                        var ms = isoMs(cab.optString("ts"))
                        val age = cab.optLong("age_s", -1)
                        if (ms < 0 && age >= 0) {
                            ms = System.currentTimeMillis() - age * 1000
                        }
                        if (ms > 0) store.setFeedCabinBank(
                            v, cab.optDouble("temp_f", Double.NaN), ms
                        )
                    }
                }
                // TempPro feed block (v3.42), when the
                // feed carries it: {"ibc": {temp_f, ts}}.
                val tp = dash?.optJSONObject("temppro")
                val ibc = tp?.optJSONObject("ibc")
                if (ibc != null) {
                    val f = ibc.optDouble("temp_f", Double.NaN)
                    val ms = isoMs(ibc.optString("ts"))
                    if (!f.isNaN() && ms > 0) store.setFeedIbc(f, ms)
                }
                // The live policy (v3.42): seat the row,
                // and when it is the newest policy this
                // phone knows and no local edit is waiting
                // to upload, seat it as the current policy
                // too — the band block, the editor, and
                // the phone brain then all run the band
                // the loop is actually running, not this
                // phone's last post or the built-in
                // default. The DEFAULT label now means no
                // live band has ever been received.
                val pol = dash?.optJSONObject("policy")
                if (pol != null &&
                    pol.has("band_low_f") && pol.has("band_high_f")
                ) {
                    val pms = isoMs(pol.optString("ts"))
                    store.setFeedPolicy(pol.toString(), pms)
                    if (store.policyPending() == null) {
                        val curMs = isoMs(
                            try {
                                org.json.JSONObject(
                                    store.policyCurrent() ?: "{}"
                                ).optString("ts")
                            } catch (e: Exception) {
                                null
                            }
                        )
                        if (pms > curMs) {
                            store.savePolicyCurrent(pol.toString())
                        }
                    }
                }
            } catch (e: Exception) {
                feedHeaterFailed = true
            }
            runOnUiThread {
                heaterFetching = false
                if (current == "heater") refreshMasterCard()
            }
        }.start()
    }

    private fun buildTraffic(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(backToSettingsButton())
        victronOnly = CheckBox(this).apply { text = "Victron gear only" }
        col.addView(victronOnly)
        col.addView(infoBox(
            "Every advertiser this phone hears while this screen is " +
                "open. Tap a device for its full history."
        ))
        trafficList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(trafficList)
        return col
    }

    /** The Tracker tab (v3.29, the user's order): a live list of
     *  every advertiser the always-on scan hears, strongest
     *  first, with tonight's mystery signal pinned at the top
     *  whenever it is heard. Tap any row to hunt it. */
    private fun buildTracker(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(backToSettingsButton())
        col.addView(infoBox(
            "Every Bluetooth advertiser this phone hears right " +
                "now, strongest signal first, fed by the same " +
                "always-on scan the rest of the app runs on. " +
                "Tap one to hunt it: the number is its signal " +
                "strength, and the closer you get the higher " +
                "(less negative) it climbs. Very close is about " +
                "-55 or better, same room to about -70, a few " +
                "metres to about -85, and past that is the edge " +
                "of range. Walls and metal pull the number down, " +
                "so walk a slow circle and watch the trend, not " +
                "one reading. Sightings are also sent to the " +
                "house store — a first sighting as it happens, " +
                "a refresh every ten minutes while a device " +
                "stays in range, and a fresh sighting when one " +
                "leaves and returns — so both phones build one " +
                "shared picture of what is broadcasting around " +
                "the homestead. The counts live on Inner " +
                "workings. This list reads the phone's own " +
                "sightings store, which the phone keeps on " +
                "itself and syncs with the house store in New " +
                "York on the same cadence: rows from the other " +
                "phone arrive through that sync and show their " +
                "source beside them, and everything here is " +
                "readable with no network at all."
        ))
        trackerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(trackerList)
        return col
    }

    /** The hunting screen for one tracked device: one big live
     *  number, its trend, and a plain near/far band. */
    private fun buildTracking(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Button(this).apply {
            text = "Back to the list"
            setOnClickListener { show("tracker") }
        })
        trackingName = TextView(this).apply {
            textSize = 15f
            setPadding(0, 10, 0, 0)
        }
        col.addView(trackingName)
        trackingRssi = TextView(this).apply {
            textSize = 72f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 16, 0, 0)
        }
        col.addView(trackingRssi)
        trackingBand = TextView(this).apply {
            textSize = 24f
            gravity = Gravity.CENTER_HORIZONTAL
        }
        col.addView(trackingBand)
        trackingTrend = TextView(this).apply {
            textSize = 17f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 10, 0, 0)
        }
        col.addView(trackingTrend)
        trackingAge = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 6, 0, 0)
        }
        col.addView(trackingAge)
        return col
    }

    private fun buildInner(): View {
        // Under Settings since v3.58 (the user's order): the
        // screen opens with the folded screens' back
        // button, like Sensors, Bluetooth and Tracker.
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        col.addView(backToSettingsButton())
        innerText = TextView(this).apply { textSize = 13f }
        col.addView(innerText)
        return col
    }

    private fun buildSettings(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Face switch (v3.37, the design's Settings seat):
        // Cabin (navy, default) or Daylight (warm paper),
        // two 56dp buttons; the choice persists and the
        // activity rebuilds on it. Tagged so the legacy
        // tree walk leaves its styling alone.
        val faceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            tag = "d37"
        }
        val curFace = store.face()
        for ((id, label) in listOf("cabin" to "Face: Cabin", "daylight" to "Face: Daylight")) {
            val b = Button(this).apply {
                text = label
                textSize = 17f
                isAllCaps = false
                tag = "d37"
                layoutParams = LinearLayout.LayoutParams(
                    0, dp(56), 1f
                ).apply { if (id == "daylight") leftMargin = dp(12) }
                if (id == curFace) {
                    background = roundRect(pal.raised, 10)
                    setTextColor(pal.textPrimary)
                    typeface = Typeface.create(
                        "sans-serif-medium", Typeface.BOLD
                    )
                } else {
                    background = roundRect(pal.surface, 10)
                    setTextColor(pal.textSecondary)
                }
                setOnClickListener {
                    if (store.face() != id) {
                        store.setFace(id)
                        recreate()
                    }
                }
            }
            faceRow.addView(b)
        }
        col.addView(faceRow)
        // The version, plainly (the user, 2026-12-28: he needs
        // to be able to SEE the version number in Settings).
        // It stands as its own line at reading size, in the
        // update block directly above Check for updates, so
        // the version and its update control live together.
        // The layout arithmetic that shared this line since
        // v3.8 moves below the update block as its own small
        // diagnostic line — the version is no longer buried
        // inside it.
        col.addView(TextView(this).apply {
            val info = packageManager.getPackageInfo(packageName, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
                else @Suppress("DEPRECATION") info.versionCode.toLong()
            text = "Version ${info.versionName} (build $code)"
            textSize = 16f
            setTextColor(pal.textPrimary)
            setPadding(0, dp(12), 0, dp(2))
        })
        // App update (v3.68): the check and the install
        // both live here. The app downloads the build
        // itself and verifies it against the published
        // hash before the system installer ever opens.
        updateStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(pal.textSecondary)
            setPadding(0, dp(10), 0, 0)
            val avail = Updater.availableName(this@MainActivity)
            text = if (avail != null)
                "Version $avail is available."
            else ""
        }
        col.addView(updateStatus)
        col.addView(Button(this).apply {
            text = "Check for updates"
            textSize = 17f
            isAllCaps = false
            tag = "d37"
            setTextColor(pal.textPrimary)
            background = roundRect(pal.surface, 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            ).apply { bottomMargin = dp(10) }
            setOnClickListener {
                updateStatus.text = "Checking…"
                Updater.check(this@MainActivity) { r ->
                    runOnUiThread {
                        when (r) {
                            is Updater.Check.UpToDate -> {
                                pendingUpdate = null
                                updateNowBtn.visibility = View.GONE
                                updateStatus.text =
                                    "This is the latest build."
                            }
                            is Updater.Check.Available -> {
                                pendingUpdate = r.man
                                updateNowBtn.text =
                                    "Update to ${r.man.versionName}"
                                updateNowBtn.visibility = View.VISIBLE
                                updateStatus.text =
                                    "Version ${r.man.versionName} " +
                                        "is available."
                            }
                            is Updater.Check.Failed ->
                                updateStatus.text =
                                    "The check failed: ${r.why}."
                        }
                    }
                }
            }
        })
        updateNowBtn = Button(this).apply {
            text = "Update"
            textSize = 17f
            isAllCaps = false
            tag = "d37"
            setTextColor(pal.textPrimary)
            background = roundRect(pal.surface, 10)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
            ).apply { bottomMargin = dp(10) }
            visibility = View.GONE
            setOnClickListener {
                val man = pendingUpdate ?: return@setOnClickListener
                Updater.downloadAndInstall(
                    this@MainActivity, man
                ) { line -> updateStatus.text = line }
            }
        }
        col.addView(updateNowBtn)
        col.addView(TextView(this).apply {
            // The layout diagnostic (the desk's, since
            // v3.8), demoted out of the version line in
            // v3.70: small, secondary, its own line.
            text = "Layout: $layoutSummary"
            textSize = 12f
            setTextColor(pal.textSecondary)
            setPadding(0, dp(2), 0, dp(8))
        })
        // Your own server (v3.81, the user's
        // public-boundary ruling 2026-12-30): the
        // app is complete on this device alone. A
        // server is an optional extra YOU designate —
        // during setup you choose this device or your
        // own server, and the configuration document
        // names it (uploads, the live feed, remote
        // configuration, the update seat). Nobody
        // else's server is ever pointed at by
        // default. The setup guide ships with the
        // source (docs/your-server.md).
        col.addView(labelTv("SERVER (OPTIONAL)"))
        col.addView(bodyTv(14f).apply {
            text = "This app runs fully on this " +
                "device — heater control, sensing, " +
                "and history need no server at all. " +
                "If you run your own server, you can " +
                "designate it during setup: the " +
                "configuration document names your " +
                "server for reading uploads, the " +
                "live feed, remote configuration, " +
                "and app updates. Nothing is sent " +
                "anywhere until you designate one."
            setPadding(0, dp(4), 0, dp(10))
        })
        // Folded screens (v3.46, the user's order): Sensors,
        // Bluetooth and Tracker live under Settings now —
        // full-width entries that open the same screens the
        // tab strip used to carry. Inner joins them in
        // v3.58 (the user's order, 2026-12-25).
        for ((id, label) in listOf(
            "sensors" to "Sensors", "traffic" to "Bluetooth",
            "tracker" to "Tracker", "inner" to "Inner"
        )) {
            col.addView(Button(this).apply {
                text = label
                textSize = 17f
                isAllCaps = false
                tag = "d37"
                setTextColor(pal.textPrimary)
                background = roundRect(pal.surface, 10)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(56)
                ).apply { bottomMargin = dp(10) }
                setOnClickListener { show(id) }
            })
        }
        col.addView(TextView(this).apply { text = "Advertisement key" })
        col.addView(infoBox(
            "32 hex characters. The key stays on this phone; once " +
                "saved it is never shown back."
        ))
        val keyField = EditText(this).apply {
            hint = "Paste the key here"
            setSingleLine(true)
        }
        col.addView(keyField)
        settingsStatus = TextView(this).apply { textSize = 13f }
        col.addView(Button(this).apply {
            text = "Save key"
            setOnClickListener {
                val bytes = VictronDecoder.hexToBytes(keyField.text.toString())
                if (bytes == null) {
                    settingsStatus.text =
                        "That key is not 32 hex characters. Check it and save again."
                } else {
                    store.setKeyHex(keyField.text.toString())
                    keyField.setText("")
                    settingsStatus.text = "Key saved on this phone."
                }
            }
        })
        col.addView(settingsStatus)
        // Cabin form (labels fixed v3.17 on the user's word: the field
        // prompts were buried under the explanatory paragraph and
        // he had to guess the first box. Short labels sit on the
        // fields themselves now; the explanation is two lines and
        // lives below the form.)
        col.addView(TextView(this).apply {
            text = "Second bank battery sensor"
            textSize = 15f
            setPadding(0, 36, 0, 0)
        })
        col.addView(TextView(this).apply { text = "Bluetooth address" })
        val cabinMacField = EditText(this).apply {
            hint = "AA:BB:CC:DD:EE:FF"
            setSingleLine(true)
        }
        col.addView(cabinMacField)
        col.addView(TextView(this).apply { text = "Encryption key" })
        val cabinKeyField = EditText(this).apply {
            hint = "32 hex characters"
            setSingleLine(true)
        }
        col.addView(cabinKeyField)
        cabinStatus = TextView(this).apply { textSize = 13f }
        col.addView(Button(this).apply {
            text = "Save cabin sensor"
            setOnClickListener { saveCabinSensor(cabinMacField, cabinKeyField) }
        })
        // Save feedback lives on its own line (v3.18): the periodic
        // Settings refresh rewrites cabinStatus above, and it used
        // to stomp the save result — a rejected save looked exactly
        // like no save at all. This line is written only by the
        // save itself.
        cabinSaveStatus = TextView(this).apply { textSize = 13f }
        col.addView(cabinSaveStatus)
        col.addView(cabinStatus)
        col.addView(infoBox(
            "Logged whenever this phone is in range and sent to the " +
                "house tagged second bank. The key is the Instant " +
                "Readout key from VictronConnect."
        ))
        col.addView(TextView(this).apply {
            text = "Diesel heater log"
            textSize = 15f
            setPadding(0, 36, 0, 0)
        })
        col.addView(infoBox(
            "While tracking runs, the app also logs every raw " +
                "Bluetooth advertisement from the heater (Heater5831) " +
                "and sends them to the house with the battery readings."
        ))
        col.addView(Button(this).apply {
            text = "Send heater log now"
            setOnClickListener {
                Thread {
                    Uploader.uploadHeater(store)
                }.start()
            }
        })
        heaterStatus = TextView(this).apply { textSize = 13f }
        col.addView(heaterStatus)
        col.addView(TextView(this).apply {
            text = "TempPro sensor log"
            textSize = 15f
            setPadding(0, 36, 0, 0)
        })
        col.addView(infoBox(
            "While tracking runs, the app also logs the two TempPro " +
                "sensors (cabin fridge and the IBC tote), decodes them " +
                "on the phone, and sends them to the house with the " +
                "other readings."
        ))
        col.addView(Button(this).apply {
            text = "Send TempPro log now"
            setOnClickListener {
                Thread {
                    Uploader.uploadTempPro(store)
                }.start()
            }
        })
        tempProStatus = TextView(this).apply { textSize = 13f }
        col.addView(tempProStatus)
        truckStatus = TextView(this).apply { textSize = 13f }
        col.addView(truckStatus)
        return col
    }

    private fun buildDetail(): View {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Button(this).apply {
            text = "Back to the list"
            setOnClickListener { show("traffic") }
        })
        detailText = TextView(this).apply { textSize = 13f }
        col.addView(detailText)
        return col
    }

    /** The pill strip's selected state (v3.37): the
     *  selected tab is a filled pill with bold primary
     *  text; the rest sit flat in secondary. The strip
     *  smooth-scrolls the selected pill into view. */
    private fun styleTabs() {
        // The drill-down view belongs to the Battery tab:
        // its pill stays lit while a detail is open. The
        // screens folded under Settings (v3.46) light the
        // Settings pill while they are open.
        val lit = when (current) {
            "sensordetail" -> "sensor"
            "sensors", "traffic", "tracker", "tracking",
            "detail", "inner" -> "settings"
            else -> current
        }
        for ((id, tv) in tabViews) {
            if (id == lit) {
                tv.background = roundRect(pal.raised, 30, stroke = false)
                tv.setTextColor(pal.textPrimary)
                tv.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            } else {
                tv.background = null
                tv.setTextColor(pal.textSecondary)
                tv.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
        }
        val sel = tabViews[lit]
        if (sel != null && ::tabStrip.isInitialized) {
            tabStrip.post { tabStrip.smoothScrollTo(sel.left - dp(12), 0) }
        }
    }

    private fun show(id: String) {
        current = id
        styleTabs()
        val dash = id == "dashboard"
        // The WebView is built on first show, not at startup: up to
        // v3.7 it was created and loaded while GONE and only later
        // toggled visible, the one lifecycle that fit the confined
        // rendering the user screenshotted. Building it at the moment
        // it is first shown means it is created, sized and loaded
        // visible at full content height.
        if (dash && dashView == null) {
            dashView = ModHooks.buildDashboard(this)
            dashView?.let { stage.addView(it) }
        }
        dashView?.visibility = if (dash) View.VISIBLE else View.GONE
        scrollWrap.visibility = if (dash) View.GONE else View.VISIBLE
        for ((k, v) in screens) v.visibility = if (k == id) View.VISIBLE else View.GONE
        if (id == "traffic") {
            ensurePermissions()
            startTrafficScan()
        } else {
            stopTrafficScan()
        }
        refreshCurrent()
    }

    private fun startTrafficScan() {
        if (trafficScanning) return
        try {
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .build()
            trafficScanner?.startScan(null, settings, trafficCallback)
            trafficScanning = true
        } catch (e: SecurityException) {
            // Permission missing; the Inner workings screen shows it.
        }
    }

    private fun stopTrafficScan() {
        if (!trafficScanning) return
        try {
            trafficScanner?.stopScan(trafficCallback)
        } catch (e: Exception) {
            // Already stopped.
        }
        trafficScanning = false
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(tick)
        if (current == "traffic") startTrafficScan()
    }

    override fun onPause() {
        uiHandler.removeCallbacks(tick)
        stopTrafficScan()
        super.onPause()
    }

    private fun refreshCurrent() {
        // The header's link word (v3.37): the tracking
        // service's heartbeat, judged the same way the
        // Sensor state line judges it.
        if (::headerLink.isInitialized) {
            val sp = getSharedPreferences("stats", Context.MODE_PRIVATE)
            val alive = sp.getBoolean("tracking_on", false) &&
                System.currentTimeMillis() -
                    sp.getLong("alive_ms", 0) < 180_000L
            headerLink.text = if (alive) "● LINKED" else "○ OFFLINE"
            headerLink.setTextColor(if (alive) pal.ok else pal.textSecondary)
        }
        when (current) {
            "sensor" -> refreshSensor()
            "sensordetail" -> refreshSensorDetail()
            "sensors" -> refreshSensors()
            "heater" -> refreshHeater()
            "dashboard" -> Unit // the page refreshes itself
            "traffic" -> refreshTraffic()
            "tracker" -> refreshTracker()
            "tracking" -> refreshTracking()
            "inner" -> innerText.text = stats.render(store, btOn(), permScan())
            "settings" -> refreshSettings()
            "detail" -> refreshDetail()
        }
    }

    private fun btOn(): Boolean {
        val bt = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return bt?.adapter?.isEnabled == true
    }

    private fun permScan(): Boolean =
        Build.VERSION.SDK_INT < 31 ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED

    /** The heater's best current read for the faces
     *  (v3.37): this phone's own GATT read when fresh
     *  (≤3 min), else the house feed's block as parsed by
     *  fetchHeaterState, else this phone's last GATT read
     *  at its true age. Null when the phone holds nothing. */
    private class HeaterRead(
        val state: String,
        val mode: String,
        val setpoint: Int,
        val caseF: Double,
        val unitCabinF: Double,
        val supplyV: Double,
        val ageMs: Long,
        val src: String
    )

    private fun heaterRead(): HeaterRead? {
        val now = System.currentTimeMillis()
        val gattJson = store.heaterGattLatest()
        val gattMs = store.heaterGattLatestMs()
        fun gatt(age: Long): HeaterRead? {
            if (gattJson == null) return null
            return try {
                val o = org.json.JSONObject(gattJson)
                // The unit's own sensor: unit_temp_f since
                // v3.44; older GATT rows carried it as
                // cabin_temp_f, so fall back to that name.
                val unitC = if (o.has("unit_temp_f")) {
                    o.optDouble("unit_temp_f", Double.NaN)
                } else {
                    o.optDouble("cabin_temp_f", Double.NaN)
                }
                HeaterRead(
                    o.optString("state", ""), o.optString("mode", ""),
                    o.optInt("setpoint", -1),
                    o.optDouble("case_temp_f", Double.NaN),
                    unitC,
                    o.optDouble("supply_v", Double.NaN),
                    age, "this phone"
                )
            } catch (e: Exception) {
                null
            }
        }
        if (gattMs > 0 && now - gattMs <= 180_000L) {
            gatt(now - gattMs)?.let { return it }
        }
        if (feedHeaterOk) {
            return HeaterRead(
                feedState, feedMode, feedSetpoint, feedCaseF,
                feedUnitCabinF, feedSupplyV,
                if (feedAgeS >= 0) feedAgeS * 1000 else -1L,
                "house feed"
            )
        }
        // The brain's seated feed view (v3.40): the Sensor
        // tab's heater card read only this activity's own
        // fetch fields, which stay empty until the Heater
        // tab is opened — so the card said NO READ YET
        // while the house feed held the state. The seat is
        // written by the service's brain tick from the same
        // feed; read it here too, with its true age.
        val fMs = store.heaterFeedMs()
        if (fMs > 0) {
            val fs = store.heaterFeedState()
            if (fs != null) {
                return HeaterRead(
                    fs, store.heaterFeedMode() ?: "",
                    store.heaterFeedSetpoint(),
                    store.heaterFeedCaseF(),
                    Double.NaN, Double.NaN,
                    now - fMs, "house feed"
                )
            }
        }
        if (gattMs > 0) return gatt(now - gattMs)
        return null
    }

    private fun readAgeSuffix(ageMs: Long): String = when {
        ageMs < 0 -> ""
        ageMs < 60_000 -> " (just now)"
        ageMs < 600_000 -> " (${ageMs / 60_000} min ago)"
        ageMs < 3_600_000 -> " (${ageMs / 60_000} min ago, stale)"
        ageMs < 86_400_000 -> " (${ageMs / 3_600_000} h ago, stale)"
        else -> " (${ageMs / 86_400_000} d ago, stale)"
    }

    private fun timeOfDay(ms: Long): String =
        LocalDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(ms),
            java.time.ZoneId.systemDefault()
        ).format(DateTimeFormatter.ofPattern("h:mm a"))

    private fun refreshSensor() {
        val prefs = getSharedPreferences("stats", Context.MODE_PRIVATE)
        if (::sensorState.isInitialized) {
            // The state line trusts the service's heartbeat
            // (v3.25), not the tracking flag alone: the flag
            // survives a kill that onDestroy never sees, and on
            // 2026-12-21 it said ON for six hours over a dead
            // service. A heartbeat older than three minutes
            // means the service is not running, whatever the
            // flag claims.
            val on = prefs.getBoolean("tracking_on", false)
            val aliveMs = prefs.getLong("alive_ms", 0)
            val nowMs = System.currentTimeMillis()
            val alive = on && nowMs - aliveMs < 180_000L
            val since = prefs.getLong("tracking_since", 0)
            val errMs = prefs.getLong("start_error_ms", 0)
            val err = prefs.getString("start_error", null)
            val reqMs = prefs.getLong("start_requested_ms", 0)
            sensorState.text = when {
                alive -> "TRACKING ON" + if (since > 0)
                    " since " + LocalDateTime.ofInstant(
                        java.time.Instant.ofEpochMilli(since),
                        java.time.ZoneId.systemDefault()
                    ).format(
                        java.time.format.DateTimeFormatter.ofPattern("h:mm a")
                    )
                else ""
                err != null && errMs > aliveMs &&
                    nowMs - errMs < 300_000L ->
                    "CANNOT START — " + err
                reqMs > aliveMs && nowMs - reqMs < 120_000L ->
                    "STARTING…"
                on -> "TRACKING STOPPED — the watchdog restarts it, or flip the toggle"
                else -> "TRACKING OFF"
            }
            sensorState.setTextColor(
                if (alive) pal.ok else pal.textSecondary
            )
            // The one toggle agrees with the state line
            // (v3.39): position and word judged by the same
            // heartbeat. The guard keeps this sync from
            // firing the toggle's own handler.
            if (::trackSwitch.isInitialized) {
                val starting = reqMs > aliveMs && nowMs - reqMs < 120_000L
                val judgedOn = alive || starting
                trackSwitchGuard = true
                trackSwitch.isChecked = judgedOn
                trackSwitchGuard = false
                trackStateWord.text = when {
                    alive -> "On"
                    err != null && errMs > aliveMs &&
                        nowMs - errMs < 300_000L -> "Cannot start"
                    starting -> "Starting…"
                    on -> "Stopped"
                    else -> "Off"
                }
                trackStateWord.setTextColor(
                    if (alive) pal.ok else pal.textSecondary
                )
            }
        }
        val hist = store.history()
        val rv = prefs.getString("reading_v", null)
        if (rv != null) {
            val voltsNow = hist.lastOrNull()?.second ?: rv.toDoubleOrNull()
            val tcNow = prefs.getString("reading_tc", null)?.toDoubleOrNull()
            // Hero: the voltage on the arc gauge (v3.66),
            // its read time with stale honesty, and one
            // quiet state line.
            if (voltsNow != null) {
                heroGauge.displayText = "%.1f V".format(voltsNow)
                heroGauge.fraction =
                    ((voltsNow - 23.0) / 5.0).toFloat()
                        .coerceIn(0f, 1f)
                heroGauge.caption = "23–28 V dial"
            }
            val homeTs = hist.lastOrNull()?.first
            var homeAgeMs = -1L
            if (homeTs != null) {
                try {
                    val ms = LocalDateTime.parse(homeTs).atZone(
                        java.time.ZoneId.systemDefault()
                    ).toInstant().toEpochMilli()
                    homeAgeMs = System.currentTimeMillis() - ms
                    heroReadTime.text = "read " + timeOfDay(ms) +
                        readAgeSuffix(homeAgeMs)
                } catch (e: Exception) {
                    heroReadTime.text = ""
                }
            }
            heroStale.visibility =
                if (homeAgeMs >= 600_000L) View.VISIBLE else View.GONE
            var slope: Double? = null
            var stateWord = "Steady"
            if (hist.size >= 2) {
                val first = hist.first()
                val last = hist.last()
                val t0 = LocalDateTime.parse(first.first)
                val t1 = LocalDateTime.parse(last.first)
                val hours = java.time.Duration.between(t0, t1).seconds / 3600.0
                if (hours > 0.01) {
                    slope = (last.second - first.second) / hours
                    stateWord = when {
                        slope!! > 0.05 -> "Charging"
                        slope!! < -0.05 -> "Discharging"
                        else -> "Steady"
                    }
                }
            }
            val soc = if (voltsNow != null) ChargeMath.socPercent(voltsNow) else null
            val band = if (voltsNow != null) ChargeMath.socBand(voltsNow) else null
            heroSub.text = stateWord +
                (if (tcNow != null)
                    " · bank %.0f °F".format(tcNow * 9.0 / 5.0 + 32.0) else "") +
                (if (soc != null && band != null)
                    " · about ${soc.toInt()}% full (±${band.toInt()})" else "")
            // Trend lines under the bar: the whole-history
            // trend, then the last hour's climb or sag with
            // the time to the charger cutoff when climbing.
            val trendParts = mutableListOf<String>()
            if (slope != null) {
                trendParts.add(
                    "Trend " + "%+.2f".format(slope) + " V per hour over " +
                        hist.size + " readings"
                )
            }
            if (voltsNow != null) {
                val slope60 = ChargeMath.slopePerHour(hist, 60)
                if (slope60 != null) {
                    when {
                        slope60 > 0.05 -> {
                            var line = "Climb " + "%+.2f".format(slope60) +
                                " V per hour (last hour)"
                            val toCut = ChargeMath.hoursTo(
                                voltsNow, ChargeMath.CHARGER_CUTOFF_V, slope60
                            )
                            if (toCut != null) {
                                line += " · cutoff in " +
                                    ChargeMath.formatHours(toCut)
                            }
                            trendParts.add(line)
                        }
                        slope60 < -0.05 -> trendParts.add(
                            "Sag " + "%.2f".format(slope60) +
                                " V per hour (last hour)"
                        )
                        else -> {}
                    }
                }
            }
            heroTrend.text = trendParts.joinToString("\n")
            if (soc != null) {
                val pct = soc.toInt().coerceIn(0, 100)
                heroGauge.arcColor = when {
                    pct >= 50 -> pal.ok
                    pct >= 25 -> pal.warn
                    else -> pal.alert
                }
                heroGauge.invalidate()
            }
            // The one chart card: the figure and the chart
            // (which draws the low/high itself, v3.39).
            if (voltsNow != null) sparkNow.text = "%.1f V".format(voltsNow)
            if (hist.size >= 2) {
                try {
                    val t0 = LocalDateTime.parse(hist.first().first)
                    val t1 = LocalDateTime.parse(hist.last().first)
                    val mins = java.time.Duration.between(t0, t1).seconds / 60
                    sparkLabel.text = if (mins >= 90) {
                        "HOME VOLTAGE · LAST ${(mins + 30) / 60} H"
                    } else {
                        "HOME VOLTAGE · LAST $mins MIN"
                    }
                } catch (e: Exception) {
                    sparkLabel.text = "HOME VOLTAGE"
                }
            }
            chart.points = hist.map { it.second }
            chart.invalidate()
        } else {
            heroGauge.displayText = "—"
            heroGauge.fraction = null
            heroGauge.invalidate()
            heroSub.text = "No reading decoded yet."
            heroReadTime.text = ""
            heroTrend.text = ""
        }
        // Brief block: second bank bank.
        val cabin = store.cabinLatest()
        if (cabin == null && store.feedCabinBankMs() > 0) {
            // House-feed fallback (v3.42): this phone has
            // not heard the cabin sensor, but the house
            // has — show its value with its read time.
            val fv = store.feedCabinBankV()
            val ff = store.feedCabinBankF()
            val fm = store.feedCabinBankMs()
            val ageMs = System.currentTimeMillis() - fm
            blkCabinV.text = if (fv.isNaN()) "—" else "%.1f V".format(fv)
            val word = when {
                ageMs >= 600_000L -> "STALE"
                !fv.isNaN() && fv < 24.5 -> "LOW"
                else -> "HOLDING"
            }
            blkCabinS.text = word +
                (if (!ff.isNaN()) " · bank %.0f °F".format(ff) else "") +
                " · HOUSE FEED · read " + timeOfDay(fm)
            blkCabinS.setTextColor(
                when (word) {
                    "LOW", "STALE" -> pal.warn
                    else -> pal.ok
                }
            )
        } else if (cabin == null) {
            blkCabinV.text = "—"
            blkCabinS.text = "NO READING YET"
            blkCabinS.setTextColor(pal.textSecondary)
        } else {
            val cv = cabin.optDouble("volts", Double.NaN)
            val ctC = cabin.optDouble("temp_c", Double.NaN)
            val ct = cabin.optLong("t", 0)
            val ageMs = if (ct > 0) System.currentTimeMillis() - ct else -1L
            blkCabinV.text = if (cv.isNaN()) "—" else "%.1f V".format(cv)
            val word = when {
                ageMs >= 600_000L -> "STALE"
                !cv.isNaN() && cv < 24.5 -> "LOW"
                else -> "HOLDING"
            }
            blkCabinS.text = word +
                (if (!ctC.isNaN())
                    " · bank %.0f °F".format(ctC * 9.0 / 5.0 + 32.0) else "") +
                (if (ct > 0) " · read " + timeOfDay(ct) else "")
            blkCabinS.setTextColor(
                when (word) {
                    "LOW" -> pal.warn
                    "STALE" -> pal.warn
                    else -> pal.ok
                }
            )
        }
        // Brief blocks: the two TempPro placements.
        val latest = store.tempProLatest()
        fun tempBlock(mac: String, v: TextView, s: TextView, stateWord: String) {
            val e = latest.optJSONObject(mac)
            if (e == null) {
                // House-feed fallback (v3.42): the feed
                // carries the cabin truth read in its
                // heater block and the IBC read in its
                // temppro block; a card falls back to the
                // feed seat with the read's time before it
                // may say NO READING YET.
                val (ff, fm) = when (mac) {
                    Config.cabinMac() ->
                        store.feedCabinAirF() to store.feedCabinAirMs()
                    Config.outdoorMac() ->
                        store.feedIbcF() to store.feedIbcMs()
                    else -> Double.NaN to 0L
                }
                if (fm > 0 && !ff.isNaN()) {
                    val ageMs = System.currentTimeMillis() - fm
                    v.text = "%.0f °F".format(ff)
                    s.text = (if (ageMs >= 600_000L) "STALE · " else "") +
                        stateWord + " · HOUSE FEED · read " + timeOfDay(fm)
                    s.setTextColor(
                        if (ageMs >= 600_000L) pal.warn else pal.info
                    )
                } else {
                    v.text = "—"
                    s.text = "NO READING YET"
                    s.setTextColor(pal.textSecondary)
                }
                return
            }
            val f = e.optDouble("temp_f", Double.NaN)
            val t = e.optLong("t", 0)
            val ageMs = if (t > 0) System.currentTimeMillis() - t else -1L
            v.text = if (f.isNaN()) "—" else "%.0f °F".format(f)
            s.text = (if (ageMs >= 600_000L) "STALE · " else "") +
                stateWord +
                (if (t > 0) " · read " + timeOfDay(t) else "")
            s.setTextColor(
                if (ageMs >= 600_000L) pal.warn else pal.info
            )
        }
        tempBlock(Config.cabinMac(), blkAirV, blkAirS, "TRUTH SENSOR")
        tempBlock(Config.outdoorMac(), blkIbcV, blkIbcS, "OUTSIDE")
        // Detail rings (v3.40): accumulate what this phone
        // hears, per series, for the drill-down graphs.
        run {
            val ce = latest.optJSONObject(Config.cabinMac())
            if (ce != null) store.ringPush(
                "air", ce.optLong("t", 0),
                ce.optDouble("temp_f", Double.NaN)
            )
            val ie = latest.optJSONObject(Config.outdoorMac())
            if (ie != null) store.ringPush(
                "ibc", ie.optLong("t", 0),
                ie.optDouble("temp_f", Double.NaN)
            )
            val cab = store.cabinLatest()
            if (cab != null) store.ringPush(
                "cabin", cab.optLong("t", 0),
                cab.optDouble("volts", Double.NaN)
            )
        }
        // Keep this tab's own feed copy fresh (v3.40):
        // the heater card must not depend on the Heater
        // tab having been opened. Throttled to a minute;
        // fetchHeaterState guards re-entry itself.
        if (!feedHeaterOk || feedAgeS > 120) {
            val n2 = System.currentTimeMillis()
            if (n2 - lastFeedFetchMs > 60_000L) {
                lastFeedFetchMs = n2
                fetchHeaterState()
            }
        }
        // Brief block: the heater, from the best read.
        val hr = heaterRead()
        if (hr == null) {
            blkHeatV.text = "—"
            blkHeatS.text = "NO READ YET"
            blkHeatS.setTextColor(pal.textSecondary)
        } else {
            blkHeatV.text = when {
                hr.state.startsWith("error") ->
                    Regex("E\\d+").find(hr.state)?.value ?: "FAULT"
                hr.mode == "off" || hr.state.startsWith("off") ||
                    hr.state.startsWith("turning off") -> "OFF"
                hr.mode == "level" && hr.setpoint in 1..10 ->
                    "L${hr.setpoint}"
                hr.mode == "temperature" ->
                    if (hr.state.startsWith("heating")) "A+" else "A−"
                hr.mode == "ventilation" -> "VENT"
                else -> "ON"
            }
            val running = hr.state.startsWith("heating")
            blkHeatS.text = when {
                hr.state.startsWith("error") -> hr.state.uppercase()
                hr.state.startsWith("turning off") -> "TURNING OFF"
                running -> "RUNNING" +
                    (if (!hr.caseF.isNaN())
                        " · case %.0f °F".format(hr.caseF) else "")
                else -> "OFF" +
                    (if (hr.ageMs >= 0)
                        " · read " + ageTextShort(hr.ageMs) + " ago" else "")
            }
            blkHeatS.setTextColor(
                when {
                    hr.state.startsWith("error") -> pal.alert
                    running -> pal.accent
                    else -> pal.textSecondary
                }
            )
        }
        if (hr != null && !hr.caseF.isNaN()) {
            store.ringPush(
                "heatercase",
                if (hr.ageMs >= 0) System.currentTimeMillis() - hr.ageMs
                else System.currentTimeMillis(),
                hr.caseF
            )
        }
    }

    private fun ageTextShort(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return when {
            s < 90 -> "$s s"
            s < 5400 -> "${s / 60} min"
            else -> "${s / 3600} h"
        }
    }

    private fun refreshTraffic() {
        trafficList.removeAllViews()
        var shown = 0
        for (rec in TrafficRegistry.sorted()) {
            if (victronOnly.isChecked && rec.companyId != BleService.VICTRON_COMPANY_ID) continue
            if (shown >= 60) break
            shown++
            val ageSec = (System.currentTimeMillis() - rec.lastSeenMs) / 1000
            val companyText =
                if (rec.companyId >= 0) "company 0x%04X".format(rec.companyId) else "no mfr data"
            trafficList.addView(TextView(this).apply {
                text = rec.address + "  " + rec.rssi + " dBm  x" + rec.count +
                    "  " + ageSec + "s ago\n" +
                    (rec.name ?: "(no name)") + "  " + companyText +
                    if (rec.lastHex.isNotEmpty()) "\n" + rec.lastHex else ""
                textSize = 12f
                setPadding(8, 10, 8, 10)
                setOnClickListener {
                    detailAddress = rec.address
                    show("detail")
                }
            })
        }
        if (shown == 0) {
            trafficList.addView(TextView(this).apply {
                text = "Nothing heard yet. Scanning while this screen is open."
                textSize = 13f
            })
        }
    }

    /** Tonight's mystery signal (the user's order, 2026-12-21): the
     *  strongest unnamed device in the the desktop logger's scan, pinned at
     *  the top of the Tracker list whenever the phone hears it. */
    private val mysteryMac: String get() = Config.trackerWatchMac()

    private fun bandFor(rssi: Int): String = when {
        rssi >= -55 -> "Very close"
        rssi >= -70 -> "Same room"
        rssi >= -85 -> "A few metres"
        else -> "Edge of range"
    }

    private fun trackerRow(
        address: String,
        name: String?,
        rssi: Int,
        src: String,
        pinned: Boolean
    ): TextView {
        val label = if (pinned) {
            "Unknown — tonight's mystery signal"
        } else {
            name ?: "no name"
        }
        val ownSrc = "phone-" + store.phoneId()
        val via = if (src != ownSrc) "   via " + src else ""
        return TextView(this).apply {
            // Rows exist only for sightings inside the
            // list's own window (120 s), so a listed
            // device's dot is green by construction
            // (v3.79); an unlisted device is simply
            // absent, which is the red state here.
            text = dotSpanned(
                label + "\n" + address + "   " + rssi +
                    " dBm   " + bandFor(rssi) + via,
                true
            )
            textSize = if (pinned) 15f else 13f
            setPadding(8, 10, 8, 10)
            setOnClickListener {
                trackAddress = address
                show("tracking")
            }
        }
    }

    private fun sightingTsMs(ts: String): Long = try {
        java.time.LocalDateTime.parse(
            ts,
            java.time.format.DateTimeFormatter.ofPattern(
                "yyyy-MM-dd'T'HH:mm:ss"
            )
        ).atZone(java.time.ZoneId.systemDefault())
            .toInstant().toEpochMilli()
    } catch (e: Exception) {
        0L
    }

    /** The newest store row per address within the window —
     *  the Tracker list's converged picture (v3.31). */
    private fun latestSightings(
        withinMs: Long
    ): List<org.json.JSONObject> {
        val now = System.currentTimeMillis()
        val ownSrc = "phone-" + store.phoneId()
        val best = HashMap<String, org.json.JSONObject>()
        val bestMs = HashMap<String, Long>()
        for (row in store.localSightings()) {
            val mac = row.optString("mac")
            if (mac.isEmpty()) continue
            val ms = sightingTsMs(row.optString("ts"))
            val prev = bestMs[mac]
            val better = prev == null || ms > prev ||
                (ms == prev &&
                    row.optString("src") == ownSrc &&
                    best[mac]?.optString("src") != ownSrc)
            if (better) {
                best[mac] = row
                bestMs[mac] = ms
            }
        }
        return best.values.filter {
            now - (bestMs[it.optString("mac")] ?: 0L) <= withinMs
        }.sortedByDescending { it.optInt("rssi") }
    }

    private fun refreshTracker() {
        if (!::trackerList.isInitialized) return
        trackerList.removeAllViews()
        // The list reads the local sightings store by default
        // (v3.31): this phone's sightings and, after sync, the
        // other phone's, each row under its own source.
        val live = latestSightings(120_000)
        val mystery = live.firstOrNull {
            it.optString("mac").equals(mysteryMac, ignoreCase = true)
        }
        if (mystery != null) {
            trackerList.addView(
                trackerRow(
                    mystery.optString("mac"),
                    mystery.optString("name", null),
                    mystery.optInt("rssi"),
                    mystery.optString("src"),
                    pinned = true
                )
            )
        }
        var shown = 0
        for (row in live) {
            if (mystery != null &&
                row.optString("mac")
                    .equals(mysteryMac, ignoreCase = true)
            ) {
                continue
            }
            if (shown >= 60) break
            shown++
            trackerList.addView(
                trackerRow(
                    row.optString("mac"),
                    if (row.isNull("name")) null
                    else row.optString("name"),
                    row.optInt("rssi"),
                    row.optString("src"),
                    pinned = false
                )
            )
        }
        if (live.isEmpty()) {
            trackerList.addView(TextView(this).apply {
                text = if (!stats.trackingOn()) {
                    "Tracking is off — start it on the Battery tab " +
                        "and this list fills from the same scan."
                } else if (store.sightingStoreSize() == 0) {
                    "No sightings yet — the store fills as the " +
                        "scan hears the world."
                } else {
                    "Nothing heard in the last two minutes."
                }
                textSize = 13f
                setPadding(8, 10, 8, 10)
            })
        }
    }

    private fun refreshTracking() {
        val addr = trackAddress ?: return
        val isMystery = addr.equals(mysteryMac, ignoreCase = true)
        val rec = TrafficRegistry.get(addr)
        val recAge = if (rec != null) {
            (System.currentTimeMillis() - rec.lastSeenMs) / 1000
        } else {
            Long.MAX_VALUE
        }
        if (rec != null && recAge <= 10) {
            // Live from this phone's own scan: the hunt's read.
            if (::trackingName.isInitialized) {
                trackingName.text = (if (isMystery) {
                    "Unknown — tonight's mystery signal"
                } else {
                    rec.name ?: "no name"
                }) + "\n" + addr
            }
            if (::trackingRssi.isInitialized) {
                trackingRssi.text = rec.rssi.toString()
            }
            if (::trackingBand.isInitialized) {
                trackingBand.text = bandFor(rec.rssi)
            }
            if (::trackingTrend.isInitialized) {
                trackingTrend.text = rec.trend()
            }
            if (::trackingAge.isInitialized) {
                trackingAge.text = "Last heard " + recAge +
                    " s ago at " + rec.rssi + " dBm"
            }
            return
        }
        // The store's read (v3.31): the newest sighting of this
        // address from either phone, this phone's rows first.
        val ownSrc = "phone-" + store.phoneId()
        val rows = store.localSightings().filter {
            it.optString("mac").equals(addr, ignoreCase = true)
        }.sortedBy { sightingTsMs(it.optString("ts")) }
        val latest = rows.lastOrNull { it.optString("src") == ownSrc }
            ?: rows.lastOrNull()
        if (latest == null) {
            if (::trackingName.isInitialized) {
                trackingName.text = (if (isMystery) {
                    "Unknown — tonight's mystery signal"
                } else {
                    "no name"
                }) + "\n" + addr
            }
            if (::trackingRssi.isInitialized) trackingRssi.text = "—"
            if (::trackingBand.isInitialized) {
                trackingBand.text = "Not heard yet"
            }
            if (::trackingTrend.isInitialized) trackingTrend.text = ""
            if (::trackingAge.isInitialized) trackingAge.text = ""
            return
        }
        val rssi = latest.optInt("rssi")
        val ageSec = (System.currentTimeMillis() -
            sightingTsMs(latest.optString("ts"))) / 1000
        if (::trackingName.isInitialized) {
            trackingName.text = (if (isMystery) {
                "Unknown — tonight's mystery signal"
            } else if (latest.isNull("name")) {
                "no name"
            } else {
                latest.optString("name")
            }) + "\n" + addr
        }
        if (::trackingRssi.isInitialized) {
            trackingRssi.text = rssi.toString()
        }
        if (::trackingBand.isInitialized) {
            trackingBand.text = if (ageSec > 10) {
                "Not heard right now"
            } else {
                bandFor(rssi)
            }
        }
        if (::trackingTrend.isInitialized) {
            val ownSamples = rows
                .filter { it.optString("src") == ownSrc }
                .map { it.optInt("rssi") }
            trackingTrend.text = trendOf(ownSamples)
        }
        if (::trackingAge.isInitialized) {
            trackingAge.text = "Last heard " + ageSec +
                " s ago at " + rssi + " dBm (seen by " +
                latest.optString("src") + ")"
        }
    }

    private fun refreshDetail() {
        val rec = detailAddress?.let { TrafficRegistry.devices[it] } ?: return
        val sb = StringBuilder()
        sb.appendLine(rec.address)
        sb.appendLine("Name: " + (rec.name ?: "(no name)"))
        sb.appendLine("Signal: " + rec.rssi + " dBm, heard " + rec.count + " times")
        if (rec.companyId >= 0) {
            sb.appendLine("Manufacturer company ID: 0x%04X".format(rec.companyId))
            sb.appendLine("Latest data: " + rec.lastHex)
        }
        sb.appendLine()
        sb.appendLine("Advertisement history (newest first):")
        for (line in rec.history) sb.appendLine(line)
        detailText.text = sb.toString()
    }

    private fun refreshSettings() {
        val prefs = getSharedPreferences("stats", Context.MODE_PRIVATE)
        val keyHex = store.keyHex()
        val keyLine =
            if (keyHex.isEmpty()) "Key: not saved"
            else "Key: saved, " + keyHex.trim().length + " characters (not shown)"
        fun whenMs(ms: Long): String =
            if (ms == 0L) "never" else LocalDateTime.ofInstant(
                java.time.Instant.ofEpochMilli(ms), java.time.ZoneId.systemDefault()
            ).format(timeFmt)
        val extra = "\nCollector: " + store.queueSize() + " queued; last upload " +
            whenMs(prefs.getLong("upload_last_ms", 0)) + " - " +
            (prefs.getString("upload_last_result", "no attempt yet") ?: "") +
            "; last success " + whenMs(prefs.getLong("upload_ok_ms", 0))
        val base = settingsStatus.text.toString()
        settingsStatus.text =
            if (base.contains("Collector:")) base.substringBefore("\nCollector:") + extra
            else if (base.isEmpty() || base.startsWith("Key:")) keyLine + extra
            else base + extra
        if (::heaterStatus.isInitialized) {
            heaterStatus.text = "Heater: " + store.heaterTotal() +
                " packet(s) logged; " + store.heaterQueueSize() +
                " waiting to send; last heard " +
                whenMs(store.heaterLastMs()) + "."
        }
        if (::tempProStatus.isInitialized) {
            tempProStatus.text = "TempPro: " + store.tempProTotal() +
                " packet(s) logged; " + store.tempProQueueSize() +
                " waiting to send; last heard " +
                whenMs(store.tempProLastMs()) + "."
        }
        if (::truckStatus.isInitialized) {
            val tm = store.truckMac()
            truckStatus.text = if (tm.isEmpty()) {
                "Truck: signature not seated yet."
            } else {
                "Truck (" + store.truckName() + "): " +
                    store.truckTotal() + " sighting(s); last heard " +
                    whenMs(store.truckLastMs()) +
                    "; Android Auto link " +
                    (if (store.truckLinkMs() == 0L) "not seen yet"
                    else if (store.truckLinkUp()) "up, since " +
                        whenMs(store.truckLinkMs())
                    else "down, since " + whenMs(store.truckLinkMs())) +
                    "."
            }
        }
        if (::cabinStatus.isInitialized) {
            val macLine = if (store.cabinMac().isEmpty()) {
                "not set"
            } else {
                store.cabinMac()
            }
            val keyLine2 = if (store.cabinKeyHex().isEmpty()) {
                "key not saved (raw logging only)"
            } else {
                "key saved (not shown)"
            }
            cabinStatus.text = "Second bank: address $macLine; $keyLine2; " +
                store.cabinTotal() + " packet(s) logged; " +
                store.cabinQueueSize() + " waiting to send; last heard " +
                whenMs(store.cabinLastMs()) + "."
        }
    }

    private fun ensurePermissions() {
        val wanted = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 31) {
            wanted += Manifest.permission.BLUETOOTH_SCAN
            wanted += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= 33) {
            wanted += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = wanted.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 7)
        }
    }
}
