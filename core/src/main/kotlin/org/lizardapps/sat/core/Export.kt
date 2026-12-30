package org.lizardapps.sat.core

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToLong

object Export {
    private val icsTime = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
    private val textTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
    private val compass = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    /** iCalendar with one event for each pass, with an alarm [alarmMinutes] before (0: none). UTC times, CRLF, folded lines. */
    fun ics(passes: List<Pass>, station: Station, alarmMinutes: Int = 5): String {
        val stamp = icsTime.format(Instant.now())
        val lines = mutableListOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Lizard Sat//Passes//EN", "CALSCALE:GREGORIAN")
        for (p in passes) {
            val summary = escape("${p.name} pass, max ${p.maxEl.roundToLong()}°")
            val description = "AOS azimuth ${degrees(p.aosAz)}\nTCA azimuth ${degrees(p.tcaAz)}, elevation ${p.maxEl.roundToLong()}°\n" +
                "LOS azimuth ${degrees(p.losAz)}"
            lines += listOf(
                "BEGIN:VEVENT",
                "UID:${p.key}@lizardsat",
                "DTSTAMP:$stamp",
                "DTSTART:${icsTime.format(Instant.ofEpochMilli(p.aosMs))}",
                "DTEND:${icsTime.format(Instant.ofEpochMilli(p.losMs))}",
                "SUMMARY:$summary",
                "LOCATION:${escape(station.name)}",
                "DESCRIPTION:${escape(description)}",
            )
            if (alarmMinutes > 0) {
                lines += listOf("BEGIN:VALARM", "ACTION:DISPLAY", "DESCRIPTION:$summary", "TRIGGER:-PT${alarmMinutes}M", "END:VALARM")
            }
            lines += "END:VEVENT"
        }
        lines += "END:VCALENDAR"
        return lines.joinToString("") { fold(it) + "\r\n" }
    }

    /** CSV with header; times in ISO 8601 UTC. */
    fun csv(passes: List<Pass>, station: Station): String {
        val header = "satellite,norad_id,station,aos_utc,tca_utc,los_utc,duration_s,max_el_deg,aos_az_deg,tca_az_deg,los_az_deg," +
            "orbit,visible,continuous,elements_age_days"
        val rows = passes.map { p ->
            listOf(
                cell(p.name), p.noradId, cell(station.name), iso(p.aosMs), iso(p.tcaMs), iso(p.losMs), p.durationMs / 1000,
                decimals(p.maxEl, 1), decimals(p.aosAz, 1), decimals(p.tcaAz, 1), decimals(p.losAz, 1), p.orbit, p.visible, p.continuous,
                decimals(p.elementsAgeDays, 2),
            ).joinToString(",")
        }
        return (listOf(header) + rows).joinToString("") { "$it\r\n" }
    }

    /** Table of one pass: time, azimuth, elevation, range, range rate and, for each frequency, what to tune. */
    fun passCsv(points: List<PassPoint>, downlinkHz: Long?, uplinkHz: Long?): String {
        val header = listOfNotNull(
            "time_utc,az_deg,el_deg,range_km,range_rate_km_s", downlinkHz?.let { "rx_hz" }, uplinkHz?.let { "tx_hz" },
        ).joinToString(",")
        val rows = points.map { (tMs, look) ->
            listOfNotNull(
                iso(tMs), decimals(look.az, 1), decimals(look.el, 1), decimals(look.range, 1), decimals(look.rangeRate, 3),
                downlinkHz?.let { Doppler.downlink(it.toDouble(), look.rangeRate).roundToLong() },
                uplinkHz?.let { Doppler.uplink(it.toDouble(), look.rangeRate).roundToLong() },
            ).joinToString(",")
        }
        return (listOf(header) + rows).joinToString("") { "$it\r\n" }
    }

    /** Text to share a pass by message. [timeZone] is an IANA name. */
    fun passText(pass: Pass, station: Station, timeZone: String): String {
        val zone = runCatching { ZoneId.of(timeZone) }.getOrDefault(ZoneOffset.UTC)
        fun time(ms: Long) = textTime.format(Instant.ofEpochMilli(ms).atZone(zone))
        fun direction(az: Double) = "az ${degrees(az)} ${compass[(az / 45).roundToLong().mod(compass.size)]}"
        return listOfNotNull(
            "${pass.name} over ${station.name} (times in ${zone.id})",
            "AOS ${time(pass.aosMs)}, ${direction(pass.aosAz)}",
            "TCA ${time(pass.tcaMs)}, ${direction(pass.tcaAz)}, max elevation ${pass.maxEl.roundToLong()}°",
            "LOS ${time(pass.losMs)}, ${direction(pass.losAz)}",
            "Always above the horizon: AOS and LOS are the limits of the search.".takeIf { pass.continuous },
            "Visible to the naked eye.".takeIf { pass.visible },
        ).joinToString("\n")
    }

    private fun degrees(az: Double) = "${az.roundToLong().mod(360L)}°"

    private fun iso(ms: Long) = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()

    private fun decimals(x: Double, n: Int) = String.format(Locale.ROOT, "%.${n}f", x)

    /** A CSV text field. The apostrophe stops spreadsheets from running a name as a formula. */
    private fun cell(text: String): String {
        val safe = if (text.isNotEmpty() && text[0] in "=+-@\t\r") "'$text" else text
        return if (safe.any { it in ",\"\r\n" }) "\"${safe.replace("\"", "\"\"")}\"" else safe
    }

    private fun escape(text: String) = text.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
        .replace("\r\n", "\n").replace('\r', '\n').replace("\n", "\\n")
        .filter { it == '\t' || !it.isISOControl() }

    /** RFC 5545 3.1: at most 75 octets a line, continuations start with a space, never inside a character. */
    private fun fold(line: String): String {
        val out = StringBuilder()
        var octets = 0
        var i = 0
        while (i < line.length) {
            val c = line.codePointAt(i)
            val size = when {
                c < 0x80 -> 1
                c < 0x800 -> 2
                c < 0x10000 -> 3
                else -> 4
            }
            if (octets + size > 75) {
                out.append("\r\n ")
                octets = 1
            }
            out.appendCodePoint(c)
            octets += size
            i += Character.charCount(c)
        }
        return out.toString()
    }
}
