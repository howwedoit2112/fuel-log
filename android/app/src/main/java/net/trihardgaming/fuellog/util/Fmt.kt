package net.trihardgaming.fuellog.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object Fmt {
    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val timeF = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val dateShortF = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)
    private val dateLongF = DateTimeFormatter.ofPattern("EEE, MMM d yyyy", Locale.US)
    private val dateTimeF = DateTimeFormatter.ofPattern("MMM d · h:mm a", Locale.US)
    private val isoF = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val isoSecondsF = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun time(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).format(timeF)
    fun dateShort(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).format(dateShortF)
    fun dateLong(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).format(dateLongF)
    fun dateTime(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).format(dateTimeF)
    fun isoDate(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).format(isoF)
    fun isoSeconds(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).format(isoSecondsF)

    fun gal(milli: Long): String = String.format(Locale.US, "%.1f", milli / 1000.0)
    fun gal3(milli: Long): String = String.format(Locale.US, "%.3f", milli / 1000.0)
    fun mpg(v: Double?): String = if (v == null || v.isNaN()) "—" else String.format(Locale.US, "%.2f", v)
    fun miles(v: Int?): String = if (v == null) "—" else String.format(Locale.US, "%,d", v)

    /** "148.6" or "148.612" → thousandths of a gallon. */
    fun parseGallonsMilli(input: String): Long? {
        val t = input.trim().replace(",", "").replace("$", "")
        if (t.isEmpty()) return null
        return try {
            BigDecimal(t).setScale(3, RoundingMode.HALF_UP).movePointRight(3).toLong()
        } catch (e: NumberFormatException) {
            null
        }
    }

    fun parseMileage(input: String): Int? =
        input.trim().replace(",", "").toIntOrNull()?.takeIf { it > 0 }
}
