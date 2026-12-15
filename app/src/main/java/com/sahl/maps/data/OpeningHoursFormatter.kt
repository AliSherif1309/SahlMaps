package com.sahl.maps.data

sealed class OpenStatus {
    data class OpenClosesAt(val closesAtMillis: Long) : OpenStatus()
    data class ClosedOpensAt(val opensAtMillis: Long) : OpenStatus()
    data object Open24H : OpenStatus()
    data object Unknown : OpenStatus()
}

object OpeningHoursFormatter {

    private const val TWENTY_THREE_HOURS_MS = 23L * 60L * 60L * 1000L
    private const val MERGE_GAP_MS = 60L * 1000L

    fun status(ranges: List<OpeningRange>, nowMillis: Long): OpenStatus {
        if (ranges.isEmpty()) return OpenStatus.Unknown

        val merged = mergeRanges(ranges)
        val active = merged.firstOrNull { nowMillis in it.startMillis until it.endMillis }
        if (active != null) {
            return if (active.endMillis - active.startMillis >= TWENTY_THREE_HOURS_MS) {
                OpenStatus.Open24H
            } else {
                OpenStatus.OpenClosesAt(active.endMillis)
            }
        }

        val next = merged.firstOrNull { it.startMillis > nowMillis }
        return if (next != null) {
            OpenStatus.ClosedOpensAt(next.startMillis)
        } else {
            OpenStatus.Unknown
        }
    }

    private fun mergeRanges(ranges: List<OpeningRange>): List<OpeningRange> {
        val sorted = ranges.filter { it.endMillis > it.startMillis }.sortedBy { it.startMillis }
        if (sorted.isEmpty()) return emptyList()
        val out = mutableListOf(sorted.first())
        for (i in 1 until sorted.size) {
            val prev = out.last()
            val cur = sorted[i]
            if (cur.startMillis <= prev.endMillis + MERGE_GAP_MS) {
                out[out.lastIndex] = OpeningRange(prev.startMillis, maxOf(prev.endMillis, cur.endMillis))
            } else {
                out.add(cur)
            }
        }
        return out
    }
}
