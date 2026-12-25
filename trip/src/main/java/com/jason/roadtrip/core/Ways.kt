package com.jason.roadtrip.core

/** One way to drive between two places. [through] are the spots that make the router take it again later. */
class Way(val route: Route, val roads: String, val through: List<LatLon>)

object Ways {
    private const val SAME_KM = 1.0
    private val NUMBER = Regex("^(?:PTH|PR|Highway|Hwy|HWY|Route)?[ -]?(\\d+[A-Z]?)(?: (?:West|East|North|South))?$")

    /** The two roads that make up most of it, such as "Hwy 16, Yellowhead Highway". */
    fun roads(r: Route): String {
        val km = LinkedHashMap<String, Double>()
        r.turns.zipWithNext { a, b ->
            val name = NUMBER.matchEntire(a.road)?.let { "Hwy ${it.groupValues[1]}" } ?: a.road
            if (name.isNotEmpty()) km.merge(name, b.km - a.km, Double::plus)
        }
        return km.entries.sortedByDescending { it.value }.take(2).filter { it.value > r.totalKm * .1 }.joinToString(", ") { it.key }
    }

    /** Stretches of [r] that leave [other], in km along [r]. Short gaps between them are closed. */
    private fun apart(r: Route, other: Route, from: Double = 0.0, to: Double = other.totalKm): List<Pair<Double, Double>> {
        val step = maxOf(.5, r.totalKm / 400)
        val out = ArrayList<Pair<Double, Double>>()
        var km = 0.0
        while (km < r.totalKm) {
            if (other.snap(r.pointAt(km), from, to).offKm > SAME_KM) {
                val last = out.lastOrNull()
                if (last != null && km - last.second < 8) out[out.size - 1] = last.first to km + step else out += km to km + step
            }
            km += step
        }
        return out
    }

    /** True when [r] is, near enough, the stretch of [other] between two distances. */
    fun same(r: Route, other: Route, from: Double = 0.0, to: Double = other.totalKm): Boolean =
        Math.abs(r.totalKm - (to - from)) < maxOf(3.0, r.totalKm * .03) &&
            apart(r, other, from, to).sumOf { it.second - it.first } < maxOf(2.0, r.totalKm * .02)

    /**
     * Spots that only [r] goes through: the middle of the longest stretch away from each of the [others].
     * One against the usual road alone isn't enough, because a third way can share that stretch.
     */
    fun through(r: Route, others: List<Route>): List<LatLon> {
        val kms = ArrayList<Double>()
        for (o in others) {
            val own = apart(r, o)
            // Already told apart by a spot picked for one of the others.
            if (kms.any { k -> own.any { k > it.first + 1 && k < it.second - 1 } }) continue
            val s = own.maxByOrNull { it.second - it.first } ?: continue
            kms += ((s.first + s.second) / 2).coerceAtMost(r.totalKm)
        }
        return kms.sorted().map { r.pointAt(it) }
    }

    /** The router's favourite first, without near copies of it or of each other. */
    fun sort(l: List<Route>): List<Way> {
        val out = ArrayList<Route>()
        for (r in l) if (out.none { same(r, it) }) out += r
        // The favourite needs no help: it's what the router picks when nothing is asked of it.
        return out.mapIndexed { i, r -> Way(r, roads(r), if (i == 0) emptyList() else through(r, out - r)) }
    }
}
