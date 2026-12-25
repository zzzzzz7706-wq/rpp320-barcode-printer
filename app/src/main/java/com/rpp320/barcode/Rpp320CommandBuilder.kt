package com.rpp320.barcode

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Command builder tailored specifically for the Rongta RPP320 3-inch mobile label printer:
 * - Resolution: 203 DPI (8 dots / mm)
 * - Max printhead width: 72 mm (576 dots) inside 80 mm paper bay
 * - Supports half-width labels aligned to the GAP sensor side ("الملصقات نص من جهة الحساس")
 * - Supports TSPL (TSC - RPP320 default label mode), CPCL (with GAP-SENSE + FORM),
 *   and ESC/POS Label mode (raster Code-128C + FF gap feed).
 */
object Rpp320CommandBuilder {

    const val DOTS_PER_MM = 8
    const val PRINTHEAD_WIDTH_MM = 72
    const val PRINTHEAD_WIDTH_DOTS = PRINTHEAD_WIDTH_MM * DOTS_PER_MM // 576 dots

    enum class SensorSide(val labelAr: String) {
        /** Half-width roll pushed to the right fixed wall / sensor side (36..72 mm on 72mm head) */
        RIGHT_SENSOR("جهة الحساس — يمين الحوض"),
        /** Half-width roll on the left origin side (0..36 mm on 72mm head) */
        LEFT_SENSOR("جهة الحساس — يسار الحوض (X=0)"),
        /** Direct label width SIZE W mm, H mm without full-head offset */
        DIRECT_WIDTH("مباشر بمقاس الملصق (SIZE W×H)")
    }

    enum class Protocol(val labelAr: String) {
        /** RPP320 factory label command mode (OLED -> Paper Type: Label, Cmd Model: TSC) */
        TSPL("TSPL / TSC (الافتراضي في RPP320)"),
        /** CPCL label mode with explicit GAP-SENSE and FORM */
        CPCL("CPCL (GAP-SENSE)"),
        /** ESC/POS raster label mode with 0x0C FF feed-to-gap when Cmd Model is ESC */
        ESC_LABEL("ESC/POS (وضع الملصقات GAP)")
    }

    data class LabelConfig(
        val labelWidthMm: Int = 38,
        val labelHeightMm: Int = 25,
        val gapMm: Int = 2,
        val xOffsetMm: Int = 0,
        val density: Int = 10,
        val speed: Int = 3,
        val sensorSide: SensorSide = SensorSide.RIGHT_SENSOR,
        val protocol: Protocol = Protocol.TSPL
    )

    data class ComputedLayout(
        val pageWidthMm: Int,
        val pageWidthDots: Int,
        val labelWidthDots: Int,
        val labelHeightDots: Int,
        val zoneStartDots: Int,
        val narrowDots: Int,
        val barcodeWidthDots: Int,
        val barcodeHeightDots: Int,
        val barcodeX: Int,
        val barcodeY: Int,
        val textX: Int,
        val textY: Int
    )

    /**
     * Computes exact dot coordinates so the barcode + human-readable digits are centered cleanly
     * inside the half-width sticker sitting on the GAP sensor side.
     */
    fun computeLayout(code: String, config: LabelConfig): ComputedLayout {
        val safeWidthMm = config.labelWidthMm.coerceIn(22, PRINTHEAD_WIDTH_MM)
        val safeHeightMm = config.labelHeightMm.coerceIn(15, 120)
        val labelWidthDots = safeWidthMm * DOTS_PER_MM
        val labelHeightDots = safeHeightMm * DOTS_PER_MM

        // Effective printable width of a half-width sticker under the 72mm (576-dot) printhead:
        // Note that an 80mm bay has ~4mm unprintable margin on each outer edge, so a 38-40mm roll
        // pushed flush against a side wall exposes ~34-36mm (272-288 dots) under that half of the head.
        val effectiveZoneDots = when (config.sensorSide) {
            SensorSide.RIGHT_SENSOR, SensorSide.LEFT_SENSOR ->
                minOf(labelWidthDots, PRINTHEAD_WIDTH_DOTS / 2 + 16) // ~38mm max zone on half-head
            SensorSide.DIRECT_WIDTH -> labelWidthDots
        }

        val pageWidthMm = when (config.sensorSide) {
            SensorSide.DIRECT_WIDTH -> safeWidthMm
            SensorSide.RIGHT_SENSOR, SensorSide.LEFT_SENSOR -> PRINTHEAD_WIDTH_MM
        }
        val pageWidthDots = pageWidthMm * DOTS_PER_MM

        val zoneStartBase = when (config.sensorSide) {
            SensorSide.RIGHT_SENSOR -> PRINTHEAD_WIDTH_DOTS - effectiveZoneDots
            SensorSide.LEFT_SENSOR -> 0
            SensorSide.DIRECT_WIDTH -> 0
        }
        val zoneStartDots = (zoneStartBase + config.xOffsetMm * DOTS_PER_MM)
            .coerceIn(0, (pageWidthDots - effectiveZoneDots).coerceAtLeast(0))

        val modules = Code128Encoder.moduleCount(code)
        // Prefer crisp 2-dot narrow bars (0.25mm) whenever they fit inside the sticker with >= 2mm quiet zone
        val narrowDots = if (modules * 2 <= effectiveZoneDots - 16) 2 else 1
        val barcodeWidthDots = modules * narrowDots

        val barcodeX = (zoneStartDots + (effectiveZoneDots - barcodeWidthDots) / 2)
            .coerceIn(0, (pageWidthDots - barcodeWidthDots).coerceAtLeast(0))

        // Vertical layout: top margin + barcode bars + gap + 20-dot digits + bottom margin before GAP
        val topMargin = (labelHeightDots * 0.10f).toInt().coerceIn(8, 24)
        val bottomMargin = (labelHeightDots * 0.14f).toInt().coerceIn(12, 32)
        val textHeight = 20
        val textGap = 6
        val barcodeHeightDots = (labelHeightDots - topMargin - bottomMargin - textHeight - textGap)
            .coerceIn(40, 320)
        val barcodeY = topMargin
        val textY = barcodeY + barcodeHeightDots + textGap

        // TSPL Font "2" / CPCL Font 7 is 12 dots wide per ASCII digit
        val charWidthDots = if (code.length * 12 <= effectiveZoneDots - 8) 12 else 8
        val textWidthDots = code.length * charWidthDots
        val textX = (zoneStartDots + (effectiveZoneDots - textWidthDots) / 2)
            .coerceIn(0, (pageWidthDots - textWidthDots).coerceAtLeast(0))

        return ComputedLayout(
            pageWidthMm = pageWidthMm,
            pageWidthDots = pageWidthDots,
            labelWidthDots = effectiveZoneDots,
            labelHeightDots = labelHeightDots,
            zoneStartDots = zoneStartDots,
            narrowDots = narrowDots,
            barcodeWidthDots = barcodeWidthDots,
            barcodeHeightDots = barcodeHeightDots,
            barcodeX = barcodeX,
            barcodeY = barcodeY,
            textX = textX,
            textY = textY
        )
    }

    /**
     * Builds the printer Setup Header (sent once at the beginning of a print batch in TSPL).
     */
    fun buildBatchHeader(config: LabelConfig): ByteArray {
        if (config.protocol != Protocol.TSPL) return ByteArray(0)
        val safeWidthMm = when (config.sensorSide) {
            SensorSide.DIRECT_WIDTH -> config.labelWidthMm.coerceIn(22, PRINTHEAD_WIDTH_MM)
            SensorSide.RIGHT_SENSOR, SensorSide.LEFT_SENSOR -> PRINTHEAD_WIDTH_MM
        }
        val safeHeightMm = config.labelHeightMm.coerceIn(15, 120)
        val safeGapMm = config.gapMm.coerceIn(1, 15)
        val safeSpeed = config.speed.coerceIn(1, 5)
        val safeDensity = config.density.coerceIn(1, 15)

        // Note: Rongta TSPL manual explicitly requires a space between the number and "mm"
        val sb = StringBuilder()
        sb.append("SIZE $safeWidthMm mm, $safeHeightMm mm\r\n")
        sb.append("GAP $safeGapMm mm, 0 mm\r\n")
        sb.append("SPEED $safeSpeed\r\n")
        sb.append("DENSITY $safeDensity\r\n")
        sb.append("DIRECTION 1\r\n")
        sb.append("REFERENCE 0,0\r\n")
        sb.append("OFFSET 0 mm\r\n")
        sb.append("SET TEAR ON\r\n")
        return sb.toString().toByteArray(StandardCharsets.US_ASCII)
    }

    /**
     * Builds the exact GAP-aligned print command for a single label with unique [code].
     */
    fun buildSingleLabelCommand(
        code: String,
        config: LabelConfig,
        includeHeader: Boolean = false
    ): ByteArray {
        val layout = computeLayout(code, config)
        return when (config.protocol) {
            Protocol.TSPL -> {
                val out = ByteArrayOutputStream()
                if (includeHeader) {
                    out.write(buildBatchHeader(config))
                }
                val tsplFont = if (code.length * 12 <= layout.labelWidthDots - 8) "2" else "1"
                val cmd = buildString {
                    append("CLS\r\n")
                    append(
                        "BARCODE ${layout.barcodeX},${layout.barcodeY},\"128\"," +
                            "${layout.barcodeHeightDots},0,0,${layout.narrowDots},${layout.narrowDots},\"$code\"\r\n"
                    )
                    append("TEXT ${layout.textX},${layout.textY},\"$tsplFont\",0,1,1,\"$code\"\r\n")
                    append("PRINT 1,1\r\n")
                }
                out.write(cmd.toByteArray(StandardCharsets.US_ASCII))
                out.toByteArray()
            }

            Protocol.CPCL -> {
                // Note: Rongta CPCL manual states BAR-SENSE is default unless GAP-SENSE is sent!
                val cpclContrast = when {
                    config.density >= 12 -> 3
                    config.density >= 9 -> 2
                    config.density >= 5 -> 1
                    else -> 0
                }
                val cpclFont = if (code.length * 12 <= layout.labelWidthDots - 8) "7" else "0"
                val cmd = buildString {
                    append("! 0 200 200 ${layout.labelHeightDots} 1\r\n")
                    append("PAGE-WIDTH ${layout.pageWidthDots}\r\n")
                    append("GAP-SENSE\r\n")
                    append("SPEED ${config.speed.coerceIn(0, 5)}\r\n")
                    append("CONTRAST $cpclContrast\r\n")
                    append("LEFT\r\n")
                    append(
                        "BARCODE 128 ${layout.narrowDots} 1 ${layout.barcodeHeightDots} " +
                            "${layout.barcodeX} ${layout.barcodeY} $code\r\n"
                    )
                    append("TEXT $cpclFont 0 ${layout.textX} ${layout.textY} $code\r\n")
                    append("FORM\r\n")
                    append("PRINT\r\n")
                }
                cmd.toByteArray(StandardCharsets.US_ASCII)
            }

            Protocol.ESC_LABEL -> buildEscPosRasterLabel(code, layout)
        }
    }

    /**
     * Feeds one blank label to calibrate and align the RPP320 optical GAP sensor to the tear bar.
     */
    fun buildGapCalibrateCommand(config: LabelConfig): ByteArray {
        return when (config.protocol) {
            Protocol.TSPL -> {
                val out = ByteArrayOutputStream()
                out.write(buildBatchHeader(config))
                out.write("HOME\r\n".toByteArray(StandardCharsets.US_ASCII))
                out.toByteArray()
            }
            Protocol.CPCL -> {
                val heightDots = config.labelHeightMm.coerceIn(15, 120) * DOTS_PER_MM
                val cmd = "! 0 200 200 $heightDots 1\r\nPAGE-WIDTH $PRINTHEAD_WIDTH_DOTS\r\nGAP-SENSE\r\nFORM\r\nPRINT\r\n"
                cmd.toByteArray(StandardCharsets.US_ASCII)
            }
            Protocol.ESC_LABEL -> {
                // GS FF (0x1D 0x0C) / FF (0x0C): feed marked/gap label to print start position
                byteArrayOf(0x1B, 0x40, 0x0C)
            }
        }
    }

    /**
     * Renders a crisp 1-bit Code-128C barcode + built-in 8x14 pixel numeric font onto the exact
     * sensor half of the 576-dot line using ESC/POS `GS v 0` + `FF` (0x0C) gap feed.
     */
    private fun buildEscPosRasterLabel(code: String, layout: ComputedLayout): ByteArray {
        val widthBytes = PRINTHEAD_WIDTH_DOTS / 8 // 72 bytes = 576 dots
        val modules = Code128Encoder.encode(code)
        val charW = 10
        val charH = 14
        val textGap = 6
        val imgHeight = (layout.barcodeY + layout.barcodeHeightDots + textGap + charH + 4)
            .coerceAtMost((layout.labelHeightDots - 16).coerceAtLeast(64))
        val barH = (imgHeight - layout.barcodeY - textGap - charH - 4).coerceAtLeast(36)

        val raster = ByteArray(widthBytes * imgHeight)

        fun setDot(x: Int, y: Int) {
            if (x in 0 until PRINTHEAD_WIDTH_DOTS && y in 0 until imgHeight) {
                val idx = y * widthBytes + (x shr 3)
                raster[idx] = (raster[idx].toInt() or (0x80 shr (x and 7))).toByte()
            }
        }

        // Draw Code-128C bars
        for (m in modules.indices) {
            if (modules[m]) {
                val startX = layout.barcodeX + m * layout.narrowDots
                for (dx in 0 until layout.narrowDots) {
                    val px = startX + dx
                    for (py in layout.barcodeY until (layout.barcodeY + barH)) {
                        setDot(px, py)
                    }
                }
            }
        }

        // Draw crisp 2x-scaled 4x6 bitmap digits centered below the barcode
        val totalTextW = code.length * charW
        val textStartX = (layout.barcodeX + (layout.barcodeWidthDots - totalTextW) / 2)
            .coerceIn(0, PRINTHEAD_WIDTH_DOTS - totalTextW)
        val textStartY = layout.barcodeY + barH + textGap
        for (i in code.indices) {
            val d = code[i] - '0'
            if (d in 0..9) {
                drawDigit(d, textStartX + i * charW, textStartY, ::setDot)
            }
        }

        val out = ByteArrayOutputStream(raster.size + 16)
        // ESC @ (initialize)
        out.write(byteArrayOf(0x1B, 0x40))
        // GS v 0 m xL xH yL yH [data]
        out.write(
            byteArrayOf(
                0x1D, 0x76, 0x30, 0x00,
                (widthBytes and 0xFF).toByte(),
                ((widthBytes shr 8) and 0xFF).toByte(),
                (imgHeight and 0xFF).toByte(),
                ((imgHeight shr 8) and 0xFF).toByte()
            )
        )
        out.write(raster)
        // FF (0x0C) advances label to next GAP sensor seam on Rongta label printers in ESC mode
        out.write(byteArrayOf(0x0C))
        return out.toByteArray()
    }

    // Compact 4x6 pixel digit bitmaps (scaled 2x -> 8x12 dots + 2 dot spacing)
    private val DIGIT_GLYPHS = intArrayOf(
        0b0110_1001_1001_1001_1001_0110, // 0
        0b0010_0110_0010_0010_0010_0111, // 1
        0b0110_1001_0010_0100_1000_1111, // 2
        0b1110_0001_0110_0001_0001_1110, // 3
        0b0010_0110_1010_1111_0010_0010, // 4
        0b1111_1000_1110_0001_0001_1110, // 5
        0b0110_1000_1110_1001_1001_0110, // 6
        0b1111_0001_0010_0100_0100_0100, // 7
        0b0110_1001_0110_1001_1001_0110, // 8
        0b0110_1001_1001_0111_0001_0110  // 9
    )

    private inline fun drawDigit(digit: Int, originX: Int, originY: Int, setDot: (Int, Int) -> Unit) {
        val glyph = DIGIT_GLYPHS[digit]
        for (row in 0 until 6) {
            val rowBits = (glyph shr ((5 - row) * 4)) and 0x0F
            for (col in 0 until 4) {
                if ((rowBits and (0x08 shr col)) != 0) {
                    val bx = originX + col * 2
                    val by = originY + row * 2
                    setDot(bx, by)
                    setDot(bx + 1, by)
                    setDot(bx, by + 1)
                    setDot(bx + 1, by + 1)
                }
            }
        }
    }
}
