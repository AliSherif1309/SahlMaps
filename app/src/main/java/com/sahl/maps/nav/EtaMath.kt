package com.sahl.maps.nav

import com.sahl.maps.data.NavStep

/**
 * Remaining-time estimate that follows where the traffic delay actually is,
 * using the cumulative travel time TomTom gives for each instruction.
 * Falls back to a plain distance ratio when that data is missing.
 */
object EtaMath {

    fun remainingSeconds(
        steps: List<NavStep>,
        alongMeters: Double,
        routeLengthMeters: Double,
        routeTravelSeconds: Int
    ): Int {
        val ratioFallback = {
            val ratio = ((routeLengthMeters - alongMeters) / routeLengthMeters.coerceAtLeast(1.0)).coerceIn(0.0, 1.0)
            Math.round(routeTravelSeconds * ratio).toInt()
        }
        if (routeLengthMeters <= 1.0 || routeTravelSeconds <= 0) return ratioFallback()

        // (distance, elapsed seconds) anchors: start, every timed instruction, end.
        val anchors = ArrayList<Pair<Double, Double>>()
        anchors.add(0.0 to 0.0)
        for (s in steps) {
            if (s.routeOffsetSeconds < 0) continue
            val d = s.routeOffsetMeters.toDouble()
            val t = s.routeOffsetSeconds.toDouble()
            val last = anchors.last()
            if (d > last.first && t >= last.second && d < routeLengthMeters && t <= routeTravelSeconds) {
                anchors.add(d to t)
            }
        }
        anchors.add(routeLengthMeters to routeTravelSeconds.toDouble())
        if (anchors.size < 3) return ratioFallback()

        val along = alongMeters.coerceIn(0.0, routeLengthMeters)
        var elapsed = routeTravelSeconds.toDouble()
        for (i in 0 until anchors.size - 1) {
            val (d0, t0) = anchors[i]
            val (d1, t1) = anchors[i + 1]
            if (along <= d1) {
                val f = if (d1 > d0) (along - d0) / (d1 - d0) else 0.0
                elapsed = t0 + (t1 - t0) * f
                break
            }
        }
        return Math.round(routeTravelSeconds - elapsed).toInt().coerceAtLeast(0)
    }
}
