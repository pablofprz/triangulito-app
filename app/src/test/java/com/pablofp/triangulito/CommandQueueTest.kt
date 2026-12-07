package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandQueueTest {

    @Test
    fun `los comandos urgentes conservan su orden entre si`() {
        val q = CommandQueue()
        q.offer("stop")
        q.offer("listen")
        assertEquals("stop", q.next(0))
        q.completed()
        assertEquals("listen", q.next(1))
    }

    @Test
    fun `un urgente tira la telemetria pendiente pero no se adelanta`() {
        val q = CommandQueue()
        q.offer("mic bass=-60")
        q.offer("save")
        q.offer("mic bass=-59")
        q.offer("stop")
        assertEquals(listOf("save", "stop"), q.pending)
    }

    @Test
    fun `al desbordar tira lo perecedero y conserva lo que significa algo`() {
        val q = CommandQueue(limit = 8)
        q.offer("save")
        repeat(30) { q.offer("servo 0 $it") }
        assertTrue("save se perdio en el desborde", q.pending.contains("save"))
        assertTrue(q.pending.size <= 9)
        // The newest position survives; the stale ones are the ones that go.
        assertEquals("servo 0 29", q.pending.last())
    }

    /**
     * A write whose completion callback never arrives used to leave the link mute forever.
     * Silent and permanent, and from outside it looks like the robot ignoring you from some
     * arbitrary moment on.
     */
    @Test
    fun `una escritura sin confirmar no traba la cola para siempre`() {
        val q = CommandQueue(stallMs = 2000L)
        q.offer("play")
        assertEquals("play", q.next(0))       // issued, never completed
        q.offer("stop")
        assertNull("no deberia mandar dos a la vez", q.next(500))
        assertEquals("stop", q.next(2500))    // the watchdog lets the queue move on
    }

    @Test
    fun `clear deja la cola usable`() {
        val q = CommandQueue()
        q.offer("play")
        q.next(0)
        q.clear()
        q.offer("listen")
        assertEquals("listen", q.next(1))
    }
}
