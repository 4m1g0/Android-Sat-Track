package org.lizardapps.sat.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import java.math.BigDecimal
import java.math.MathContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import kotlin.math.roundToLong

/** What came out of a file or a download. [errors] has one line of text for each entry that was refused, with its line number or name. */
data class ParseResult(val elements: List<Elements>, val errors: List<String>, val format: String)

private const val DAY_MS = 86_400_000L
private const val DAY_US = 86_400_000_000L
private const val TLE_DAY_UNIT_US = 864L                    // the 8th decimal of a day in a TLE epoch
private const val ALPHA5 = "ABCDEFGHJKLMNPQRSTUVWXYZ"       // A is 10; no I and no O
private val EPOCH = Regex("""(\d{4})-(\d\d)-(\d\d)[T ](\d\d):(\d\d):(\d\d(?:\.\d+)?)(?:Z|\+00:00)?""")
private val INTL_DES = Regex("""(\d{4})-(\d{3}[A-Z]{0,3})""")
private val TLE_INTL_DES = Regex("""(\d\d)(\d{3}[A-Z]{0,3})""")

object ElementsParser {
    /** Detects the format: TLE (2 or 3 lines, with or without "0 "), OMM as JSON, CSV or XML. Never throws: a text that is none of them gives errors. */
    fun parse(text: String): ParseResult {
        val clean = text.replace("\uFEFF", "").trim()
        val found = Found()
        val first = clean.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !isComment(it) }.orEmpty()
        val start = clean.take(1000).lowercase()
        val format = when {
            "<!doctype html" in start || "<html" in start -> "unknown"
            clean.startsWith('<') -> "OMM XML".also { parseXml(clean, found) }
            clean.startsWith('[') || clean.startsWith('{') -> "OMM JSON".also { parseJson(clean, found) }
            ',' in first && ("NORAD_CAT_ID" in first || "MEAN_MOTION" in first) -> "OMM CSV".also { parseCsv(clean, found) }
            else -> {
                parseTle(clean, found)
                if (found.byId.isEmpty() && found.errors.isEmpty()) "unknown" else "TLE"
            }
        }
        if (found.byId.isEmpty() && found.errors.isEmpty()) {
            val quote = clean.take(120).replace(Regex("\\s+"), " ") + if (clean.length > 120) "..." else ""
            found.errors += when {
                clean.isEmpty() -> "The text is empty"
                "<html" in start || "<!doctype html" in start -> "This is a web page, not a list of satellites: $quote"
                else -> "No satellites found: $quote"
            }
        }
        return ParseResult(found.byId.values.toList(), found.errors, format)
    }

    /** The three lines. Null if the catalogue number does not fit even as Alpha-5 (over 339999). */
    fun toTle(e: Elements): String? {
        val id = when (e.noradId) {
            in 0..99_999 -> "%05d".format(Locale.ROOT, e.noradId)
            in 100_000..339_999 -> "${ALPHA5[e.noradId / 10_000 - 10]}%04d".format(Locale.ROOT, e.noradId % 10_000)
            else -> return null
        }
        val units = ((e.epochMs * 1000).roundToLong() + TLE_DAY_UNIT_US / 2).floorDiv(TLE_DAY_UNIT_US)
        val perDay = DAY_US / TLE_DAY_UNIT_US
        val date = LocalDate.ofEpochDay(units.floorDiv(perDay))
        val intl = INTL_DES.matchEntire(e.intlDes)?.let { it.groupValues[1].takeLast(2) + it.groupValues[2] } ?: e.intlDes.take(8)
        val ndot = (abs(e.meanMotionDot) * 1e8).roundToLong().coerceAtMost(99_999_999)
        val line1 = "1 %s%c %-8s %02d%03d.%08d %c.%08d %s %s 0 %4d".format(
            Locale.ROOT, id, e.classification.firstOrNull() ?: 'U', intl, date.year % 100, date.dayOfYear, units.mod(perDay),
            if (e.meanMotionDot < 0) '-' else ' ', ndot, exponential(e.meanMotionDdot), exponential(e.bstar), e.elementSet % 10_000,
        )
        val line2 = "2 %s %8.4f %8.4f %07d %8.4f %8.4f %11.8f%5d".format(
            Locale.ROOT, id, e.inclination, e.raan, (e.eccentricity * 1e7).roundToLong().coerceIn(0, 9_999_999), e.argPerigee,
            e.meanAnomaly, e.meanMotion, e.revAtEpoch % 100_000,
        )
        val name = e.name.replace(Regex("\\p{Cntrl}"), " ").take(24).padEnd(24)
        return "$name\n$line1${checksum(line1)}\n$line2${checksum(line2)}"
    }

    /** Celestrak-like OMM JSON object, also what the globe page receives (satellite.js json2satrec). */
    fun toOmmJson(e: Elements): String = buildJsonObject {
        val us = (e.epochMs * 1000).roundToLong()
        val time = LocalDateTime.ofEpochSecond(us.floorDiv(1_000_000L), us.mod(1_000_000L).toInt() * 1000, ZoneOffset.UTC)
        put("OBJECT_NAME", e.name)
        put("OBJECT_ID", e.intlDes)
        put("EPOCH", "%04d-%02d-%02dT%02d:%02d:%02d.%06d".format(
            Locale.ROOT, time.year, time.monthValue, time.dayOfMonth, time.hour, time.minute, time.second, time.nano / 1000))
        put("MEAN_MOTION", e.meanMotion)
        put("ECCENTRICITY", e.eccentricity)
        put("INCLINATION", e.inclination)
        put("RA_OF_ASC_NODE", e.raan)
        put("ARG_OF_PERICENTER", e.argPerigee)
        put("MEAN_ANOMALY", e.meanAnomaly)
        put("EPHEMERIS_TYPE", 0)
        put("CLASSIFICATION_TYPE", e.classification)
        put("NORAD_CAT_ID", e.noradId)
        put("ELEMENT_SET_NO", e.elementSet)
        put("REV_AT_EPOCH", e.revAtEpoch)
        put("BSTAR", e.bstar)
        put("MEAN_MOTION_DOT", e.meanMotionDot)
        put("MEAN_MOTION_DDOT", e.meanMotionDdot)
    }.toString()
}

private class Found {
    val byId = LinkedHashMap<Int, Elements>()
    val errors = mutableListOf<String>()

    fun add(e: Elements) {
        val old = byId[e.noradId]
        if (old == null || e.epochMs > old.epochMs) byId[e.noradId] = e
    }

    /** One OMM record, whatever the file format was. */
    fun addOmm(fields: Map<String, String>, where: String) {
        try {
            add(fromOmm(fields))
        } catch (e: RuntimeException) {
            val name = fields["OBJECT_NAME"]?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            errors += "$where$name: ${e.message}"
        }
    }
}

private fun isComment(line: String) = line.startsWith('#') || line.startsWith("//") || line.startsWith(';')

// ---- TLE

/** Longer than any name line, so that names such as "1 WORLDVIEW" are not taken for elements. */
private fun isTleLine(line: String, number: Char) = line.length > 50 && line[0] == number && line[1] == ' '

private fun parseTle(text: String, found: Found) {
    var name: String? = null
    var first: String? = null
    var firstNumber = 0

    fun dropFirst() {
        if (first != null) found.errors += "Line $firstNumber: TLE line 1 without line 2"
        if (first != null) name = null
        first = null
    }

    var number = 0
    for (raw in text.lineSequence()) {
        number++
        val line = raw.trim()
        if (line.isEmpty() || isComment(line)) continue
        when {
            isTleLine(line, '1') -> {
                dropFirst()
                first = line
                firstNumber = number
            }
            isTleLine(line, '2') -> {
                val one = first
                if (one == null) {
                    found.errors += "Line $number: TLE line 2 without line 1"
                } else {
                    try {
                        found.add(fromTle(name, one, line, firstNumber, number))
                    } catch (e: RuntimeException) {
                        found.errors += e.message + name?.let { " ($it)" }.orEmpty()
                    }
                }
                first = null
                name = null
            }
            else -> {
                dropFirst()
                name = line.removePrefix("0 ").trim()
            }
        }
    }
    dropFirst()
}

private fun checksum(line: String) = line.take(68).sumOf { if (it in '0'..'9') it - '0' else if (it == '-') 1 else 0 } % 10

private fun checkLine(line: String, number: Int, blanks: IntArray, dots: IntArray) {
    require(line.length >= 68) { "Line $number: TLE line too short (${line.length} characters)" }
    require(line.length == 68 || line[68] == ' ' || line[68] - '0' == checksum(line)) {
        "Line $number: wrong checksum ${line[68]}, expected ${checksum(line)}"
    }
    require(blanks.all { line[it] == ' ' } && dots.all { line[it] == '.' }) { "Line $number: TLE columns out of place" }
}

private fun fromTle(name: String?, one: String, two: String, n1: Int, n2: Int): Elements {
    checkLine(one, n1, intArrayOf(1, 8, 17, 32, 43, 52, 61, 63), intArrayOf(23))
    checkLine(two, n2, intArrayOf(1, 7, 16, 25, 33, 42, 51), intArrayOf(11, 20, 37, 46, 54))
    val id = catalogNumber(one.substring(2, 7), n1)
    require(catalogNumber(two.substring(2, 7), n2) == id) { "Line $n2: lines 1 and 2 are of different satellites" }

    fun number(line: String, from: Int, to: Int, n: Int): Double {
        val s = line.substring(from, to).trim()
        return requireNotNull(s.toDoubleOrNull()?.takeIf { it.isFinite() }) { "Line $n: bad number '$s'" }
    }

    fun integer(from: Int, to: Int, line: String, n: Int): Int {
        val s = line.substring(from, to).trim()
        return if (s.isEmpty()) 0 else requireNotNull(s.toIntOrNull()) { "Line $n: bad number '$s'" }
    }

    fun implied(from: Int): Double {
        val field = one.substring(from, from + 8)
        if (field.isBlank()) return 0.0
        val mantissa = field.substring(1, 6).trim()
        val exponent = field.substring(6).trim().toIntOrNull()
        require(mantissa.isNotEmpty() && mantissa.all { it in '0'..'9' } && exponent != null) { "Line $n1: bad number '$field'" }
        val value = "0.${mantissa}e$exponent".toDouble()
        return if (field[0] == '-') -value else value
    }

    val yy = integer(18, 20, one, n1)
    val day = one.substring(20, 23).trim().toIntOrNull()
    val fraction = one.substring(24, 32).trim()
    require(day != null && day in 1..366 && fraction.length in 1..8 && fraction.all { it in '0'..'9' }) { "Line $n1: bad epoch" }
    val year = if (yy < 57) 2000 + yy else 1900 + yy
    val units = fraction.padEnd(8, '0').toLong()
    val epochMs = (LocalDate.of(year, 1, 1).toEpochDay() + day - 1) * DAY_MS + units * TLE_DAY_UNIT_US / 1000.0

    val des = one.substring(9, 17).trim()
    val intlDes = TLE_INTL_DES.matchEntire(des)?.let {
        val y = it.groupValues[1].toInt()
        "${if (y < 57) 2000 + y else 1900 + y}-${it.groupValues[2]}"
    } ?: des

    return checked(Elements(
        name = name?.takeIf { it.isNotEmpty() } ?: id.toString(),
        noradId = id,
        intlDes = intlDes,
        epochMs = epochMs,
        meanMotion = number(two, 52, 63, n2),
        eccentricity = "0.${two.substring(26, 33).replace(' ', '0')}".toDoubleOrNull() ?: error("Line $n2: bad eccentricity"),
        inclination = number(two, 8, 16, n2),
        raan = number(two, 17, 25, n2),
        argPerigee = number(two, 34, 42, n2),
        meanAnomaly = number(two, 43, 51, n2),
        bstar = implied(53),
        meanMotionDot = number(one, 33, 43, n1),
        meanMotionDdot = implied(44),
        elementSet = integer(64, 68, one, n1),
        revAtEpoch = integer(63, 68, two, n2),
        classification = one.substring(7, 8).trim().ifEmpty { "U" },
    ))
}

internal fun catalogNumber(field: String, line: Int): Int {
    val s = field.trim()
    val letter = if (s.length == 5) ALPHA5.indexOf(s[0]) else -1
    val digits = if (letter >= 0) s.substring(1) else s
    require(digits.isNotEmpty() && digits.all { it in '0'..'9' }) { "Line $line: bad catalogue number '$s'" }
    return if (letter >= 0) (letter + 10) * 10_000 + digits.toInt() else digits.toInt()
}

private fun checked(e: Elements): Elements {
    require(e.meanMotion > 0) { "mean motion ${e.meanMotion} is not positive" }
    require(e.eccentricity >= 0 && e.eccentricity < 1) { "eccentricity ${e.eccentricity} is not an orbit around the Earth" }
    return e
}

/** An implied decimal point field of a TLE: " 43986-4" is 0.43986e-4. */
private fun exponential(value: Double): String {
    if (value == 0.0) return " 00000+0"
    val rounded = BigDecimal.valueOf(abs(value)).round(MathContext(5))
    var exponent = (rounded.precision() - rounded.scale()).coerceAtMost(9)
    var mantissa = rounded.movePointRight(5 - exponent).toLong().coerceAtMost(99_999)
    if (exponent < -9) {
        exponent = -9
        mantissa = rounded.movePointRight(14).toDouble().roundToLong()
        if (mantissa == 0L) return " 00000+0"
    }
    return "%c%05d%c%d".format(Locale.ROOT, if (value < 0) '-' else ' ', mantissa, if (exponent < 0) '-' else '+', abs(exponent))
}

// ---- OMM

private fun fromOmm(fields: Map<String, String>): Elements {
    fun text(key: String) = fields[key]?.trim().orEmpty()

    fun required(key: String): Double {
        val s = text(key)
        require(s.isNotEmpty()) { "no $key" }
        return requireNotNull(s.toDoubleOrNull()?.takeIf { it.isFinite() }) { "bad $key '$s'" }
    }

    fun optional(key: String) = if (text(key).isEmpty()) 0.0 else required(key)

    val id = text("NORAD_CAT_ID").toIntOrNull()
    require(id != null && id in 0..999_999_999) { "no valid NORAD_CAT_ID" }
    return checked(Elements(
        name = text("OBJECT_NAME").ifEmpty { id.toString() },
        noradId = id,
        intlDes = text("OBJECT_ID"),
        epochMs = epochMs(requireNotNull(text("EPOCH").ifEmpty { null }) { "no EPOCH" }),
        meanMotion = required("MEAN_MOTION"),
        eccentricity = required("ECCENTRICITY"),
        inclination = required("INCLINATION"),
        raan = required("RA_OF_ASC_NODE"),
        argPerigee = required("ARG_OF_PERICENTER"),
        meanAnomaly = required("MEAN_ANOMALY"),
        bstar = optional("BSTAR"),
        meanMotionDot = optional("MEAN_MOTION_DOT"),
        meanMotionDdot = optional("MEAN_MOTION_DDOT"),
        elementSet = optional("ELEMENT_SET_NO").toInt(),
        revAtEpoch = optional("REV_AT_EPOCH").toInt(),
        classification = text("CLASSIFICATION_TYPE").ifEmpty { "U" },
    ))
}

private fun epochMs(s: String): Double {
    val m = requireNotNull(EPOCH.matchEntire(s)) { "bad EPOCH '$s'" }
    val (year, month, day, hour, minute, second) = m.destructured
    require(hour.toInt() < 24 && minute.toInt() < 60 && second.toDouble() < 61) { "bad EPOCH '$s'" }
    val date = try {
        LocalDate.of(year.toInt(), month.toInt(), day.toInt())
    } catch (e: java.time.DateTimeException) {
        throw IllegalArgumentException("bad EPOCH '$s'", e)
    }
    return date.toEpochDay() * DAY_MS + hour.toInt() * 3_600_000.0 + minute.toInt() * 60_000.0 + second.toDouble() * 1000
}

private fun parseJson(text: String, found: Found) {
    val root: JsonElement = try {
        Json.parseToJsonElement(text)
    } catch (e: IllegalArgumentException) {
        found.errors += "Bad JSON: ${e.message?.lineSequence()?.first()?.take(200)}"
        return
    } catch (e: StackOverflowError) {
        found.errors += "Bad JSON: nested too deeply"
        return
    }
    val entries = root as? JsonArray ?: listOf(root)
    entries.forEachIndexed { i, entry ->
        if (entry !is JsonObject || ("NORAD_CAT_ID" !in entry && "MEAN_MOTION" !in entry)) {
            // a lone object without elements is an error message of a server, which the caller quotes
            if (root is JsonArray) found.errors += "Entry ${i + 1}: not an OMM object"
        } else {
            val fields = HashMap<String, String>()
            for ((key, value) in entry) if (value is JsonPrimitive && value !is JsonNull) fields[key] = value.content
            found.addOmm(fields, "Entry ${i + 1}")
        }
    }
}

private fun parseCsv(text: String, found: Found) {
    var header: List<String>? = null
    val row = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var line = 1
    var rowLine = 1

    fun endRow() {
        row += cell.toString().trim()
        cell.clear()
        val names = header
        if ((row.size > 1 || row[0].isNotEmpty()) && !isComment(row[0])) {
            if (names == null) header = row.toList()
            else if (row.size != names.size) found.errors += "Line $rowLine: ${row.size} fields instead of ${names.size}"
            else found.addOmm(names.indices.associate { names[it] to row[it] }, "Line $rowLine")
        }
        row.clear()
    }

    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '\n') line++
        when {
            quoted && c == '"' && text.getOrNull(i + 1) == '"' -> {
                cell.append('"')
                i++
            }
            c == '"' -> quoted = !quoted
            quoted -> cell.append(c)
            c == ',' -> {
                row += cell.toString().trim()
                cell.clear()
            }
            c == '\n' -> {
                endRow()
                rowLine = line
            }
            else -> cell.append(c)
        }
        i++
    }
    endRow()
}

private fun parseXml(text: String, found: Found) {
    // Entities can only be declared in a DOCTYPE, which no OMM has: refusing it works the same with the parsers of the JVM and of Android.
    if ("<!DOCTYPE" in text) {
        found.errors += "XML with a DOCTYPE is not accepted"
        return
    }
    val handler = object : DefaultHandler() {
        val fields = HashMap<String, String>()
        val content = StringBuilder()
        var count = 0

        private fun tag(localName: String, qName: String) = qName.ifEmpty { localName }.substringAfter(':')

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            if (tag(localName, qName) == "segment") fields.clear()
            content.clear()
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            content.append(ch, start, length)
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            val tag = tag(localName, qName)
            if (tag == "segment") found.addOmm(fields, "Entry ${++count}")
            else if (content.isNotBlank()) fields[tag] = content.toString().trim()
            content.clear()
        }
    }
    try {
        SAXParserFactory.newInstance().newSAXParser().parse(InputSource(StringReader(text)), handler)
    } catch (e: Exception) {
        found.errors += "Bad XML: ${e.message?.take(200)}"
    }
}
