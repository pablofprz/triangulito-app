package com.pablofp.triangulito

import java.util.ArrayDeque

/**
 * The outbound queue for the BLE link, on its own so it can be tested.
 *
 * BLE allows exactly one outstanding write per connection, so everything queues and the
 * completion callback drains it. Three rules, each of them paid for:
 *
 * - Commands that mean something keep their order. An earlier version sent urgent ones to the
 *   FRONT, which inverted the order between them: a "stop" queued before a "listen" was
 *   delivered after it, and the robot sat still while the music played.
 * - Stale position updates and telemetry are dropped rather than delivered late; they are
 *   worth nothing once overtaken, and a backlog of them in front of a "stop" is what "takes
 *   ages to stop" looks like from the outside.
 * - A write whose completion never arrives must not wedge the queue forever. That failure is
 *   silent and permanent, and it looks exactly like the robot ignoring you from some random
 *   moment on.
 */
class CommandQueue(
    private val limit: Int = 12,
    private val stallMs: Long = 2000L,
) {

    private val queue = ArrayDeque<String>()
    private var writing = false
    private var writingSince = 0L

    companion object {
        /** Commands whose delivery matters and whose order between them is meaning. */
        fun isUrgent(line: String) = line == "stop" || line == "play" || line == "listen"

        /** Lines that are only worth sending while fresh. */
        fun isPerishable(line: String) = line.startsWith("servo ") || line.startsWith("mic ")
    }

    val pending: List<String> get() = synchronized(this) { queue.toList() }
    val busy: Boolean get() = synchronized(this) { writing }

    fun offer(line: String) = synchronized(this) {
        if (isUrgent(line)) {
            // Clearing the telemetry backlog is what makes these prompt, without reordering.
            queue.removeAll { it.startsWith("mic ") }
            queue.addLast(line)
        } else {
            if (queue.size >= limit) {
                val stale = queue.firstOrNull { isPerishable(it) }
                if (stale != null) queue.remove(stale) else queue.pollFirst()
            }
            queue.addLast(line)
        }
    }

    /** The next line to write, or null when busy or empty. */
    fun next(nowMs: Long): String? = synchronized(this) {
        if (writing && nowMs - writingSince < stallMs) return null
        val line = queue.pollFirst() ?: return null
        writing = true
        writingSince = nowMs
        line
    }

    /** The write finished, successfully or not. */
    fun completed() = synchronized(this) { writing = false }

    fun clear() = synchronized(this) {
        queue.clear()
        writing = false
    }
}
