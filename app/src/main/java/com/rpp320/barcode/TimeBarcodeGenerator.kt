package com.rpp320.barcode

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Generates strictly monotonic, time-based numeric barcode values that NEVER repeat,
 * even when printing hundreds of labels in the same millisecond or across app restarts.
 *
 * Uses even-length pure numeric strings (14 or 12 digits) so Code 128 automatically
 * switches to Subset C (double density: 2 digits per symbol), fitting comfortably
 * onto half-width labels (36-40 mm) at 203 DPI with crisp 2-dot narrow bars.
 */
class TimeBarcodeGenerator(
    private val store: StateStore,
    private val timeZone: TimeZone = TimeZone.getDefault(),
    private val clockMillis: () -> Long = { System.currentTimeMillis() }
) {
    enum class TimeFormat(val digits: Int, val labelAr: String) {
        /** yyMMddHHmmssCC (14 digits: 100 real-time ticks/sec + monotonic carry) */
        DIGITS_14(14, "14 رقم (تاريخ + وقت + جزء ثانية)"),
        /** yyMMddHHmmss (12 digits: 1 real-time tick/sec + monotonic carry) */
        DIGITS_12(12, "12 رقم مختصر (تاريخ + وقت)")
    }

    interface StateStore {
        fun getLastTick(key: String): Long
        fun saveLastTick(key: String, value: Long)
    }

    class InMemoryStore : StateStore {
        private val map = HashMap<String, Long>()
        override fun getLastTick(key: String): Long = map[key] ?: 0L
        override fun saveLastTick(key: String, value: Long) {
            map[key] = value
        }
    }

    /**
     * Generates [count] guaranteed-unique, strictly increasing time-based numeric codes
     * and persists the highest issued tick atomically before returning.
     */
    @Synchronized
    fun nextBatch(
        count: Int,
        format: TimeFormat = TimeFormat.DIGITS_14
    ): List<String> {
        require(count in 1..10_000) { "Count must be between 1 and 10000" }
        val nowMs = clockMillis()
        return when (format) {
            TimeFormat.DIGITS_14 -> {
                val key = KEY_LAST_CENTIS
                val nowCentis = nowMs / 10L
                val lastCentis = store.getLastTick(key)
                val startCentis = maxOf(nowCentis, lastCentis + 1L)
                val endCentis = startCentis + count - 1L
                store.saveLastTick(key, endCentis)
                val cal = Calendar.getInstance(timeZone, Locale.US)
                List(count) { idx ->
                    formatCentis14(startCentis + idx, cal)
                }
            }
            TimeFormat.DIGITS_12 -> {
                val key = KEY_LAST_SECONDS
                val nowSec = nowMs / 1000L
                val lastSec = store.getLastTick(key)
                val startSec = maxOf(nowSec, lastSec + 1L)
                val endSec = startSec + count - 1L
                store.saveLastTick(key, endSec)
                val cal = Calendar.getInstance(timeZone, Locale.US)
                List(count) { idx ->
                    formatSeconds12(startSec + idx, cal)
                }
            }
        }
    }

    /**
     * Read-only preview of what the next barcode number will look like right now,
     * without advancing or consuming stored state.
     */
    @Synchronized
    fun previewNext(format: TimeFormat = TimeFormat.DIGITS_14): String {
        val nowMs = clockMillis()
        val cal = Calendar.getInstance(timeZone, Locale.US)
        return when (format) {
            TimeFormat.DIGITS_14 -> {
                val next = maxOf(nowMs / 10L, store.getLastTick(KEY_LAST_CENTIS) + 1L)
                formatCentis14(next, cal)
            }
            TimeFormat.DIGITS_12 -> {
                val next = maxOf(nowMs / 1000L, store.getLastTick(KEY_LAST_SECONDS) + 1L)
                formatSeconds12(next, cal)
            }
        }
    }

    private fun formatCentis14(epochCentis: Long, cal: Calendar): String {
        val millis = epochCentis * 10L
        val centisPart = ((epochCentis % 100L) + 100L) % 100L
        cal.timeInMillis = millis
        val yy = cal.get(Calendar.YEAR) % 100
        val mm = cal.get(Calendar.MONTH) + 1
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        val hh = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        val sec = cal.get(Calendar.SECOND)
        return String.format(
            Locale.US,
            "%02d%02d%02d%02d%02d%02d%02d",
            yy, mm, dd, hh, min, sec, centisPart
        )
    }

    private fun formatSeconds12(epochSeconds: Long, cal: Calendar): String {
        cal.timeInMillis = epochSeconds * 1000L
        val yy = cal.get(Calendar.YEAR) % 100
        val mm = cal.get(Calendar.MONTH) + 1
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        val hh = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        val sec = cal.get(Calendar.SECOND)
        return String.format(
            Locale.US,
            "%02d%02d%02d%02d%02d%02d",
            yy, mm, dd, hh, min, sec
        )
    }

    companion object {
        private const val KEY_LAST_CENTIS = "last_issued_epoch_centis"
        private const val KEY_LAST_SECONDS = "last_issued_epoch_seconds"
    }
}
