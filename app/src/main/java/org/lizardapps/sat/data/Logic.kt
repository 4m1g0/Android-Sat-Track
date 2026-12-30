package org.lizardapps.sat.data

import org.lizardapps.sat.core.Elements
import org.lizardapps.sat.core.Transmitter
import java.net.URL
import java.text.Normalizer

// The decisions of the data layer, without Android, so that they can be tested on the computer.

private const val HOUR_MS = 3_600_000L
private const val RETRY_MS = 600_000L

/** A source id that is safe as a file name and is not in [taken]. */
internal fun slug(name: String, taken: Set<String>): String {
    val base = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
        .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(32).trimEnd('-').ifEmpty { "source" }
    return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base-$it" }.first { it !in taken }
}

internal sealed interface Due {
    data object Download : Due
    data object NotNeeded : Due
    data class Wait(val untilMs: Long) : Due
}

/** A date in the future (the clock of the phone was changed) does not block anything. */
internal fun due(source: Source, nowMs: Long, force: Boolean, minHours: Int): Due {
    fun within(sinceMs: Long, lengthMs: Long) = sinceMs > 0 && nowMs - sinceMs in 0 until lengthMs
    return when {
        within(source.fetchedMs, minHours * HOUR_MS) -> if (force) Due.Wait(source.fetchedMs + minHours * HOUR_MS) else Due.NotNeeded
        force -> Due.Download
        source.updateHours == 0 -> Due.NotNeeded
        within(source.fetchedMs, maxOf(source.updateHours, minHours) * HOUR_MS) -> Due.NotNeeded
        source.error != null && within(source.triedMs, RETRY_MS) -> Due.NotNeeded
        else -> Due.Download
    }
}

/** Each satellite once, with its newest elements. */
internal fun newestById(elements: Iterable<Elements>): Map<Int, Elements> {
    val result = LinkedHashMap<Int, Elements>()
    for (e in elements) {
        val old = result[e.noradId]
        if (old == null || e.epochMs > old.epochMs) result[e.noradId] = e
    }
    return result
}

internal fun Source.withElements(elements: Collection<Elements>, nowMs: Long) = copy(
    fetchedMs = nowMs, triedMs = nowMs, error = null, count = elements.size,
    newestEpochMs = elements.maxOfOrNull { it.epochMs } ?: 0.0,
    oldestEpochMs = elements.minOfOrNull { it.epochMs } ?: 0.0,
)

internal class Merged(val bySource: Map<String, List<Elements>>, val all: Map<Int, Elements>, val shown: List<Elements>)

internal fun merge(sources: List<Source>, elements: Map<String, List<Elements>>, view: View, favourites: Set<Int>, groups: List<Group>): Merged {
    val bySource = sources.filter { it.enabled }.associate { it.id to elements[it.id].orEmpty() }
    val all = newestById(bySource.values.asSequence().flatten().asIterable())
    fun members(ids: Set<Int>) = ids.mapNotNull { all[it] }
    val shown: Collection<Elements> = when (view) {
        View.All -> all.values
        View.Favourites -> members(favourites)
        is View.OfGroup -> groups.find { it.id == view.id }?.let { members(it.members) } ?: all.values
        is View.Source ->
            if (sources.none { it.id == view.id }) all.values else newestById(bySource[view.id].orEmpty()).values
    }
    return Merged(bySource, all, shown.sortedWith(compareBy<Elements, String>(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.noradId }))
}

/** Whether the password may follow a redirect: only to the same host, and never from https to http. */
internal fun keepCredentials(from: URL, to: URL): Boolean =
    from.host.equals(to.host, ignoreCase = true) && !(from.protocol == "https" && to.protocol != "https")

/** By satellite: those of the user first (they replace those of the database with the same id), then the alive ones. */
internal fun mergeTransmitters(database: List<Transmitter>, user: List<Transmitter>): Map<Int, List<Transmitter>> {
    val replaced = user.mapTo(HashSet()) { it.id }
    return (user + database.filter { it.id !in replaced }).groupBy { it.noradId }
        .mapValues { (_, list) -> list.sortedWith(compareBy<Transmitter> { !it.manual }.thenBy { !it.alive }) }
}
