package com.testmicro.usb

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Jauge en arc à segments (vert → jaune → rouge) avec le niveau en dB au centre. */
class ArcMeterView(context: Context) : View(context) {

    private val segments = 22
    private val startAngle = 160f
    private val sweep = 220f
    private val density = resources.displayMetrics.density

    private var level = 0f
    private var peakHold = 0f
    private var peakTime = 0L

    var label: String = "— dB"
        set(value) {
            field = value
            invalidate()
        }

    private val segmentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E2608")
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    /** [value] entre 0 (silence) et 1 (maximum). */
    fun setLevel(value: Float) {
        level = value.coerceIn(0f, 1f)
        val now = SystemClock.elapsedRealtime()
        if (level >= peakHold || now - peakTime > 1200) {
            peakHold = level
            peakTime = now
        }
        invalidate()
    }

    fun reset() {
        level = 0f
        peakHold = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 10 * density
        // L'arc descend de 20° sous l'horizontale de chaque côté : hauteur ≈ 1,34 × rayon.
        val radius = min(width / 2f - pad, (height - 2 * pad) / 1.34f)
        if (radius <= 0) return
        val cx = width / 2f
        val cy = pad + radius
        val inner = radius * 0.74f
        val arcLength = (2 * Math.PI * radius * sweep / 360f / segments).toFloat()
        segmentPaint.strokeWidth = max(3 * density, arcLength * 0.5f)

        val lit = (level * segments).roundToInt()
        val peakIndex = (peakHold * segments).roundToInt() - 1

        for (i in 0 until segments) {
            val angle = Math.toRadians((startAngle + sweep * (i + 0.5f) / segments).toDouble())
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            val on = i < lit || i == peakIndex
            // Turquoise (VU) → or foncé → voyant rouge, comme sur la console.
            val fraction = (i + 1f) / segments
            val color = when {
                fraction <= 0.7f -> VU
                fraction <= 0.88f -> GOLD
                else -> ALERT
            }
            if (on) {
                segmentPaint.color = color
                segmentPaint.setShadowLayer(3 * density, 0f, 0f, color)
            } else {
                segmentPaint.color = OFF
                segmentPaint.clearShadowLayer()
            }
            canvas.drawLine(cx + inner * cosA, cy + inner * sinA, cx + radius * cosA, cy + radius * sinA, segmentPaint)
        }

        textPaint.textSize = radius * 0.42f
        canvas.drawText(label, cx, cy + textPaint.textSize * 0.45f, textPaint)
    }

    private companion object {
        val VU = Color.parseColor("#2F9A85")
        val GOLD = Color.parseColor("#B8962A")
        val ALERT = Color.parseColor("#D8402B")
        val OFF = Color.parseColor("#E6DBB0")
    }
}

/** Onde sonore : barres verticales qui défilent avec l'historique du niveau. */
class WaveformView(context: Context) : View(context) {

    private val bars = 23
    private val history = FloatArray(bars)
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    fun push(value: Float) {
        System.arraycopy(history, 1, history, 0, bars - 1)
        history[bars - 1] = value.coerceIn(0f, 1f)
        invalidate()
    }

    fun reset() {
        history.fill(0f)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        paint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(Color.parseColor("#7CC7B5"), Color.parseColor("#2F9A85"), Color.parseColor("#7CC7B5")),
            null, Shader.TileMode.CLAMP,
        )
        paint.setShadowLayer(3 * density, 0f, 0f, Color.parseColor("#802F9A85"))
    }

    override fun onDraw(canvas: Canvas) {
        val step = width / bars.toFloat()
        paint.strokeWidth = step * 0.5f
        val cy = height / 2f
        val maxAmp = height / 2f - paint.strokeWidth
        for (i in 0 until bars) {
            // Les barres du centre sont un peu plus hautes : forme d'onde plus naturelle.
            val shape = 0.55f + 0.45f * sin(Math.PI * (i + 0.5) / bars).toFloat()
            val amp = max(0.06f, history[i] * shape) * maxAmp
            val x = step * (i + 0.5f)
            canvas.drawLine(x, cy - amp, x, cy + amp, paint)
        }
    }
}

/** Grand badge rond lumineux avec un symbole (✓, ✕, !, …). */
class StatusBadgeView(context: Context) : View(context) {

    enum class Symbol { CHECK, CROSS, BANG, DOTS }

    private var color = Color.GRAY
    private var symbol = Symbol.DOTS
    private val density = resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }
    private val path = Path()

    fun set(color: Int, symbol: Symbol) {
        this.color = color
        this.symbol = symbol
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - 9 * density

        // Disque plein (lisible sur fond clair) entouré d'un anneau crème et d'un léger halo.
        fill.color = color
        fill.setShadowLayer(8 * density, 0f, 0f, Color.argb(120, Color.red(color), Color.green(color), Color.blue(color)))
        canvas.drawCircle(cx, cy, r, fill)

        ring.color = Color.parseColor("#FCFAF0")
        ring.strokeWidth = 3 * density
        ring.clearShadowLayer()
        canvas.drawCircle(cx, cy, r - 4 * density, ring)

        mark.strokeWidth = 5.5f * density
        when (symbol) {
            Symbol.CHECK -> {
                path.reset()
                path.moveTo(cx - 0.42f * r, cy + 0.02f * r)
                path.lineTo(cx - 0.12f * r, cy + 0.32f * r)
                path.lineTo(cx + 0.45f * r, cy - 0.3f * r)
                canvas.drawPath(path, mark)
            }
            Symbol.CROSS -> {
                val d = 0.33f * r
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, mark)
                canvas.drawLine(cx + d, cy - d, cx - d, cy + d, mark)
            }
            Symbol.BANG -> {
                canvas.drawLine(cx, cy - 0.45f * r, cx, cy + 0.08f * r, mark)
                canvas.drawPoint(cx, cy + 0.4f * r, mark)
            }
            Symbol.DOTS -> {
                for (k in -1..1) canvas.drawPoint(cx + k * 0.32f * r, cy, mark)
            }
        }
    }
}
