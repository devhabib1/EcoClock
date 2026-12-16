package com.ecoclock.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.*
import android.graphics.Color
import android.graphics.Typeface
import android.os.*
import android.provider.Settings
import android.service.dreams.DreamService
import android.util.TypedValue
import android.view.*
import android.widget.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors

data class CityItem(val name: String, val lat: Double, val lon: Double)

object ClockPrefs {
    private const val PREF = "ecoclock_prefs"
    private val executor = Executors.newSingleThreadExecutor()

    val CITIES = listOf(
        CityItem("Tunis", 36.8065, 10.1815),
        CityItem("Sfax", 34.7406, 10.7603),
        CityItem("Sousse", 35.8256, 10.6369),
        CityItem("Bizerte", 37.2744, 9.8739),
        CityItem("Gabès", 33.8815, 10.0982),
        CityItem("Kairouan", 35.6781, 10.0963),
        CityItem("Tozeur", 33.9197, 8.1335),
        CityItem("Djerba", 33.8076, 10.8451),
        CityItem("Paris", 48.8534, 2.3488),
        CityItem("Alger", 36.7538, 3.0588),
        CityItem("Casablanca", 33.5731, -7.5898),
        CityItem("Le Caire", 30.0444, 31.2357),
        CityItem("Dubaï", 25.2048, 55.2708)
    )

    val COLORS = listOf(
        "Blanc" to "#FFFFFF",
        "Cyan" to "#38BDF8",
        "Ambre Nuit" to "#F59E0B",
        "Vert" to "#34D399"
    )

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun showSeconds(ctx: Context) = p(ctx).getBoolean("sec", false)
    fun setShowSeconds(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("sec", v).apply()
    fun showDate(ctx: Context) = p(ctx).getBoolean("date", true)
    fun setShowDate(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("date", v).apply()
    fun showBattery(ctx: Context) = p(ctx).getBoolean("bat", true)
    fun setShowBattery(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("bat", v).apply()
    fun showWeather(ctx: Context) = p(ctx).getBoolean("wx", true)
    fun setShowWeather(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("wx", v).apply()
    fun keepScreenOn(ctx: Context) = p(ctx).getBoolean("keep_on", true)
    fun setKeepScreenOn(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("keep_on", v).apply()
    fun dayNightMode(ctx: Context) = p(ctx).getInt("dn_mode", 0)
    fun setDayNightMode(ctx: Context, v: Int) = p(ctx).edit().putInt("dn_mode", v).apply()
    fun colorIdx(ctx: Context) = p(ctx).getInt("color_idx", 0).coerceIn(0, COLORS.lastIndex)
    fun setColorIdx(ctx: Context, v: Int) = p(ctx).edit().putInt("color_idx", v).apply()
    fun cityIdx(ctx: Context) = p(ctx).getInt("city_idx", 0).coerceIn(0, CITIES.lastIndex)
    fun setCityIdx(ctx: Context, v: Int) = p(ctx).edit().putInt("city_idx", v).apply()

    fun isNightNow(ctx: Context): Boolean = when (dayNightMode(ctx)) {
        1 -> true
        2 -> false
        else -> Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it >= 21 || it < 7 }
    }

    fun clockColor(ctx: Context, night: Boolean): Int {
        return if (night && dayNightMode(ctx) == 0) Color.parseColor("#FFB347")
        else Color.parseColor(COLORS[colorIdx(ctx)].second)
    }

    fun getBatteryTextAndColor(ctx: Context): Pair<String, Int> {
        val intent = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        val col = when {
            charging || pct >= 50 -> Color.parseColor("#34D399")
            pct >= 20 -> Color.parseColor("#FBBF24")
            else -> Color.parseColor("#F87171")
        }
        return "🔋 $pct%${if (charging) " ⚡" else ""}" to col
    }

    fun getCachedWeather(ctx: Context): String {
        val city = CITIES[cityIdx(ctx)]
        return p(ctx).getString("wx_str_${city.name}", "${city.name} · --°") ?: "--°"
    }

    fun refreshWeatherAsync(ctx: Context, force: Boolean = false, onDone: (String) -> Unit) {
        if (!showWeather(ctx)) return
        val city = CITIES[cityIdx(ctx)]
        val now = System.currentTimeMillis()
        val last = p(ctx).getLong("wx_ts_${city.name}", 0L)
        val cached = p(ctx).getString("wx_str_${city.name}", null)
        if (!force && cached != null && now - last < 30 * 60 * 1000L) {
            onDone(cached); return
        }
        executor.execute {
            try {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}&current=temperature_2m,weather_code")
                val conn = (url.openConnection() as HttpURLConnection).apply { connectTimeout = 6000; readTimeout = 6000 }
                val cur = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONObject("current")
                val temp = Math.round(cur.getDouble("temperature_2m"))
                val code = cur.getInt("weather_code")
                val icon = when {
                    code == 0 -> "☀️"; code <= 2 -> "⛅"; code == 3 -> "☁️"; code <= 48 -> "🌫️"
                    code <= 67 || code in 80..82 -> "🌧️"; code <= 77 -> "❄️"; else -> "⛈️"
                }
                val res = "$icon ${temp}° · ${city.name}"
                p(ctx).edit().putString("wx_str_${city.name}", res).putLong("wx_ts_${city.name}", now).apply()
                onDone(res)
            } catch (_: Exception) { cached?.let { onDone(it) } }
        }
    }
}

class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var clockBox: LinearLayout
    private lateinit var tvTime: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvBattery: TextView
    private lateinit var tvWeather: TextView

    private val batReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { updateClockUI() }
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateClockUI()
            val delay = if (ClockPrefs.showSeconds(this@MainActivity)) 1000L - (System.currentTimeMillis() % 1000L)
                        else 60000L - (System.currentTimeMillis() % 60000L)
            handler.postDelayed(this, delay.coerceAtLeast(250L))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true); setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        clockBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(32, 32, 32, 32) }
        tvTime = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 76f); typeface = Typeface.create("sans-serif-light", Typeface.BOLD); gravity = Gravity.CENTER }
        tvDate = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTextColor(Color.parseColor("#94A3B8")); gravity = Gravity.CENTER }
        tvBattery = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER; setPadding(0, 22, 0, 6) }
        tvWeather = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTextColor(Color.parseColor("#38BDF8")); gravity = Gravity.CENTER }
        val tvHint = TextView(this).apply { text = "Touchez pour choisir les éléments"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setTextColor(Color.parseColor("#475569")); gravity = Gravity.CENTER; setPadding(0, 36, 0, 0) }

        listOf(tvTime, tvDate, tvBattery, tvWeather, tvHint).forEach { clockBox.addView(it) }
        root.addView(clockBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.setOnClickListener { openCustomizer() }
        setContentView(root)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyScreenFlags()
        registerReceiver(batReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ClockPrefs.refreshWeatherAsync(this) { txt -> runOnUiThread { tvWeather.text = txt } }
        handler.removeCallbacks(ticker); handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(batReceiver) } catch (_: Exception) {}
        handler.removeCallbacks(ticker)
    }

    private fun applyScreenFlags() {
        if (ClockPrefs.keepScreenOn(this)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val lp = window.attributes
        lp.screenBrightness = if (ClockPrefs.isNightNow(this)) 0.04f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun updateClockUI() {
        val now = Date(); val night = ClockPrefs.isNightNow(this)
        tvTime.text = SimpleDateFormat(if (ClockPrefs.showSeconds(this)) "HH:mm:ss" else "HH:mm", Locale.getDefault()).format(now)
        tvTime.setTextColor(ClockPrefs.clockColor(this, night))
        tvTime.alpha = if (night) 0.80f else 1.0f

        tvDate.visibility = if (ClockPrefs.showDate(this)) View.VISIBLE else View.GONE
        tvDate.text = SimpleDateFormat("EEE dd MMM yyyy", Locale.FRENCH).format(now).replaceFirstChar { it.uppercase() }
        tvDate.alpha = if (night) 0.65f else 1.0f

        if (ClockPrefs.showBattery(this)) {
            tvBattery.visibility = View.VISIBLE
            val (bTxt, bCol) = ClockPrefs.getBatteryTextAndColor(this)
            tvBattery.text = bTxt; tvBattery.setTextColor(bCol); tvBattery.alpha = if (night) 0.75f else 1.0f
        } else tvBattery.visibility = View.GONE

        tvWeather.visibility = if (ClockPrefs.showWeather(this)) View.VISIBLE else View.GONE
        tvWeather.text = ClockPrefs.getCachedWeather(this); tvWeather.alpha = if (night) 0.72f else 1.0f

        val min = Calendar.getInstance().get(Calendar.MINUTE)
        clockBox.translationX = ((min % 5) - 2) * 5f
        clockBox.translationY = (((min / 5) % 5) - 2) * 5f
    }

    private fun openCustomizer() {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 28, 48, 12) }
        fun addToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            panel.addView(Switch(this).apply { text = label; isChecked = checked; setPadding(0, 14, 0, 14); setOnCheckedChangeListener { _, v -> onChange(v) } })
        }
        addToggle("Afficher la Batterie (%)", ClockPrefs.showBattery(this)) { ClockPrefs.setShowBattery(this, it) }
        addToggle("Afficher la Date", ClockPrefs.showDate(this)) { ClockPrefs.setShowDate(this, it) }
        addToggle("Afficher la Météo & Temp.", ClockPrefs.showWeather(this)) { ClockPrefs.setShowWeather(this, it) }
        addToggle("Afficher les Secondes", ClockPrefs.showSeconds(this)) { ClockPrefs.setShowSeconds(this, it) }
        addToggle("Garder l'écran allumé", ClockPrefs.keepScreenOn(this)) { ClockPrefs.setKeepScreenOn(this, it) }

        val dnSpin = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Automatique (Nuit 21h–07h)", "Nuit AMOLED (Doux)", "Jour (Lumineux)"))
            setSelection(ClockPrefs.dayNightMode(this@MainActivity))
        }
        val colSpin = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, ClockPrefs.COLORS.map { it.first })
            setSelection(ClockPrefs.colorIdx(this@MainActivity))
        }
        val citySpin = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, ClockPrefs.CITIES.map { it.name })
            setSelection(ClockPrefs.cityIdx(this@MainActivity))
        }
        panel.addView(TextView(this).apply { text = "Mode Jour / Nuit :"; setPadding(0, 14, 0, 4) }); panel.addView(dnSpin)
        panel.addView(TextView(this).apply { text = "Couleur :"; setPadding(0, 12, 0, 4) }); panel.addView(colSpin)
        panel.addView(TextView(this).apply { text = "Ville Météo :"; setPadding(0, 12, 0, 4) }); panel.addView(citySpin)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Personnaliser EcoClock")
            .setView(ScrollView(this).apply { addView(panel) })
            .setPositiveButton("Appliquer") { _, _ ->
                ClockPrefs.setDayNightMode(this, dnSpin.selectedItemPosition)
                ClockPrefs.setColorIdx(this, colSpin.selectedItemPosition)
                ClockPrefs.setCityIdx(this, citySpin.selectedItemPosition)
                applyScreenFlags()
                ClockPrefs.refreshWeatherAsync(this, true) { txt -> runOnUiThread { tvWeather.text = txt } }
                handler.removeCallbacks(ticker); handler.post(ticker)
                ClockWidgetProvider.triggerUpdate(this)
            }
            .setNeutralButton("Économiseur d'écran") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_DREAM_SETTINGS)) } catch (_: Exception) {}
            }
            .show()
    }
}

class NightDreamService : DreamService() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tvTime: TextView
    private lateinit var tvBat: TextView
    private lateinit var tvWx: TextView
    private lateinit var box: LinearLayout

    private val tick = object : Runnable {
        override fun run() {
            tvTime.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
            tvTime.setTextColor(ClockPrefs.clockColor(this@NightDreamService, true))
            if (ClockPrefs.showBattery(this@NightDreamService)) {
                tvBat.visibility = View.VISIBLE
                val (bTxt, bCol) = ClockPrefs.getBatteryTextAndColor(this@NightDreamService)
                tvBat.text = bTxt; tvBat.setTextColor(bCol)
            } else tvBat.visibility = View.GONE
            tvWx.visibility = if (ClockPrefs.showWeather(this@NightDreamService)) View.VISIBLE else View.GONE
            tvWx.text = ClockPrefs.getCachedWeather(this@NightDreamService)
            val m = Calendar.getInstance().get(Calendar.MINUTE)
            box.translationX = ((m % 5) - 2) * 8f; box.translationY = (((m / 5) % 5) - 2) * 8f
            handler.postDelayed(this, 60000L - (System.currentTimeMillis() % 60000L))
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false; isFullscreen = true; isScreenBright = false
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Color.BLACK) }
        tvTime = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 72f); typeface = Typeface.create("sans-serif-light", Typeface.BOLD); alpha = 0.72f }
        tvBat = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); alpha = 0.72f; setPadding(0, 16, 0, 4) }
        tvWx = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(Color.parseColor("#38BDF8")); alpha = 0.65f }
        box.addView(tvTime); box.addView(tvBat); box.addView(tvWx)
        setContentView(box)
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); ClockPrefs.refreshWeatherAsync(this) {}; handler.post(tick) }
    override fun onDreamingStopped() { super.onDreamingStopped(); handler.removeCallbacks(tick) }
}

class ClockWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = updateAll(context, manager, ids)

    companion object {
        fun triggerUpdate(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, ClockWidgetProvider::class.java))
            if (ids.isNotEmpty()) updateAll(ctx, mgr, ids)
        }

        fun updateAll(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
            val now = Date(); val night = ClockPrefs.isNightNow(ctx)
            val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
            val dateStr = SimpleDateFormat("EEE dd MMM", Locale.FRENCH).format(now).replaceFirstChar { it.uppercase() }
            val (batStr, batCol) = ClockPrefs.getBatteryTextAndColor(ctx)
            val wxStr = ClockPrefs.getCachedWeather(ctx)
            val pi = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

            ids.forEach { id ->
                val rv = RemoteViews(ctx.packageName, R.layout.widget_clock)
                rv.setOnClickPendingIntent(R.id.w_root, pi)
                rv.setTextViewText(R.id.w_time, timeStr)
                rv.setTextColor(R.id.w_time, ClockPrefs.clockColor(ctx, night))
                rv.setViewVisibility(R.id.w_date, if (ClockPrefs.showDate(ctx)) View.VISIBLE else View.GONE)
                rv.setTextViewText(R.id.w_date, dateStr)
                rv.setViewVisibility(R.id.w_battery, if (ClockPrefs.showBattery(ctx)) View.VISIBLE else View.GONE)
                rv.setTextViewText(R.id.w_battery, batStr); rv.setTextColor(R.id.w_battery, batCol)
                rv.setViewVisibility(R.id.w_weather, if (ClockPrefs.showWeather(ctx)) View.VISIBLE else View.GONE)
                rv.setTextViewText(R.id.w_weather, wxStr)
                mgr.updateAppWidget(id, rv)
            }
        }
    }
}
