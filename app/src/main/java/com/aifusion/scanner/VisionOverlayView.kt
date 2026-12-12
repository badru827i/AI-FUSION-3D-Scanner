package com.aifusion.scanner

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.aifusion.scanner.vision.VisionBox
import com.aifusion.scanner.vision.VisionFrameResult

/** Lightweight camera overlay for normalized Vision Core results. */
class VisionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textSize = 13f
        isFakeBoldText = true
    }
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    @Volatile private var result: VisionFrameResult? = null
    @Volatile private var sourceWidth = 1
    @Volatile private var sourceHeight = 1

    fun setResult(value: VisionFrameResult, frameWidth: Int, frameHeight: Int) {
        result = value
        sourceWidth = frameWidth.coerceAtLeast(1)
        sourceHeight = frameHeight.coerceAtLeast(1)
        postInvalidate()
    }

    fun clearResult() {
        result = null
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val current = result ?: return
        val sx = width.toFloat() / sourceWidth
        val sy = height.toFloat() / sourceHeight
        val scale = maxOf(sx, sy)
        val renderedWidth = sourceWidth * scale
        val renderedHeight = sourceHeight * scale
        val offsetX = (width - renderedWidth) / 2f
        val offsetY = (height - renderedHeight) / 2f

        fun drawBox(box: VisionBox?, label: String, color: Int) {
            if (box == null) return
            val rect = RectF(
                offsetX + box.left * scale,
                offsetY + box.top * scale,
                offsetX + box.right * scale,
                offsetY + box.bottom * scale
            )
            if (rect.right < 0f || rect.bottom < 0f || rect.left > width || rect.top > height) return
            boxPaint.color = color
            canvas.drawRoundRect(rect, 10f, 10f, boxPaint)
            val textWidth = labelPaint.measureText(label)
            val labelTop = (rect.top - 23f).coerceAtLeast(0f)
            backgroundPaint.color = color
            canvas.drawRoundRect(
                RectF(rect.left, labelTop, rect.left + textWidth + 16f, labelTop + 21f),
                5f, 5f, backgroundPaint
            )
            labelPaint.color = 0xFF101820.toInt()
            canvas.drawText(label, rect.left + 8f, labelTop + 15f, labelPaint)
        }

        current.detections.take(12).forEach {
            drawBox(it.boundingBox, it.label + " " + (it.confidence * 100).toInt() + "%", 0xFF55D68A.toInt())
        }
        current.text.take(8).forEach {
            drawBox(it.boundingBox, "TEXT", 0xFFFFC857.toInt())
        }
        current.barcodes.take(8).forEach {
            drawBox(it.boundingBox, "CODE", 0xFF70A7FF.toInt())
        }
    }
}
