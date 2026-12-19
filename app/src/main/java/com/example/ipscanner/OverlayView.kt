package com.example.ipscanner

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    enum class State { NEW, KNOWN, PENDING }

    data class Box(val rect: Rect, val state: State)

    private var boxes: List<Box> = emptyList()
    private var imgW = 1
    private var imgH = 1

    private val newStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 8f; color = Color.RED
    }
    private val newFill = Paint().apply {
        style = Paint.Style.FILL; color = Color.argb(70, 255, 0, 0)
    }
    private val knownStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.rgb(0, 200, 83)
    }
    private val pendingStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.YELLOW
    }
    private val labelBg = Paint().apply { style = Paint.Style.FILL; color = Color.RED }
    private val labelText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 36f; isFakeBoldText = true
    }
    private val dotFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = Color.RED
    }
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f; color = Color.WHITE
    }

    fun setData(newBoxes: List<Box>, w: Int, h: Int) {
        boxes = newBoxes
        imgW = if (w > 0) w else 1
        imgH = if (h > 0) h else 1
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = minOf(width.toFloat() / imgW, height.toFloat() / imgH)
        val dx = (width - imgW * s) / 2f
        val dy = (height - imgH * s) / 2f

        for (b in boxes) {
            val r = RectF(
                b.rect.left * s + dx, b.rect.top * s + dy,
                b.rect.right * s + dx, b.rect.bottom * s + dy
            )
            when (b.state) {
                State.NEW -> {
                    canvas.drawRect(r, newFill)
                    canvas.drawRect(r, newStroke)

                    // Satır yanında kırmızı işaret (ekran dışına taşmasın diye sınırlı)
                    val cx = minOf(r.right + 26f, width - 22f)
                    val cy = (r.top + r.bottom) / 2f
                    canvas.drawCircle(cx, cy, 16f, dotFill)
                    canvas.drawCircle(cx, cy, 16f, dotRing)

                    val label = "YENİ"
                    val tw = labelText.measureText(label)
                    val top = (r.top - 44f).coerceAtLeast(0f)
                    canvas.drawRect(r.left, top, r.left + tw + 16f, top + 44f, labelBg)
                    canvas.drawText(label, r.left + 8f, top + 34f, labelText)
                }
                State.KNOWN -> canvas.drawRect(r, knownStroke)
                State.PENDING -> canvas.drawRect(r, pendingStroke)
            }
        }
    }
}
