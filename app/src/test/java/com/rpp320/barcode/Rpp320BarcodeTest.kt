package com.rpp320.barcode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.TimeZone

class Rpp320BarcodeTest {

    @Test
    fun `time generator never repeats across large instant batches and clock rollback`() {
        val store = TimeBarcodeGenerator.InMemoryStore()
        var fakeClockMs = 1_798_280_000_000L // Fixed millisecond

        val gen = TimeBarcodeGenerator(
            store = store,
            timeZone = TimeZone.getTimeZone("UTC"),
            clockMillis = { fakeClockMs }
        )

        // Generate 500 labels in the exact same millisecond
        val batch1 = gen.nextBatch(500, TimeBarcodeGenerator.TimeFormat.DIGITS_14)
        assertEquals(500, batch1.size)
        assertEquals(500, batch1.toSet().size)
        assertTrue(batch1.all { it.length == 14 && it.all(Char::isDigit) })

        // Simulate clock moving BACKWARD by 3 seconds + app restart using same persistent store
        fakeClockMs -= 3_000L
        val genAfterRestart = TimeBarcodeGenerator(
            store = store,
            timeZone = TimeZone.getTimeZone("UTC"),
            clockMillis = { fakeClockMs }
        )
        val batch2 = genAfterRestart.nextBatch(500, TimeBarcodeGenerator.TimeFormat.DIGITS_14)

        val combined = batch1 + batch2
        assertEquals("Every single barcode across 1000 labels must be unique", 1000, combined.toSet().size)

        // Verify strictly increasing lexicographical order
        for (i in 1 until combined.size) {
            assertTrue(
                "Expected ${combined[i]} > ${combined[i - 1]}",
                combined[i] > combined[i - 1]
            )
        }
    }

    @Test
    fun `12-digit time format also guarantees zero duplicates`() {
        val store = TimeBarcodeGenerator.InMemoryStore()
        val fixedMs = 1_798_280_000_000L
        val gen = TimeBarcodeGenerator(store, TimeZone.getTimeZone("UTC")) { fixedMs }

        val codes = gen.nextBatch(120, TimeBarcodeGenerator.TimeFormat.DIGITS_12)
        assertEquals(120, codes.toSet().size)
        assertTrue(codes.all { it.length == 12 && it.all(Char::isDigit) })
    }

    @Test
    fun `code128C encodes 14 digits in 112 modules and 12 digits in 101 modules`() {
        val m14 = Code128Encoder.encode("26122518000001")
        assertEquals(112, m14.size)
        assertEquals(112, Code128Encoder.moduleCount("26122518000001"))

        val m12 = Code128Encoder.encode("261225180001")
        assertEquals(101, m12.size)
        assertEquals(101, Code128Encoder.moduleCount("261225180001"))
    }

    @Test
    fun `tspl command targets GAP sensor and aligns half-width label to sensor side`() {
        val cfgRight = Rpp320CommandBuilder.LabelConfig(
            labelWidthMm = 38,
            labelHeightMm = 25,
            gapMm = 2,
            sensorSide = Rpp320CommandBuilder.SensorSide.RIGHT_SENSOR,
            protocol = Rpp320CommandBuilder.Protocol.TSPL
        )
        val rawRight = String(
            Rpp320CommandBuilder.buildSingleLabelCommand("26122518000001", cfgRight, includeHeader = true),
            StandardCharsets.US_ASCII
        )

        assertTrue(rawRight.contains("SIZE 72 mm, 25 mm\r\n"))
        assertTrue(rawRight.contains("GAP 2 mm, 0 mm\r\n"))
        assertTrue(rawRight.contains("CLS\r\n"))
        assertTrue(rawRight.contains("PRINT 1,1\r\n"))

        val layoutRight = Rpp320CommandBuilder.computeLayout("26122518000001", cfgRight)
        // Right half of 576-dot printhead starts >= 272 dots and ends <= 576 dots
        assertTrue(layoutRight.barcodeX >= 272)
        assertTrue(layoutRight.barcodeX + layoutRight.barcodeWidthDots <= 576)

        val cfgLeft = cfgRight.copy(sensorSide = Rpp320CommandBuilder.SensorSide.LEFT_SENSOR)
        val layoutLeft = Rpp320CommandBuilder.computeLayout("26122518000001", cfgLeft)
        // Left half of 576-dot printhead stays within 0..304 dots
        assertTrue(layoutLeft.barcodeX in 0..80)
        assertTrue(layoutLeft.barcodeX + layoutLeft.barcodeWidthDots <= 304)
    }

    @Test
    fun `cpcl command explicitly enables GAP-SENSE and FORM`() {
        val cfgCpcl = Rpp320CommandBuilder.LabelConfig(
            protocol = Rpp320CommandBuilder.Protocol.CPCL
        )
        val rawCpcl = String(
            Rpp320CommandBuilder.buildSingleLabelCommand("26122518000001", cfgCpcl),
            StandardCharsets.US_ASCII
        )
        assertTrue(rawCpcl.contains("GAP-SENSE\r\n"))
        assertTrue(rawCpcl.contains("FORM\r\n"))
        assertTrue(rawCpcl.contains("PRINT\r\n"))
    }
}
