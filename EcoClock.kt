package com.ecoclock.app

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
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
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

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
        "Blanc Pur" to "#FFFFFF",
        "Bleu Cyan" to "#38BDF8",
        "Ambre Doux" to "#FBBF24",
        "Vert Menthe" to "#34D399",
        "Corail Nuit" to "#FB7185"
    )

    val STYLES = listOf(
        "Digitale Moderne",
        "Digitale Fine",
        "Horloge LED (7-Segments)",
        "Horloge à Molette (Flip)",
        "Horloge Analogique"
    )

    private fun p(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun showSeconds(ctx: Context) = p(ctx).getBoolean("sec", false)
    fun setShowSeconds(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("sec", v).apply()
    fun blinkColon(ctx: Context) = p(ctx).getBoolean("blink", true)
    fun setBlinkColon(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("blink", v).apply()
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

    fun styleIdx(ctx: Context) = p(ctx).getInt("style_idx", 0).coerceIn(0, STYLES.lastIndex)
    fun setStyleIdx(ctx: Context, v: Int) = p(ctx).edit().putInt("style_idx", v).apply()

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
        return if (night && dayNightMode(ctx) == 0 && colorIdx(ctx) == 0) {
            Color.parseColor("#FFB347")
        } else {
            Color.parseColor(COLORS[colorIdx(ctx)].second)
        }
    }

    fun getBatteryInfo(ctx: Context): Triple<Int, Boolean, Int> {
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
        return Triple(pct, charging, col)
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

// === ICÔNE BATTERIE VECTORIELLE HAUTE VISIBILITÉ ===
class BatteryIconView(ctx: Context) : View(ctx) {
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bodyRect = RectF()
    private val fillRect = RectF()
    private val capRect = RectF()

    var pct = 100
    var tint = Color.parseColor("#34D399")

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val d = resources.displayMetrics.density
        setMeasuredDimension((40f * d).toInt(), (21f * d).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val sw = 2.2f * d
        val capW = 3.5f * d
        val bodyW = width - capW - sw

        strokePaint.color = tint
        strokePaint.strokeWidth = sw
        fillPaint.color = tint

        bodyRect.set(sw / 2f, sw / 2f, bodyW, height - sw / 2f)
        canvas.drawRoundRect(bodyRect, 4f * d, 4f * d, strokePaint)

        // Borne droite de la pile
        val capH = height * 0.44f
        capRect.set(bodyW + sw * 0.3f, (height - capH) / 2f, width.toFloat(), (height + capH) / 2f)
        canvas.drawRoundRect(capRect, 1.5f * d, 1.5f * d, fillPaint)

        // Remplissage intérieur proportionnel au %
        val pad = sw * 1.3f
        val innerMaxW = (bodyRect.width() - pad * 2f).coerceAtLeast(0f)
        val fillW = innerMaxW * (pct.coerceIn(0, 100) / 100f)
        if (fillW > 0f) {
            fillRect.set(bodyRect.left + pad, bodyRect.top + pad, bodyRect.left + pad + fillW, bodyRect.bottom - pad)
            canvas.drawRoundRect(fillRect, 2f * d, 2f * d, fillPaint)
        }
    }
}

// === VUE HORLOGE MULTI-STYLES ===
class ClockDisplayView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val segMasks = intArrayOf(0x7E, 0x30, 0x6D, 0x79, 0x33, 0x5B, 0x5F, 0x70, 0x7F, 0x7B)

    var styleIdx = 0
    var mainColor = Color.WHITE
    var nightMode = false
    var showSeconds = false
    var blinkColon = true

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val desiredH = if (styleIdx == 4) (220f * resources.displayMetrics.density).toInt()
                       else (135f * resources.displayMetrics.density).toInt()
        setMeasuredDimension(w, resolveSize(desiredH, heightMeasureSpec))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cal = Calendar.getInstance()
        val hh = String.format(Locale.US, "%02d", cal.get(Calendar.HOUR_OF_DAY))
        val mm = String.format(Locale.US, "%02d", cal.get(Calendar.MINUTE))
        val ssInt = cal.get(Calendar.SECOND)
        val ss = String.format(Locale.US, "%02d", ssInt)
        val colonVisible = !blinkColon || (ssInt % 2 == 0)

        paint.color = mainColor
        paint.alpha = if (nightMode) 205 else 255

        when (styleIdx) {
            0, 1 -> drawDigital(canvas, hh, mm, ss, colonVisible, styleIdx == 1)
            2 -> drawLed7Segment(canvas, hh, mm, ss, colonVisible)
            3 -> drawFlipWheel(canvas, hh, mm, ss, colonVisible)
            4 -> drawAnalog(canvas, cal)
        }
    }

    private fun drawDigital(canvas: Canvas, hh: String, mm: String, ss: String, colonOn: Boolean, thin: Boolean) {
        val w = width.toFloat(); val h = height.toFloat()
        paint.typeface = if (thin) Typeface.create("sans-serif-thin", Typeface.NORMAL)
                         else Typeface.create("sans-serif-medium", Typeface.BOLD)
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = min(w * 0.22f, h * 0.68f)

        val wHH = paint.measureText(hh); val wCol = paint.measureText(":"); val wMM = paint.measureText(mm)
        val secPaint = Paint(paint).apply { textSize = paint.textSize * 0.34f; alpha = if (nightMode) 165 else 210 }
        val wSS = if (showSeconds) secPaint.measureText(" $ss") else 0f

        var x = (w - (wHH + wCol + wMM + wSS)) / 2f
        val y = h / 2f - (paint.descent() + paint.ascent()) / 2f

        canvas.drawText(hh, x, y, paint); x += wHH
        val savedAlpha = paint.alpha
        paint.alpha = if (colonOn) savedAlpha else 28
        canvas.drawText(":", x, y, paint); x += wCol
        paint.alpha = savedAlpha
        canvas.drawText(mm, x, y, paint); x += wMM
        if (showSeconds) canvas.drawText(" $ss", x, y, secPaint)
    }

    private fun drawLed7Segment(canvas: Canvas, hh: String, mm: String, ss: String, colonOn: Boolean) {
        val w = width.toFloat(); val h = height.toFloat()
        val digitH = min(h * 0.72f, w * 0.24f)
        val digitW = digitH * 0.54f; val gap = digitW * 0.22f; val colW = digitW * 0.36f
        val secH = digitH * 0.36f; val secW = secH * 0.54f
        val secBlockW = if (showSeconds) gap + secW * 2 + gap * 0.6f else 0f

        var x = (w - (digitW * 4 + gap * 2 + colW + gap * 1.4f + secBlockW)) / 2f
        val y = (h - digitH) / 2f

        ghostPaint.color = mainColor; ghostPaint.alpha = 22; ghostPaint.style = Paint.Style.FILL
        paint.style = Paint.Style.FILL

        draw7Seg(canvas, hh[0] - '0', x, y, digitW, digitH); x += digitW + gap
        draw7Seg(canvas, hh[1] - '0', x, y, digitW, digitH); x += digitW + gap * 0.7f

        val dotR = digitW * 0.11f; val cx = x + colW / 2f
        val cPaint = if (colonOn) paint else ghostPaint
        canvas.drawCircle(cx, y + digitH * 0.33f, dotR, cPaint)
        canvas.drawCircle(cx, y + digitH * 0.67f, dotR, cPaint)
        x += colW + gap * 0.7f

        draw7Seg(canvas, mm[0] - '0', x, y, digitW, digitH); x += digitW + gap
        draw7Seg(canvas, mm[1] - '0', x, y, digitW, digitH); x += digitW

        if (showSeconds) {
            val sy = y + digitH - secH; x += gap * 0.9f
            draw7Seg(canvas, ss[0] - '0', x, sy, secW, secH); x += secW + gap * 0.45f
            draw7Seg(canvas, ss[1] - '0', x, sy, secW, secH)
        }
    }

    private fun draw7Seg(canvas: Canvas, num: Int, x: Float, y: Float, w: Float, h: Float) {
        val mask = segMasks[num.coerceIn(0, 9)]
        val t = w * 0.18f; val halfH = h / 2f
        val segs = arrayOf(
            RectF(x + t, y, x + w - t, y + t),
            RectF(x + w - t, y + t * 0.6f, x + w, y + halfH - t * 0.4f),
            RectF(x + w - t, y + halfH + t * 0.4f, x + w, y + h - t * 0.6f),
            RectF(x + t, y + h - t, x + w - t, y + h),
            RectF(x, y + halfH + t * 0.4f, x + t, y + h - t * 0.6f),
            RectF(x, y + t * 0.6f, x + t, y + halfH - t * 0.4f),
            RectF(x + t, y + halfH - t / 2f, x + w - t, y + halfH + t / 2f)
        )
        for (i in 0..6) {
            val on = (mask and (1 shl (6 - i))) != 0
            canvas.drawRoundRect(segs[i], t * 0.4f, t * 0.4f, if (on) paint else ghostPaint)
        }
    }

    private fun drawFlipWheel(canvas: Canvas, hh: String, mm: String, ss: String, colonOn: Boolean) {
        val w = width.toFloat(); val h = height.toFloat()
        val boxH = min(h * 0.78f, w * 0.28f); val boxW = boxH * 1.15f; val gap = boxW * 0.16f
        val secBoxW = if (showSeconds) gap + boxW * 0.52f else 0f
        val startX = (w - (boxW * 2 + gap + secBoxW)) / 2f; val top = (h - boxH) / 2f

        cardPaint.color = if (nightMode) Color.parseColor("#0D131F") else Color.parseColor("#111C2E")
        linePaint.color = Color.BLACK; linePaint.strokeWidth = 3f
        paint.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER

        fun drawTile(txt: String, tx: Float, ty: Float, tw: Float, th: Float, tSize: Float) {
            rect.set(tx, ty, tx + tw, ty + th)
            canvas.drawRoundRect(rect, 18f, 18f, cardPaint)
            paint.textSize = tSize
            canvas.drawText(txt, tx + tw / 2f, ty + th / 2f - (paint.descent() + paint.ascent()) / 2f, paint)
            canvas.drawLine(tx + 4f, ty + th / 2f, tx + tw - 4f, ty + th / 2f, linePaint)
        }

        drawTile(hh, startX, top, boxW, boxH, boxH * 0.62f)
        drawTile(mm, startX + boxW + gap, top, boxW, boxH, boxH * 0.62f)

        paint.alpha = if (colonOn) (if (nightMode) 200 else 255) else 28
        val cx = startX + boxW + gap / 2f
        canvas.drawCircle(cx, top + boxH * 0.36f, 4.5f, paint)
        canvas.drawCircle(cx, top + boxH * 0.64f, 4.5f, paint)
        paint.alpha = if (nightMode) 205 else 255

        if (showSeconds) {
            val sw = boxW * 0.48f; val sh = boxH * 0.46f
            drawTile(ss, startX + boxW * 2 + gap * 1.6f, top + boxH - sh, sw, sh, sh * 0.60f)
        }
    }

    private fun drawAnalog(canvas: Canvas, cal: Calendar) {
        val cx = width / 2f; val cy = height / 2f; val r = min(width, height) * 0.42f
        val dialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = mainColor; alpha = if (nightMode) 90 else 140 }
        canvas.drawCircle(cx, cy, r, dialPaint)

        for (i in 0 until 12) {
            val ang = Math.toRadians((i * 30 - 90).toDouble())
            val inner = if (i % 3 == 0) r * 0.80f else r * 0.88f
            dialPaint.strokeWidth = if (i % 3 == 0) 5f else 2.5f
            canvas.drawLine(cx + cos(ang).toFloat() * inner, cy + sin(ang).toFloat() * inner, cx + cos(ang).toFloat() * r * 0.96f, cy + sin(ang).toFloat() * r * 0.96f, dialPaint)
        }

        val min = cal.get(Calendar.MINUTE); val hr = (cal.get(Calendar.HOUR) + min / 60f); val sec = cal.get(Calendar.SECOND)
        val handPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = mainColor; strokeCap = Paint.Cap.ROUND; alpha = if (nightMode) 210 else 255 }
        val hrAng = Math.toRadians((hr * 30f - 90f).toDouble())
        handPaint.strokeWidth = 9f; canvas.drawLine(cx, cy, cx + cos(hrAng).toFloat() * r * 0.52f, cy + sin(hrAng).toFloat() * r * 0.52f, handPaint)
        val minAng = Math.toRadians((min * 6f - 90f).toDouble())
        handPaint.strokeWidth = 6f; canvas.drawLine(cx, cy, cx + cos(minAng).toFloat() * r * 0.76f, cy + sin(minAng).toFloat() * r * 0.76f, handPaint)

        if (showSeconds) {
            val secAng = Math.toRadians((sec * 6f - 90f).toDouble())
            handPaint.color = Color.parseColor("#FB7185"); handPaint.strokeWidth = 3f
            canvas.drawLine(cx, cy, cx + cos(secAng).toFloat() * r * 0.84f, cy + sin(secAng).toFloat() * r * 0.84f, handPaint)
        }
        paint.style = Paint.Style.FILL; canvas.drawCircle(cx, cy, 8f, paint)
    }
}

// === 1. ÉCRAN PRINCIPAL / VERROUILLAGE & CHEVET ===
class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var clockBox: LinearLayout
    private lateinit var clockView: ClockDisplayView
    private lateinit var tvDate: TextView
    private lateinit var batRow: LinearLayout
    private lateinit var batIcon: BatteryIconView
    private lateinit var tvBattery: TextView
    private lateinit var tvWeather: TextView
    private lateinit var btnGear: TextView
    private lateinit var btnDayNight: TextView

    private val batReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { updateClockUI() }
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateClockUI()
            val needSecondTick = ClockPrefs.showSeconds(this@MainActivity) || ClockPrefs.blinkColon(this@MainActivity)
            val delay = if (needSecondTick) 1000L - (System.currentTimeMillis() % 1000L)
                        else 60000L - (System.currentTimeMillis() % 60000L)
            handler.postDelayed(this, delay.coerceAtLeast(200L))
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
        clockBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(24, 24, 24, 24) }

        clockView = ClockDisplayView(this)
        tvDate = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); setTextColor(Color.parseColor("#94A3B8")); gravity = Gravity.CENTER; setPadding(0, 6, 0, 16) }

        // Batterie claire et très visible : icône pile vectorielle + gros pourcentage (sans ligne dessous)
        batRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, 4, 0, 6) }
        batIcon = BatteryIconView(this)
        tvBattery = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding((10f * resources.displayMetrics.density).toInt(), 0, 0, 0)
        }
        batRow.addView(batIcon)
        batRow.addView(tvBattery)

        tvWeather = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f); setTextColor(Color.parseColor("#38BDF8")); gravity = Gravity.CENTER; setPadding(0, 12, 0, 0) }

        clockBox.addView(clockView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        clockBox.addView(tvDate)
        clockBox.addView(batRow)
        clockBox.addView(tvWeather)
        root.addView(clockBox, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val btnSize = (46f * resources.displayMetrics.density).toInt()
        val margin = (18f * resources.displayMetrics.density).toInt()
        fun makeCircleBtn(icon: String): TextView {
            return TextView(this).apply {
                text = icon; setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f); gravity = Gravity.CENTER; setTextColor(Color.WHITE)
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#26FFFFFF")); setStroke(2, Color.parseColor("#33FFFFFF")) }
            }
        }

        btnGear = makeCircleBtn("⚙").apply { setOnClickListener { openCustomizer() } }
        btnDayNight = makeCircleBtn("🌙").apply {
            setOnClickListener {
                val next = if (ClockPrefs.isNightNow(this@MainActivity)) 2 else 1
                ClockPrefs.setDayNightMode(this@MainActivity, next)
                applyScreenFlags(); updateClockUI(); ClockWidgetProvider.triggerUpdate(this@MainActivity)
            }
        }

        root.addView(btnGear, FrameLayout.LayoutParams(btnSize, btnSize, Gravity.BOTTOM or Gravity.END).apply { setMargins(margin, margin, margin, margin) })
        root.addView(btnDayNight, FrameLayout.LayoutParams(btnSize, btnSize, Gravity.BOTTOM or Gravity.START).apply { setMargins(margin, margin, margin, margin) })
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
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(batReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(batReceiver, filter)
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
        val night = ClockPrefs.isNightNow(this)
        val lp = window.attributes
        lp.screenBrightness = if (night) 0.05f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
        btnGear.alpha = if (night) 0.35f else 0.75f
        btnDayNight.alpha = if (night) 0.35f else 0.75f
        btnDayNight.text = if (night) "🌙" else "☀️"
    }

    private fun updateClockUI() {
        val now = Date(); val night = ClockPrefs.isNightNow(this)
        val newStyle = ClockPrefs.styleIdx(this)
        if (clockView.styleIdx != newStyle) { clockView.styleIdx = newStyle; clockView.requestLayout() }
        clockView.mainColor = ClockPrefs.clockColor(this, night)
        clockView.nightMode = night
        clockView.showSeconds = ClockPrefs.showSeconds(this)
        clockView.blinkColon = ClockPrefs.blinkColon(this)
        clockView.invalidate()

        tvDate.visibility = if (ClockPrefs.showDate(this)) View.VISIBLE else View.GONE
        tvDate.text = SimpleDateFormat("EEE dd MMM yyyy", Locale.FRENCH).format(now).replaceFirstChar { it.uppercase() }
        tvDate.alpha = if (night) 0.65f else 1.0f

        if (ClockPrefs.showBattery(this)) {
            batRow.visibility = View.VISIBLE
            val (pct, charging, col) = ClockPrefs.getBatteryInfo(this)
            batIcon.pct = pct; batIcon.tint = col; batIcon.invalidate()
            tvBattery.text = "$pct%${if (charging) " ⚡" else ""}"
            tvBattery.setTextColor(col)
            batRow.alpha = if (night) 0.80f else 1.0f
        } else batRow.visibility = View.GONE

        tvWeather.visibility = if (ClockPrefs.showWeather(this)) View.VISIBLE else View.GONE
        tvWeather.text = ClockPrefs.getCachedWeather(this); tvWeather.alpha = if (night) 0.72f else 1.0f

        val min = Calendar.getInstance().get(Calendar.MINUTE)
        clockBox.translationX = ((min % 5) - 2) * 5f
        clockBox.translationY = (((min / 5) % 5) - 2) * 5f
    }

    private fun openCustomizer() {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 28, 48, 12) }
        fun addToggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
            panel.addView(Switch(this).apply { text = label; isChecked = checked; setPadding(0, 12, 0, 12); setOnCheckedChangeListener { _, v -> onChange(v) } })
        }
        addToggle("Clignotement des deux points (:)", ClockPrefs.blinkColon(this)) { ClockPrefs.setBlinkColon(this, it) }
        addToggle("Afficher les Secondes (en petit)", ClockPrefs.showSeconds(this)) { ClockPrefs.setShowSeconds(this, it) }
        addToggle("Afficher la Batterie (%)", ClockPrefs.showBattery(this)) { ClockPrefs.setShowBattery(this, it) }
        addToggle("Afficher la Date", ClockPrefs.showDate(this)) { ClockPrefs.setShowDate(this, it) }
        addToggle("Afficher la Météo & Temp.", ClockPrefs.showWeather(this)) { ClockPrefs.setShowWeather(this, it) }
        addToggle("Garder l'écran allumé", ClockPrefs.keepScreenOn(this)) { ClockPrefs.setKeepScreenOn(this, it) }

        val styleSpin = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, ClockPrefs.STYLES); setSelection(ClockPrefs.styleIdx(this@MainActivity)) }
        val colSpin = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, ClockPrefs.COLORS.map { it.first }); setSelection(ClockPrefs.colorIdx(this@MainActivity)) }
        val dnSpin = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Automatique (Nuit 21h–07h)", "Nuit AMOLED", "Jour")); setSelection(ClockPrefs.dayNightMode(this@MainActivity)) }
        val citySpin = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, ClockPrefs.CITIES.map { it.name }); setSelection(ClockPrefs.cityIdx(this@MainActivity)) }

        panel.addView(TextView(this).apply { text = "Style d'horloge (5 choix) :"; setPadding(0, 14, 0, 4) }); panel.addView(styleSpin)
        panel.addView(TextView(this).apply { text = "Couleur (5 choix) :"; setPadding(0, 12, 0, 4) }); panel.addView(colSpin)
        panel.addView(TextView(this).apply { text = "Mode Jour / Nuit :"; setPadding(0, 12, 0, 4) }); panel.addView(dnSpin)
        panel.addView(TextView(this).apply { text = "Ville Météo :"; setPadding(0, 12, 0, 4) }); panel.addView(citySpin)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Paramètres EcoClock")
            .setView(ScrollView(this).apply { addView(panel) })
            .setPositiveButton("Appliquer") { _, _ ->
                ClockPrefs.setStyleIdx(this, styleSpin.selectedItemPosition)
                ClockPrefs.setColorIdx(this, colSpin.selectedItemPosition)
                ClockPrefs.setDayNightMode(this, dnSpin.selectedItemPosition)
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
    private lateinit var clockView: ClockDisplayView
    private lateinit var batRow: LinearLayout
    private lateinit var batIcon: BatteryIconView
    private lateinit var tvBat: TextView
    private lateinit var tvWx: TextView
    private lateinit var box: LinearLayout

    private val tick = object : Runnable {
        override fun run() {
            clockView.styleIdx = ClockPrefs.styleIdx(this@NightDreamService)
            clockView.mainColor = ClockPrefs.clockColor(this@NightDreamService, true)
            clockView.nightMode = true
            clockView.showSeconds = ClockPrefs.showSeconds(this@NightDreamService)
            clockView.blinkColon = ClockPrefs.blinkColon(this@NightDreamService)
            clockView.invalidate()

            if (ClockPrefs.showBattery(this@NightDreamService)) {
                batRow.visibility = View.VISIBLE
                val (pct, chg, col) = ClockPrefs.getBatteryInfo(this@NightDreamService)
                batIcon.pct = pct; batIcon.tint = col; batIcon.invalidate()
                tvBat.text = "$pct%${if (chg) " ⚡" else ""}"; tvBat.setTextColor(col)
            } else batRow.visibility = View.GONE

            tvWx.visibility = if (ClockPrefs.showWeather(this@NightDreamService)) View.VISIBLE else View.GONE
            tvWx.text = ClockPrefs.getCachedWeather(this@NightDreamService)
            val m = Calendar.getInstance().get(Calendar.MINUTE)
            box.translationX = ((m % 5) - 2) * 8f; box.translationY = (((m / 5) % 5) - 2) * 8f
            val delay = if (ClockPrefs.showSeconds(this@NightDreamService) || ClockPrefs.blinkColon(this@NightDreamService)) 1000L else 60000L
            handler.postDelayed(this, delay)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false; isFullscreen = true; isScreenBright = false
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Color.BLACK) }
        clockView = ClockDisplayView(this)
        batRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; alpha = 0.78f; setPadding(0, 14, 0, 6) }
        batIcon = BatteryIconView(this)
        tvBat = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f); typeface = Typeface.DEFAULT_BOLD; setPadding((8f * resources.displayMetrics.density).toInt(), 0, 0, 0) }
        batRow.addView(batIcon); batRow.addView(tvBat)
        tvWx = TextView(this).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTextColor(Color.parseColor("#38BDF8")); alpha = 0.65f }
        box.addView(clockView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        box.addView(batRow); box.addView(tvWx)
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
            val (pct, chg, batCol) = ClockPrefs.getBatteryInfo(ctx)
            val batStr = "$pct%${if (chg) " ⚡" else ""}"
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
