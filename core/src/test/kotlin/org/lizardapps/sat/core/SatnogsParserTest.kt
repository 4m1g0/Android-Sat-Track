package org.lizardapps.sat.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SatnogsParserTest {
    private val iss = SatnogsParser.parse(javaClass.getResource("/parsers/satnogs-25544.json")!!.readText())

    @Test
    fun readsARealAnswer() {
        assertTrue(iss.isNotEmpty())
        assertTrue(iss.all { it.noradId == 25544 && (it.downlinkLow != null || it.uplinkLow != null) })
        val aprs = iss.first { it.description == "Mode V APRS" }
        assertEquals(
            Transmitter(
                id = "ZJxCeQmih9zDfYNVrB4wRN", noradId = 25544, description = "Mode V APRS", downlinkLow = 145_825_000,
                uplinkLow = 145_825_000, mode = "AFSK", uplinkMode = "AFSK", baud = 1200.0,
            ),
            aprs,
        )
        assertTrue(iss.any { !it.alive })
    }

    @Test
    fun skipsWhatCannotBeUsed() {
        val json = """[{"uuid":"a","norad_cat_id":null,"downlink_low":1},{"uuid":"b","norad_cat_id":1},{"norad_cat_id":1,"downlink_low":1},7,
            {"uuid":"c","norad_cat_id":1,"uplink_low":435000000,"uplink_high":435100000,"invert":true,"alive":true,"status":"invalid",
             "mode":null,"baud":null}]"""
        val t = SatnogsParser.parse(json).single()
        assertEquals("c", t.id)
        assertTrue(t.inverting)
        assertFalse(t.alive)
        assertEquals("", t.mode)
        assertEquals(435_100_000L, t.uplinkHigh)
    }

    @Test
    fun neverThrows() {
        for (text in listOf("", "<html>", """{"detail":"Throttled"}""", "[{")) assertEquals(emptyList<Transmitter>(), SatnogsParser.parse(text))
    }
}
