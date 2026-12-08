package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Recentring a swing.
 *
 * The thing worth pinning down is the one a careless version gets wrong: the amplitude. If
 * calibrating the middle also narrows the dance, every use of the button makes the robot move
 * less, and nothing on screen would say so.
 */
class RecentreTest {

    private fun width(p: Pair<Float, Float>) = p.second - p.first

    @Test
    fun `moves the swing without changing how wide it is`() {
        val (a, b) = recentre(60f, 120f, 85f)
        assertEquals(55f, a, 0.01f)
        assertEquals(115f, b, 0.01f)
        assertEquals(60f, b - a, 0.01f)
    }

    @Test
    fun `a centre that is already the centre changes nothing`() {
        val (a, b) = recentre(60f, 120f, 90f)
        assertEquals(60f, a, 0.01f)
        assertEquals(120f, b, 0.01f)
    }

    @Test
    fun `near the bottom end the swing slides instead of being squashed`() {
        // Centre at 10 with a 60 degree swing would want -20..40. Clamping each end on its
        // own would give 0..40 - a dance two thirds the size, quietly.
        val p = recentre(60f, 120f, 10f)
        assertEquals(60f, width(p), 0.01f)
        assertEquals(0f, p.first, 0.01f)
        assertEquals(60f, p.second, 0.01f)
    }

    @Test
    fun `near the top end the swing slides instead of being squashed`() {
        val p = recentre(60f, 120f, 175f)
        assertEquals(60f, width(p), 0.01f)
        assertEquals(120f, p.first, 0.01f)
        assertEquals(180f, p.second, 0.01f)
    }

    @Test
    fun `a swing typed backwards stays backwards`() {
        // Someone who calibrated a servo from 120 down to 60 meant that; reversing it would
        // reverse that limb against the others and read as the dance breaking.
        val (a, b) = recentre(120f, 60f, 80f)
        assertEquals(110f, a, 0.01f)
        assertEquals(50f, b, 0.01f)
        assertEquals(-60f, b - a, 0.01f)
    }

    @Test
    fun `a parked servo can still be recentred`() {
        // No width to preserve, so both ends land on the new angle. This is the case that
        // happens when only the arms are dancing and the legs get calibrated anyway.
        val (a, b) = recentre(90f, 90f, 70f)
        assertEquals(70f, a, 0.01f)
        assertEquals(70f, b, 0.01f)
    }
}
