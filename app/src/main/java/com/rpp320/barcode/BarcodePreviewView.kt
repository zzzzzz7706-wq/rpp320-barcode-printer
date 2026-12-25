package com.rpp320.barcode

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/**
 * Live visual representation of the 72mm RPP320 printhead width showing:
 * - The empty half of the roll vs. the half-width sticker sitting on the GAP sensor side
 * - The active GAP optical sensor badge
 * - The actual ISO Code-128C barcode bars and unique time-based number rendered live.
 */
class BarcodePreviewView(context: Context) : View(context) {

    private var barcodeValue: String = "26122518000001"
    private var sensorSide: Rpp320CommandBuilder.SensorSide =
        Rpp320CommandBuilder.SensorSide.RIGHT_SENSOR
    private var cachedCode: String = ""
    private var cachedModules: BooleanArray = BooleanArray(0)

    private val density = resources.displayMetrics.density

    private val rollBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0B1120")
        style = Paint.Style.FILL
    }
    private val rollStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val emptyZonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#162033")
        style = Paint.Style.FILL
    }
    private val emptyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B")
        textSize = 11f * density
        textAlign = Paint.Align.CENTER
    }
    private val gapLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val stickerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8FAFC")
        style = Paint.Style.FILL
    }
    private val stickerBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val sensorBadgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.FILL
    }
    private val sensorTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#052E16")
        textSize = 10f * density
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val barPaint = Paint().apply {
        color = Color.parseColor("#0F172A")
        style = Paint.Style.FILL
        isAntiAlias = false
    }
    private val codeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        textSize = 12.5f * density
        typeface = Typeface.MONOSPACE
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    private val rect = RectF()

    fun updatePreview(code: String, side: Rpp320CommandBuilder.SensorSide) {
        barcodeValue = code
        sensorSide = side
        if (code != cachedCode && code.isNotEmpty()) {
            cachedModules = try {
                Code128Encoder.encode(code)
            } catch (_: Exception) {
                BooleanArray(0)
            }
            cachedCode = code
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredH = (138 * density).toInt()
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = resolveSize(desiredH, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = 8f * density

        // Outer RPP320 72mm printhead track
        rect.set(pad, pad, w - pad, h - pad)
        canvas.drawRoundRect(rect, 12f * density, 12f * density, rollBgPaint)
        canvas.drawRoundRect(rect, 12f * density, 12f * density, rollStrokePaint)

        val innerLeft = pad + 8f * density
        val innerRight = w - pad - 8f * density
        val innerTop = pad + 18f * density
        val innerBottom = h - pad - 12f * density
        val innerW = innerRight - innerLeft
        val midX = innerLeft + innerW / 2f

        // Dashed GAP sensor seam line across sensor side
        canvas.drawLine(innerLeft, innerTop - 5f * density, innerRight, innerTop - 5f * density, gapLinePaint)

        val stickerLeft: Float
        val stickerRight: Float
        val emptyLeft: Float
        val emptyRight: Float
        var hasEmptyHalf = true

        // Note: Visually looking at the front of RPP320:
        // RIGHT_SENSOR = right side of printer roll; LEFT_SENSOR = left side of printer roll
        when (sensorSide) {
            Rpp320CommandBuilder.SensorSide.RIGHT_SENSOR -> {
                emptyLeft = innerLeft
                emptyRight = midX - 4f * density
                stickerLeft = midX + 2f * density
                stickerRight = innerRight
            }
            Rpp320CommandBuilder.SensorSide.LEFT_SENSOR -> {
                stickerLeft = innerLeft
                stickerRight = midX - 2f * density
                emptyLeft = midX + 4f * density
                emptyRight = innerRight
            }
            Rpp320CommandBuilder.SensorSide.DIRECT_WIDTH -> {
                hasEmptyHalf = false
                val sw = innerW * 0.62f
                stickerLeft = innerLeft + (innerW - sw) / 2f
                stickerRight = stickerLeft + sw
                emptyLeft = 0f
                emptyRight = 0f
            }
        }

        if (hasEmptyHalf) {
            rect.set(emptyLeft, innerTop, emptyRight, innerBottom)
            canvas.drawRoundRect(rect, 8f * density, 8f * density, emptyZonePaint)
            canvas.drawText(
                "نصف فارغ (موجه الورق)",
                (emptyLeft + emptyRight) / 2f,
                (innerTop + innerBottom) / 2f + 4f * density,
                emptyTextPaint
            )
        }

        // Half-width sticker on sensor side
        rect.set(stickerLeft, innerTop, stickerRight, innerBottom)
        canvas.drawRoundRect(rect, 8f * density, 8f * density, stickerPaint)
        canvas.drawRoundRect(rect, 8f * density, 8f * density, stickerBorderPaint)

        // GAP sensor badge at top edge of sticker
        val badgeW = 66f * density
        val badgeH = 15f * density
        val badgeX = when (sensorSide) {
            Rpp320CommandBuilder.SensorSide.RIGHT_SENSOR -> stickerRight - badgeW - 4f * density
            Rpp320CommandBuilder.SensorSide.LEFT_SENSOR -> stickerLeft + 4f * density
            Rpp320CommandBuilder.SensorSide.DIRECT_WIDTH -> (stickerLeft + stickerRight - badgeW) / 2f
        }
        val badgeY = pad + 3f * density
        rect.set(badgeX, badgeY, badgeX + badgeW, badgeY + badgeH)
        canvas.drawRoundRect(rect, 7f * density, 7f * density, sensorBadgePaint)
        canvas.drawText(
            "حساس GAP",
            badgeX + badgeW / 2f,
            badgeY + 11.2f * density,
            sensorTextPaint
        )

        // Draw real Code-128C bars inside the sticker
        val modules = if (cachedModules.isNotEmpty()) {
            cachedModules
        } else {
            try {
                Code128Encoder.encode(barcodeValue).also {
                    cachedModules = it
                    cachedCode = barcodeValue
                }
            } catch (_: Exception) {
                BooleanArray(0)
            }
        }

        val stickerW = stickerRight - stickerLeft
        val stickerH = innerBottom - innerTop
        if (modules.isNotEmpty() && stickerW > 20f) {
            val availW = stickerW - 18f * density
            val modW = (availW / modules.size.toFloat()).coerceAtLeast(1f)
            val totalBarsW = modW * modules.size
            val startX = stickerLeft + (stickerW - totalBarsW) / 2f
            val barTop = innerTop + 10f * density
            val barBottom = innerTop + stickerH - 25f * density

            var idx = 0
            while (idx < modules.size) {
                if (modules[idx]) {
                    var runEnd = idx + 1
                    while (runEnd < modules.size && modules[runEnd]) runEnd++
                    canvas.drawRect(
                        startX + idx * modW,
                        barTop,
                        startX + runEnd * modW,
                        barBottom,
                        barPaint
                    )
                    idx = runEnd
                } else {
                    idx++
                }
            }
        }

        // Draw numeric code centered below bars
        val maxTextSize = (stickerW / (barcodeValue.length * 0.72f)).coerceIn(9.5f * density, 13f * density)
        codeTextPaint.textSize = maxTextSize
        canvas.drawText(
            barcodeValue,
            (stickerLeft + stickerRight) / 2f,
            innerBottom - 7f * density,
            codeTextPaint
        )
    }
}
