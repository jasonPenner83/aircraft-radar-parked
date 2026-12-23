package com.jason.roadtrip.core

/**
 * A reported condition on part of the route, or an [event]: a closure or an incident. [title] and [more]
 * are the province's own words. [updated] is 0 when the province didn't say.
 */
data class Road(
    val from: Double, val to: Double, val risk: Risk, val title: String, val more: List<String>,
    val road: String, val updated: Long, val event: Boolean,
) {
    val closed get() = risk == Risk.SEVERE && (event || title.contains("closed", true))
}

/** What the provinces said about the roads at [at]. [missing] names the ones that didn't answer. */
class RoadReport(val at: Long, val roads: List<Road>, val missing: List<String>) {
    /** "bare 640 km, partly covered 90 km" from [fromKm] on, longest first. */
    fun summary(fromKm: Double, toKm: Double): String {
        val by = LinkedHashMap<String, Double>()
        for (r in roads) if (!r.event && r.to > fromKm) by.merge(r.title.lowercase(), r.to - maxOf(r.from, fromKm), Double::plus)
        val rest = toKm - fromKm - by.values.sum()
        val l = by.entries.sortedByDescending { it.value }.map { "${it.key} ${Math.round(it.value).coerceAtLeast(1)} km" }
        return (if (rest > 25) l + "no report ${rest.toInt()} km" else l).joinToString(", ")
    }

    fun on(old: Route, new: Route) = RoadReport(at, roads.mapNotNull { r ->
        val a = new.snap(old.pointAt(r.from))
        val b = new.snap(old.pointAt(r.to))
        if (a.offKm > .5 || b.offKm > .5 || b.km < a.km) null else r.copy(from = a.km, to = b.km)
    }, missing)
}
