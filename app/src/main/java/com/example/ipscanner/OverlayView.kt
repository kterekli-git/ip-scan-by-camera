package com.example.ipscanner

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    enum class State { NEW, KNOWN, PENDING }

    // ux, uy: satırın okuma yönü (görüntü koordinatlarında birim vektör)
    // showFrame / showDot: ayarlara göre çerçeve ve noktanın çizilip çizilmeyeceği
    data class Box(
        val rect: Rect, val state: State, val ip: String, val checked: Boolean,
        val ux: Float = 1f, val uy: Float = 0f,
        val showFrame: Boolean = true, val showDot: Boolean = true
    )

    // Satıra dokunulunca çağrılır (IP kontrol edildi/edilmedi geçişi için)
    var onTap: ((String) -> Unit)? = null

    // Nokta rengi her çizimde bu işlevden okunur; böylece kontrol durumu değişince eski renk kalmaz
    var checkedLookup: ((String) -> Boolean)? = null
    private fun isChecked(b: Box): Boolean = checkedLookup?.invoke(b.ip) ?: b.checked

    // Ekran taramasında çerçeve metnin biraz dışına çizilir ve dolgu kullanılmaz,
    // böylece çizim bir sonraki okumayı bozmaz
    var screenMode = false

    private var boxes: List<Box> = emptyList()
    private var imgW = 1
    private var imgH = 1
    private var showLabel = false
    private var debugText = false
    private var dotPlacement = 0

    private val density = resources.displayMetrics.density

    private val newStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 8f; color = AppSettings.DEF_NEW_FRAME
    }
    private val newFill = Paint().apply {
        style = Paint.Style.FILL; color = Color.argb(70, 255, 0, 0)
    }
    private val knownStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = AppSettings.DEF_KNOWN_FRAME
    }
    private val pendingStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.YELLOW
    }
    private val labelBg = Paint().apply {
        style = Paint.Style.FILL; color = AppSettings.DEF_NEW_FRAME
    }
    private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 36f; isFakeBoldText = true
    }
    private val dotUnchecked = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = AppSettings.DEF_DOT_UNCHECKED
    }
    private val dotChecked = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = AppSettings.DEF_DOT_CHECKED
    }
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE
    }

    /** Renkleri ve yazı görünürlüğünü ayarlardan uygula. */
    fun applySettings(s: AppSettings) {
        val nc = s.newFrameColor
        newStroke.color = nc
        newFill.color = Color.argb(70, Color.red(nc), Color.green(nc), Color.blue(nc))
        labelBg.color = nc
        knownStroke.color = s.knownFrameColor
        dotUnchecked.color = s.dotUncheckedColor
        dotChecked.color = s.dotCheckedColor
        showLabel = s.showNewLabel
        debugText = s.debugText
        dotPlacement = s.dotPlacement
        invalidate()
    }

    fun setData(newBoxes: List<Box>, w: Int, h: Int) {
        boxes = newBoxes
        imgW = if (w > 0) w else 1
        imgH = if (h > 0) h else 1
        invalidate()
    }

    private fun toViewRect(r: Rect): RectF {
        val s = minOf(width.toFloat() / imgW, height.toFloat() / imgH)
        val dx = (width - imgW * s) / 2f
        val dy = (height - imgH * s) / 2f
        return RectF(r.left * s + dx, r.top * s + dy, r.right * s + dx, r.bottom * s + dy)
    }

    private fun dotPos(r: RectF, b: Box): FloatArray {
        val cx0 = (r.left + r.right) / 2f
        val cy0 = (r.top + r.bottom) / 2f
        var cx: Float
        var cy: Float
        if (dotPlacement == 2) {
            // Ekrana göre çerçevenin sağı
            cx = r.right + 26f
            cy = cy0
        } else {
            // Yazı yönünde satırın sonu (0) ya da başı (1)
            val half = abs(b.ux) * r.width() / 2f + abs(b.uy) * r.height() / 2f
            val sign = if (dotPlacement == 0) 1f else -1f
            cx = cx0 + sign * b.ux * (half + 26f)
            cy = cy0 + sign * b.uy * (half + 26f)
        }
        cx = cx.coerceIn(22f, width - 22f)
        cy = cy.coerceIn(22f, height - 22f)
        return floatArrayOf(cx, cy)
    }

    private fun boxViewRect(b: Box): RectF {
        var r = toViewRect(b.rect)
        if (screenMode) {
            val pad = 6f * density
            r = RectF(r.left - pad, r.top - pad, r.right + pad, r.bottom + pad)
        }
        return r
    }

    /** Görünen noktaların (IP, x, y) listesi; ekran taramasında dokunma pencereleri için. */
    fun dotTargets(): List<Triple<String, Float, Float>> {
        val out = ArrayList<Triple<String, Float, Float>>()
        for (b in boxes) {
            if (!b.showDot || b.state == State.PENDING) continue
            val p = dotPos(boxViewRect(b), b)
            val dup = out.any { it.first == b.ip && abs(it.second - p[0]) < 24f && abs(it.third - p[1]) < 24f }
            if (!dup) out.add(Triple(b.ip, p[0], p[1]))
            if (out.size >= 40) break
        }
        return out
    }

    private fun drawDot(canvas: Canvas, r: RectF, b: Box, radius: Float, paint: Paint) {
        val p = dotPos(r, b)
        val cx = p[0]
        val cy = p[1]
        canvas.drawCircle(cx, cy, radius, paint)
        canvas.drawCircle(cx, cy, radius, dotRing)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (b in boxes) {
            if (!b.showFrame && !b.showDot && !debugText) continue
            var r = toViewRect(b.rect)
            if (screenMode) {
                val pad = 6f * density
                r = RectF(r.left - pad, r.top - pad, r.right + pad, r.bottom + pad)
            }
            if (debugText) {
                val tag = b.ip + (if (isChecked(b)) " ✓" else "") + (if (b.state == State.NEW) " N" else "")
                val tw = labelText.measureText(tag)
                val ty = (r.bottom + 40f).coerceAtMost(height - 4f)
                canvas.drawRect(r.left, ty - 34f, r.left + tw + 12f, ty + 8f, labelBg)
                canvas.drawText(tag, r.left + 6f, ty, labelText)
            }
            when (b.state) {
                State.NEW -> {
                    if (b.showFrame) {
                        if (!screenMode) canvas.drawRect(r, newFill)
                        canvas.drawRect(r, newStroke)
                    }
                    if (b.showDot) {
                        drawDot(canvas, r, b, 16f, if (isChecked(b)) dotChecked else dotUnchecked)
                    }
                    if (b.showFrame && showLabel) {
                        val label = "YENİ"
                        val tw = labelText.measureText(label)
                        val top = (r.top - 44f).coerceAtLeast(0f)
                        canvas.drawRect(r.left, top, r.left + tw + 16f, top + 44f, labelBg)
                        canvas.drawText(label, r.left + 8f, top + 34f, labelText)
                    }
                }
                State.KNOWN -> {
                    if (b.showFrame) canvas.drawRect(r, knownStroke)
                    if (b.showDot) {
                        // Kontrol edilmemiş eski IP daha büyük nokta ile dikkat çeker
                        if (isChecked(b)) drawDot(canvas, r, b, 10f, dotChecked)
                        else drawDot(canvas, r, b, 14f, dotUnchecked)
                    }
                }
                State.PENDING -> {
                    if (b.showFrame) canvas.drawRect(r, pendingStroke)
                }
            }
        }
    }

    // Dokunulan satırı bul: satır genişliği + yukarı/aşağı payı (tcp:// satırı üzerine de basılabilir)
    private fun hit(x: Float, y: Float): String? {
        var best: String? = null
        var bestDist = Float.MAX_VALUE
        val padX = 24f * density
        for (b in boxes) {
            val r = toViewRect(b.rect)
            val padY = maxOf(r.height() * 0.9f, 20f * density)
            val cy = (r.top + r.bottom) / 2f
            val dy = abs(y - cy)
            if (x >= r.left - padX && x <= r.right + padX && dy <= padY + r.height() / 2f) {
                if (dy < bestDist) {
                    bestDist = dy
                    best = b.ip
                }
            }
        }
        return best
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.action) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                val ip = hit(e.x, e.y)
                if (ip != null) {
                    onTap?.invoke(ip)
                    performClick()
                }
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean {
        return super.performClick()
    }
}
