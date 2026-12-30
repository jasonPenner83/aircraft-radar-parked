package com.jason.roadtrip.core

import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

/** The shape of a turn. [angle] is the way out in degrees, 0 = straight on, clockwise. */
enum class Move(val angle: Float) {
    STRAIGHT(0f), SLIGHT_RIGHT(45f), RIGHT(90f), SHARP_RIGHT(135f), UTURN(180f), SHARP_LEFT(-135f), LEFT(-90f), SLIGHT_LEFT(-45f),
    RAMP_RIGHT(40f), RAMP_LEFT(-40f), MERGE(0f), ROUNDABOUT(0f), FERRY(0f), STOP(0f), ARRIVE(0f)
}

/** One instruction, [km] along the route. [text] is for reading, [say] for speaking. */
data class Turn(val km: Double, val move: Move, val text: String, val road: String, val say: String)

object Turns {
    /** Valhalla's numbered maneuver types. Null = nothing the driver has to do. */
    private fun move(type: Int): Move? = when (type) {
        4, 5, 6 -> Move.ARRIVE
        9 -> Move.SLIGHT_RIGHT
        10 -> Move.RIGHT
        11 -> Move.SHARP_RIGHT
        12, 13 -> Move.UTURN
        14 -> Move.SHARP_LEFT
        15 -> Move.LEFT
        16 -> Move.SLIGHT_LEFT
        17, 22 -> Move.STRAIGHT
        18, 20 -> Move.RAMP_RIGHT
        19, 21 -> Move.RAMP_LEFT
        23 -> Move.SLIGHT_RIGHT
        24 -> Move.SLIGHT_LEFT
        25, 37, 38 -> Move.MERGE
        26 -> Move.ROUNDABOUT
        28 -> Move.FERRY
        else -> null
    }

    private fun JSONObject.text(k: String) = if (isNull(k)) "" else optString(k).trim().trimEnd('.')

    fun valhalla(m: JSONObject, km: Double): Turn? {
        val mv = move(m.optInt("type", -1)) ?: return null
        if (mv == Move.ARRIVE) return arrive(km)
        val text = m.text("instruction").ifEmpty { return null }
        val road = m.optJSONArray("street_names")?.let { if (it.length() > 0) it.getString(0) else "" } ?: ""
        return Turn(km, mv, tidy(text), road, aloud(m.text("verbal_pre_transition_instruction").ifEmpty { tidy(text) }))
    }

    /** Keeps two names for a road that has more, and drops the "Continue on" that repeats one of them. */
    fun tidy(s: String) = s.replace(Regex("\\. Continue on .*"), "").replace(Regex("(/[^/]+?)(/[^/]+?)+(?= toward |$)"), "$1")

    /** Road numbers the way people say them. */
    fun aloud(s: String) = s.replace(Regex("\\bPTH (?=\\d)"), "Highway ").replace(Regex("\\bonto (?=\\d+[A-Z]?\\b(?! ?(st|nd|rd|th|Street|Avenue)\\b))"), "onto Highway ")

    private fun arrive(km: Double) = Turn(km, Move.ARRIVE, "Arrive at your destination", "", "You have arrived")

    fun osrm(step: JSONObject, km: Double): Turn? {
        val m = step.optJSONObject("maneuver") ?: return null
        val type = m.optString("type")
        val way = m.optString("modifier")
        if (type in listOf("depart", "new name", "notification", "exit roundabout", "exit rotary")) return null
        if (type == "continue" && way == "straight") return null
        val road = listOf(step.text("ref"), step.text("name")).filter { it.isNotEmpty() }.distinct().joinToString(", ")
        val mv = when {
            type == "arrive" -> Move.ARRIVE
            type.startsWith("round") || type == "rotary" -> Move.ROUNDABOUT
            type == "merge" -> Move.MERGE
            type == "on ramp" || type == "off ramp" -> if (way.contains("left")) Move.RAMP_LEFT else Move.RAMP_RIGHT
            way == "uturn" -> Move.UTURN
            way == "sharp right" -> Move.SHARP_RIGHT
            way == "sharp left" -> Move.SHARP_LEFT
            way == "slight right" -> Move.SLIGHT_RIGHT
            way == "slight left" -> Move.SLIGHT_LEFT
            way == "right" -> Move.RIGHT
            way == "left" -> Move.LEFT
            else -> Move.STRAIGHT
        }
        val onto = step.text("destinations").let { if (it.isNotEmpty()) " toward $it" else if (road.isNotEmpty()) " onto $road" else "" }
        val exit = step.text("exits").let { if (it.isNotEmpty()) " $it" else "" }
        val text = when (mv) {
            Move.ARRIVE -> return arrive(km)
            Move.ROUNDABOUT -> "At the roundabout, take exit ${m.optInt("exit", 1)}$onto"
            Move.MERGE -> "Merge$onto"
            Move.RAMP_LEFT, Move.RAMP_RIGHT -> (if (type == "off ramp") "Take exit$exit" else "Take the ramp") +
                (if (mv == Move.RAMP_LEFT) " on the left" else " on the right") + onto
            Move.UTURN -> "Make a U-turn$onto"
            Move.STRAIGHT -> "Go straight$onto"
            else -> (if (type == "fork") "Keep " else "Turn ") + way.replace("slight ", if (type == "fork") "" else "slightly ") + onto
        }
        return Turn(km, mv, text, road, text)
    }

    /** "2.4 km", "350 m". */
    fun distance(km: Double): String = when {
        km >= 20 -> "${km.roundToInt()} km"
        km >= 1 -> String.format(Locale.US, "%.1f km", km)
        km >= .3 -> "${(km * 20).roundToInt() * 50} m"
        else -> "${(km * 100).roundToInt() * 10} m"
    }

    fun spoken(km: Double): String {
        if (km < .95) return "${((km * 20).roundToInt() * 50).coerceAtLeast(50)} metres"
        if (km >= 10) return "${km.roundToInt()} kilometres"
        val half = (km * 2).roundToInt() / 2.0
        return if (half == 1.0) "1 kilometre" else if (half % 1 == 0.0) "${half.toInt()} kilometres" else "$half kilometres"
    }

    /** How urgently a turn needs saying: 0 not yet, 1 heads-up on a fast road, 2 get ready, 3 now. */
    fun stage(km: Double, sec: Double, kmh: Double): Int = when {
        sec <= 7 || km <= .05 -> 3
        sec <= 35 || km <= .3 -> 2
        km <= 2.2 && kmh > 75 -> 1
        else -> 0
    }

    fun words(t: Turn, stage: Int, km: Double): String =
        if (stage >= 3) t.say else {
            val you = if (t.move == Move.ARRIVE || t.move == Move.STOP) "you'll " else ""
            "In ${spoken(km)}, $you${aloud(t.text.replace("/", ", ")).replaceFirstChar { it.lowercase() }}"
        }
}
