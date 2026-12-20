package app.zxtune.playback.service

import kotlin.random.Random

internal class FiniteShuffle<Id : Any> private constructor(
    private val order: List<Id>,
    private val members: Set<Id>,
) {
    constructor(ids: List<Id>, initial: Id?, random: Random) :
        this(anchoredAtStart(ids, initial, random), ids.toSet())

    fun reconcile(ids: List<Id>, random: Random): FiniteShuffle<Id> {
        val live = ids.toSet()
        if (live == members) return this
        if (members.containsAll(live)) return FiniteShuffle(order, live)
        return FiniteShuffle(ids.shuffled(random), live)
    }

    fun move(forward: Boolean, boundary: Id?): Sequence<Id> {
        val index = boundary?.let(order::indexOf) ?: -1
        val candidates = if (forward) {
            order.subList(index + 1, order.size).asSequence()
        } else if (index >= 0) {
            order.subList(0, index).asReversed().asSequence()
        } else {
            emptySequence()
        }
        return candidates.filter { it in members } // Keep removed IDs as boundaries only.
    }

    private companion object {
        fun <Id : Any> anchoredAtStart(ids: List<Id>, boundary: Id?, random: Random): List<Id> {
            val (anchor, others) = ids.partition { it == boundary }
            return anchor + others.shuffled(random)
        }
    }
}
