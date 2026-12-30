package org.lizardapps.sat.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TinygsParserTest {
    private fun entry(name: String, number: String) = "$name\r\n" +
        "1 ${number}U 26237AF  26354.86877949 -.00000017  00000-0  22596-4 0  9991\r\n" +
        "2 $number  52.9839  52.8970 0008089  99.1478 261.0419 14.91920522  9173\r\n"

    @Test fun pages() {
        val pages = TinygsParser.pages(entry("Norby", "46494") + entry("FossaSat-2E27", "A1140") + entry("SNUGLITE-III Duri", "66661") +
            entry("Polytech_Universe-3", "57191") + entry("Polytech_Universe-3 (2 TX)", "57191") + entry("SM-3.1 (2 TX)", "67275"))
        val page = "https://app.tinygs.com/satellite/"
        assertEquals(mapOf(46494 to page + "Norbi", 101140 to page + "FossaSat-2E27", 66661 to page + "SNUGLITE-III%20Duri",
            57191 to page + "Polytech_Universe-3", 67275 to page + "SM-3.1"), pages)
    }

    @Test fun names() = assertEquals(
        mapOf(46494 to "https://app.tinygs.com/satellite/Norbi", 67286 to "https://app.tinygs.com/satellite/Mule%204T"),
        TinygsParser.names("46494 Norby\n67286 Mule 4T\n"))

    @Test fun garbage() = assertEquals(emptyMap<Int, String>(), TinygsParser.pages("""{"error":"Forbidden"}""") + TinygsParser.pages("") + TinygsParser.pages("a\n1 x\n2 y"))
}
