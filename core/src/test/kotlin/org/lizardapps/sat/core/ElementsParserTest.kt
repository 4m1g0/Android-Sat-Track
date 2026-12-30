package org.lizardapps.sat.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.math.abs

private const val NAME = "ISS (ZARYA)             "
private const val ONE = "1 25544U 98067A   08264.51782528 -.00002182  00000-0 -11606-4 0  2927"
private const val TWO = "2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.72125391563537"
private const val ISS = "$NAME\n$ONE\n$TWO"

class ElementsParserTest {
    private fun resource(name: String) = javaClass.getResource("/parsers/$name")!!.readText()

    private fun one(text: String): Elements {
        val result = ElementsParser.parse(text)
        assertEquals(result.errors.toString(), 1, result.elements.size)
        assertEquals(emptyList<String>(), result.errors)
        return result.elements[0]
    }

    private fun refused(text: String, expected: String) {
        val result = ElementsParser.parse(text)
        assertEquals(emptyList<Elements>(), result.elements)
        assertTrue(result.errors.toString(), result.errors.any { expected in it })
    }

    private fun withChecksum(line: String): String {
        val body = line.take(68)
        return body + body.sumOf { if (it.isDigit()) it.digitToInt() else if (it == '-') 1 else 0 } % 10
    }

    @Test
    fun readsEveryField() {
        val e = one(ISS)
        assertEquals("ISS (ZARYA)", e.name)
        assertEquals(25544, e.noradId)
        assertEquals("1998-067A", e.intlDes)
        // day 264.51782528 of 2008 is 20 September
        assertEquals(Instant.parse("2008-09-20T12:25:40.104192Z").toEpochMilli() + 0.192, e.epochMs, 0.001)
        assertEquals(15.72125391, e.meanMotion, 0.0)
        assertEquals(0.0006703, e.eccentricity, 0.0)
        assertEquals(51.6416, e.inclination, 0.0)
        assertEquals(247.4627, e.raan, 0.0)
        assertEquals(130.5360, e.argPerigee, 0.0)
        assertEquals(325.0288, e.meanAnomaly, 0.0)
        assertEquals(-0.11606e-4, e.bstar, 0.0)
        assertEquals(-0.00002182, e.meanMotionDot, 0.0)
        assertEquals(0.0, e.meanMotionDdot, 0.0)
        assertEquals(292, e.elementSet)
        assertEquals(56353, e.revAtEpoch)
        assertEquals("U", e.classification)
    }

    @Test
    fun acceptsEveryTleLayout() {
        val expected = one(ISS)
        val unnamed = expected.copy(name = "25544")
        assertEquals(unnamed, one("$ONE\n$TWO"))
        assertEquals(expected, one("0 $ISS"))
        assertEquals(expected, one("\uFEFF$NAME\r\n$ONE   \r\n$TWO\r\n\r\n"))
        assertEquals(expected, one("# amateur\n\n   ${NAME.trim()}\n\n// line one\n   $ONE\n\n  $TWO"))
        assertEquals(unnamed, one("${ONE.take(68)}\n${TWO.take(68)}"))
        val (one, two) = listOf(ONE, TWO).map { withChecksum(it.replace("25544", "00005")) }
        val mixed = ElementsParser.parse("$ISS\n$one\n$two")
        assertEquals(listOf("ISS (ZARYA)", "5"), mixed.elements.map { it.name })
        assertEquals("TLE", mixed.format)
    }

    @Test
    fun refusesBadLines() {
        refused("$NAME\n${ONE.dropLast(1)}0\n$TWO", "Line 2: wrong checksum 0, expected 7")
        refused("$ONE\n${withChecksum(TWO.replace("25544", "25545"))}", "different satellites")
        refused("$ISS".substringBeforeLast('\n'), "without line 2")
        refused(TWO, "without line 1")
        refused("$ONE\n${TWO.take(60)}", "Line 2: TLE line too short")
        refused("${withChecksum(ONE.replace("25544", "I5544"))}\n$TWO", "bad catalogue number")
        refused("$ONE\n${TWO.take(8) + TWO.drop(9)}", "columns out of place")
        refused("$ONE\n${withChecksum(TWO.replace("15.72125391", "00.00000000"))}", "mean motion")
    }

    @Test
    fun keepsTheGoodEntriesOfABrokenFile() {
        val result = ElementsParser.parse("BAD\n${ONE.dropLast(1)}0\n$TWO\n$ISS")
        assertEquals(listOf(25544), result.elements.map { it.noradId })
        assertEquals(1, result.errors.size)
        assertTrue(result.errors[0].endsWith("(BAD)"))
    }

    @Test
    fun keepsTheNewestEpochOfARepeatedSatellite() {
        val newer = withChecksum(ONE.replace("08264.51782528", "08265.00000000"))
        for (text in listOf("$ISS\n$newer\n$TWO", "$newer\n$TWO\n$ISS")) {
            assertEquals(Instant.parse("2008-09-21T00:00:00Z").toEpochMilli().toDouble(), one(text).epochMs, 0.0)
        }
    }

    @Test
    fun handlesAlpha5AndBigCatalogueNumbers() {
        val e = one(ISS)
        for ((id, field) in listOf(100_000 to "A0000", 182_345 to "J2345", 234_567 to "P4567", 339_999 to "Z9999")) {
            val tle = ElementsParser.toTle(e.copy(noradId = id))!!
            assertEquals(field, tle.lines()[1].substring(2, 7))
            assertEquals(id, one(tle).noradId)
        }
        assertNull(ElementsParser.toTle(e.copy(noradId = 340_000)))
        assertEquals(999_999_999, one(ElementsParser.toOmmJson(e.copy(noradId = 999_999_999))).noradId)
    }

    @Test
    fun readsEpochYearsOfTheLastCentury() {
        val old = withChecksum(ONE.replace("08264.51782528", "57001.00000000"))
        assertEquals(Instant.parse("1957-01-01T00:00:00Z").toEpochMilli().toDouble(), one("$old\n$TWO").epochMs, 0.0)
    }

    @Test
    fun writesExponentsAndRollsOverTheYear() {
        val e = one(ISS)
        val end = Instant.parse("2027-01-01T00:00:00Z").toEpochMilli() - 0.1
        val line = ElementsParser.toTle(e.copy(epochMs = end, bstar = 0.999999, meanMotionDdot = -1.5e-12))!!.lines()[1]
        assertEquals("27001.00000000", line.substring(18, 32))
        assertEquals("-00150-9", line.substring(44, 52))
        assertEquals(" 10000+1", line.substring(53, 61))
    }

    @Test
    fun writesTheLinesItRead() {
        val lines = resource("fossa.tle").lines().filter { it.isNotEmpty() }
        val result = ElementsParser.parse(resource("fossa.tle"))
        assertEquals(emptyList<String>(), result.errors)
        assertEquals(lines.size / 3, result.elements.size)
        assertEquals(lines, result.elements.flatMap { ElementsParser.toTle(it)!!.lines() })
    }

    @Test
    fun theFourFormatsOfCelestrakGiveTheSameElements() {
        val (tle, json, csv, xml) = listOf("tle", "json", "csv", "xml").map { ElementsParser.parse(resource("fossa.$it")) }
        assertEquals(listOf("TLE", "OMM JSON", "OMM CSV", "OMM XML"), listOf(tle, json, csv, xml).map { it.format })
        for (result in listOf(tle, json, csv, xml)) assertEquals(emptyList<String>(), result.errors)
        assertTrue(json.elements.isNotEmpty())
        assertEquals(json.elements, csv.elements)
        assertEquals(json.elements, xml.elements)
        // Celestrak leaves out of its TLE format the satellites whose catalogue number has six digits
        val inTle = json.elements.filter { it.noradId <= 99_999 }
        assertEquals(json.elements.size - 1, inTle.size)
        assertEquals(inTle.map { it.noradId }, tle.elements.map { it.noradId })
        for ((t, j) in tle.elements.zip(inTle)) {
            assertEquals(j.epochMs, t.epochMs, 0.001)
            assertEquals(j.meanMotionDot, t.meanMotionDot, 0.5e-8)
            assertEquals(j.meanMotionDdot, t.meanMotionDdot, 0.0)
            // five significant digits in a TLE
            assertEquals(j.bstar, t.bstar, abs(j.bstar) * 5e-5)
            // seven decimals in a TLE, which Celestrak truncates rather than rounds
            assertEquals(j.eccentricity, t.eccentricity, 1e-7)
            assertEquals(
                j.copy(epochMs = 0.0, bstar = 0.0, meanMotionDot = 0.0, eccentricity = 0.0),
                t.copy(epochMs = 0.0, bstar = 0.0, meanMotionDot = 0.0, eccentricity = 0.0),
            )
        }
    }

    @Test
    fun ommJsonGoesBackAndForth() {
        val elements = ElementsParser.parse(resource("fossa.json")).elements
        for (e in elements) assertEquals(e, one(ElementsParser.toOmmJson(e)))
        val o = Json.parseToJsonElement(ElementsParser.toOmmJson(elements[0])).jsonObject
        assertEquals(Json.parseToJsonElement(resource("fossa.json").substringBefore('}').drop(1) + "}").jsonObject.keys, o.keys)
        assertEquals("2026-12-24T03:55:56.793792", o.getValue("EPOCH").jsonPrimitive.content)
    }

    @Test
    fun readsNumbersAsStringsAndZuluEpochs() {
        val text = """{"NORAD_CAT_ID":"270000001","OBJECT_NAME":"X","EPOCH":"2026-12-24T00:00:00.000001Z","MEAN_MOTION":"15.5",
            "ECCENTRICITY":"0.001","INCLINATION":"97","RA_OF_ASC_NODE":"1","ARG_OF_PERICENTER":"2","MEAN_ANOMALY":"3","BSTAR":null,"EXTRA":[1]}"""
        val e = one(text)
        assertEquals(270_000_001, e.noradId)
        assertEquals(15.5, e.meanMotion, 0.0)
        assertEquals(Instant.parse("2026-12-24T00:00:00Z").toEpochMilli() + 0.001, e.epochMs, 0.0005)
    }

    @Test
    fun explainsWhatIsNotAList() {
        refused("", "The text is empty")
        refused("No GP data found", "No satellites found: No GP data found")
        refused("<!DOCTYPE html>\n<html><body>403 Forbidden</body></html>", "web page")
        refused("x".repeat(500), "x".repeat(120) + "...")
        refused("""{"error":"You must be logged in"}""", "You must be logged in")
        refused("[]", "No satellites found")
        refused("""[{"NORAD_CAT_ID":1,"OBJECT_NAME":"A"}]""", "Entry 1 (A): no EPOCH")
        refused("""[{"NORAD_CAT_ID":1""", "Bad JSON")
        refused("[".repeat(100_000), "Bad JSON")
        refused("<ndm><omm>", "Bad XML")
        refused("NORAD_CAT_ID,EPOCH\n1", "Line 2: 1 fields instead of 2")
        refused("<?xml version=\"1.0\"?><!DOCTYPE a [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><a>&x;</a>", "DOCTYPE")
    }

    @Test
    fun readsQuotedCsv() {
        val csv = resource("fossa.csv").lines().filter { it.isNotEmpty() }
        val quoted = csv.joinToString("\r\n") { row -> row.split(',').joinToString(",") { "\"$it\"" } }
        assertEquals(ElementsParser.parse(resource("fossa.csv")).elements, ElementsParser.parse(quoted).elements)
    }

    @Test(timeout = 30_000)
    fun readsBigFiles() {
        val e = one(ISS)
        val many = (1..15_000).map { e.copy(noradId = it, name = "SAT $it") }
        val tle = many.joinToString("\n") { ElementsParser.toTle(it)!! }
        val json = many.joinToString(",", "[", "]") { ElementsParser.toOmmJson(it) }
        assertEquals(15_000, ElementsParser.parse(tle).elements.size)
        assertEquals(15_000, ElementsParser.parse(json).elements.size)
    }
}
