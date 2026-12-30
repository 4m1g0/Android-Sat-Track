package org.lizardapps.sat

import org.lizardapps.sat.data.Due
import org.lizardapps.sat.data.Group
import org.lizardapps.sat.data.Source
import org.lizardapps.sat.data.View
import org.lizardapps.sat.data.due
import org.lizardapps.sat.data.keepCredentials
import org.lizardapps.sat.data.merge
import org.lizardapps.sat.data.mergeTransmitters
import org.lizardapps.sat.data.slug
import org.lizardapps.sat.core.Elements
import org.lizardapps.sat.core.Transmitter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.lizardapps.sat.ui.PlaceOnMap
import org.lizardapps.sat.ui.StationDraft
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.URL

private const val HOUR = 3_600_000L
private const val NOW = 1_800_000_000_000L

class LogicTest {
    private fun elements(id: Int, name: String, epoch: Double = 0.0) = Elements(name, id, "", epoch, 15.0, 0.0, 0.0, 0.0, 0.0, 0.0)
    private fun source(id: String, enabled: Boolean = true) = Source(id, id, Source.Kind.URL, enabled = enabled)

    @Test fun slugIsSafeAndUnique() {
        assertEquals("fossa-satelites", slug("  FOSSA Satélites ", emptySet()))
        assertEquals("etc-passwd", slug("../../etc/passwd", emptySet()))
        assertEquals("source", slug("¿?", emptySet()))
        assertEquals("amateur-3", slug("Amateur", setOf("amateur", "amateur-2")))
        assertTrue(slug("x".repeat(500), emptySet()).length <= 32)
    }

    @Test fun minHoursHoldsEvenWhenForced() {
        val s = source("a").copy(fetchedMs = NOW - HOUR)
        assertEquals(Due.Wait(NOW + HOUR), due(s, NOW, true, 2))
        assertEquals(Due.NotNeeded, due(s, NOW, false, 2))
        assertEquals(Due.Download, due(s, NOW + HOUR, true, 2))
    }

    @Test fun automaticDownloads() {
        val s = source("a").copy(fetchedMs = NOW - 13 * HOUR)
        assertEquals(Due.Download, due(s, NOW, false, 2))
        assertEquals(Due.NotNeeded, due(s.copy(updateHours = 24), NOW, false, 2))
        assertEquals(Due.NotNeeded, due(s.copy(updateHours = 0), NOW, false, 2))
        assertEquals(Due.Download, due(s.copy(updateHours = 0), NOW, true, 2))
        val failed = s.copy(error = "HTTP 500", triedMs = NOW - 60_000)
        assertEquals(Due.NotNeeded, due(failed, NOW, false, 2))
        assertEquals(Due.Download, due(failed, NOW + 600_000, false, 2))
        // A date in the future does not block
        assertEquals(Due.Download, due(s.copy(fetchedMs = NOW + 100 * HOUR), NOW, false, 2))
    }

    @Test fun mergeOfSources() {
        val sources = listOf(source("a"), source("b"), source("off", enabled = false))
        val elements = mapOf(
            "a" to listOf(elements(1, "zeta", 1.0), elements(2, "Beta", 5.0)),
            "b" to listOf(elements(1, "zeta", 2.0)),
            "off" to listOf(elements(3, "gamma")),
        )
        fun shown(view: View, groups: List<Group> = emptyList()) = merge(sources, elements, view, setOf(1, 3), groups).shown.map { it.noradId }

        val all = merge(sources, elements, View.All, emptySet(), emptyList())
        assertEquals(setOf("a", "b"), all.bySource.keys)
        assertEquals(setOf(1, 2), all.all.keys)
        assertEquals(2.0, all.all.getValue(1).epochMs, 0.0)
        assertEquals(listOf(2, 1), shown(View.All))
        assertEquals(listOf(1), shown(View.Favourites))
        assertEquals(1.0, merge(sources, elements, View.Source("a"), emptySet(), emptyList()).shown.last().epochMs, 0.0)
        assertEquals(emptyList<Int>(), shown(View.Source("off")))
        assertEquals(listOf(2, 1), shown(View.Source("gone")))
        assertEquals(listOf(2), shown(View.OfGroup("g"), listOf(Group("g", "G", setOf(2, 3)))))
        assertEquals(listOf(2, 1), shown(View.OfGroup("gone")))
    }

    @Test fun passwordStaysWithItsHost() {
        fun keep(from: String, to: String) = keepCredentials(URL(from), URL(to))
        assertTrue(keep("https://a.example/x", "https://A.example/y"))
        assertTrue(keep("http://a.example/x", "https://a.example/x"))
        assertFalse(keep("https://a.example/x", "http://a.example/x"))
        assertFalse(keep("https://a.example/x", "https://b.example/x"))
        assertFalse(keep("https://a.example/x", "https://a.example.evil.org/x"))
    }

    @Test fun transmittersOfTheUserComeFirst() {
        val database = listOf(Transmitter("dead", 1, "", alive = false), Transmitter("live", 1, ""), Transmitter("edited", 1, "old"))
        val user = listOf(Transmitter("edited", 1, "new", manual = true))
        val merged = mergeTransmitters(database, user).getValue(1)
        assertEquals(listOf("edited", "live", "dead"), merged.map { it.id })
        assertEquals("new", merged.first().description)
    }

    @Test fun aPlaceOnTheMapComesBackToItsForm() {
        val form = StationDraft(2, "Roof", "40°25'N", "", "12")
        PlaceOnMap.ask(form, null)
        assertEquals("cancelled: as it was", form, PlaceOnMap.finish(true))
        assertNull("it was not of the welcome", PlaceOnMap.take(welcome = true))
        assertEquals(form, PlaceOnMap.take(welcome = false))
        PlaceOnMap.ask(form, 1.0 to 2.0)
        PlaceOnMap.tapped(-33.5, 151.25)
        PlaceOnMap.finish(true)
        assertEquals(form.copy(lat = "-33.500000", lon = "151.250000"), PlaceOnMap.take(welcome = false))
        assertNull("only once", PlaceOnMap.take(welcome = false))
    }
}
