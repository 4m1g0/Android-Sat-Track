package org.lizardapps.sat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val T0 = 1_798_113_600_000L     // 2026-12-24T12:00:00Z

class ExportTest {
    private val station = Station("Madrid; home, roof", 40.4, -3.7)
    private fun pass(name: String = "ISS", aosAz: Double = 225.0) =
        Pass(25544, name, T0, T0 + 300_000, T0 + 600_000, 45.4, aosAz, 140.0, 44.6, 100, 0.5, visible = false)

    @Test fun icsStructureEscapingAndFolding() {
        val name = "Ñ-SAT 🛰; a, b\\c\n" + "é€🛰".repeat(30)
        val ics = Export.ics(listOf(pass(name)), station)
        assertTrue(ics.startsWith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n"))
        assertTrue(ics.endsWith("END:VEVENT\r\nEND:VCALENDAR\r\n"))
        assertTrue(ics.replace("\r\n", "").none { it == '\r' || it == '\n' })
        for (line in ics.split("\r\n")) {
            val bytes = line.toByteArray()
            assertTrue("${bytes.size} octets", bytes.size <= 75)
            assertEquals("character cut in: $line", line, String(bytes, Charsets.UTF_8))
            assertTrue(line.lastOrNull()?.isHighSurrogate() != true)
        }
        val unfolded = ics.replace("\r\n ", "")
        assertTrue(unfolded.contains("SUMMARY:Ñ-SAT 🛰\\; a\\, b\\\\c\\né€🛰"))
        assertTrue(unfolded.contains("é€🛰".repeat(30) + " pass\\, max 45°\r\n"))
        assertTrue(unfolded.contains("LOCATION:Madrid\\; home\\, roof\r\n"))
        assertTrue(unfolded.contains("UID:${pass().key}@lizardsat\r\n"))
        assertTrue(Regex("DTSTAMP:\\d{8}T\\d{6}Z\r\n").containsMatchIn(unfolded))
        assertTrue(unfolded.contains("DTSTART:20261224T120000Z\r\nDTEND:20261224T121000Z\r\n"))
        assertTrue(unfolded.contains("BEGIN:VALARM\r\nACTION:DISPLAY\r\n"))
        assertTrue(unfolded.contains("TRIGGER:-PT5M\r\nEND:VALARM\r\n"))
        assertTrue(!Export.ics(listOf(pass()), station, 0).contains("VALARM"))
    }

    @Test fun csvQuotesAndDefusesFormulas() {
        val lines = Export.csv(listOf(pass("=HYPERLINK(\"x\")"), pass("@a"), pass("-1"), pass("+b"), pass("A, B")), station).split("\r\n")
        assertEquals(15, lines[0].split(",").size)
        assertTrue(lines[1].startsWith("\"'=HYPERLINK(\"\"x\"\")\",25544,\"Madrid; home, roof\",2026-12-24T12:00:00Z,"))
        assertTrue(lines[2].startsWith("'@a,"))
        assertTrue(lines[3].startsWith("'-1,"))
        assertTrue(lines[4].startsWith("'+b,"))
        assertTrue(lines[5].startsWith("\"A, B\","))
        assertTrue(lines[5].endsWith(",2026-12-24T12:10:00Z,600,45.4,225.0,140.0,44.6,100,false,false,0.50"))
    }

    @Test fun passTable() {
        val points = listOf(PassPoint(T0, Look(10.0, 5.0, 2000.0, -7.0), true))
        val lines = Export.passCsv(points, 435_000_000, 145_000_000).split("\r\n")
        assertEquals("time_utc,az_deg,el_deg,range_km,range_rate_km_s,rx_hz,tx_hz", lines[0])
        assertEquals("2026-12-24T12:00:00Z,10.0,5.0,2000.0,-7.000,435010157,144996614", lines[1])
        assertEquals("time_utc,az_deg,el_deg,range_km,range_rate_km_s,tx_hz", Export.passCsv(points, null, 1).split("\r\n")[0])
    }

    @Test fun sharedText() {
        assertEquals(
            """
            ISS over Madrid; home, roof (times in Europe/Madrid)
            AOS 2026-12-24 13:00:00, az 225° SW
            TCA 2026-12-24 13:05:00, az 140° SE, max elevation 45°
            LOS 2026-12-24 13:10:00, az 45° NE
            """.trimIndent(),
            Export.passText(pass(), station, "Europe/Madrid"),
        )
        assertTrue(Export.passText(pass(aosAz = 359.8), station, "nowhere").contains("(times in Z)\nAOS 2026-12-24 12:00:00, az 0° N"))
    }
}
