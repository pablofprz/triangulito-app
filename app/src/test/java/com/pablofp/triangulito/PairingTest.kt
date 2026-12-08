package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reading the pairing code.
 *
 * The first case is the one that matters: the literal contents of `qr-triangulito.png`, the
 * image that gets printed and stuck to the robot. Once that sticker exists in the physical
 * world, the app's parser and the printed code are two things that can drift apart, and the
 * failure is a label on a finished robot that the app refuses. So the payload is pinned here,
 * character for character.
 */
class PairingTest {

    /** Exactly what qr-triangulito.png encodes. Change both or neither. */
    private val printed = "triangulito://pair?v=1&name=Triangulito"

    @Test
    fun `the code that is printed on the robot is accepted`() {
        val read = Setup.parse(printed)!!
        assertTrue(read.paired)
        assertEquals("Triangulito", read.robotName)
        assertNull(read.mac)
    }

    @Test
    fun `a code carrying a bluetooth address keeps it`() {
        // The shape the next robots get, so the app can go straight to one of several.
        val read = Setup.parse("triangulito://pair?v=1&name=Rojo&mac=a4:c1:38:9f:0b:21")!!
        assertEquals("Rojo", read.robotName)
        assertEquals("A4:C1:38:9F:0B:21", read.mac)
    }

    @Test
    fun `a malformed address is dropped rather than half believed`() {
        val read = Setup.parse("triangulito://pair?v=1&mac=nope")!!
        assertTrue(read.paired)
        assertNull(read.mac)   // falls back to searching, which is honest about not knowing
    }

    @Test
    fun `a name with a space survives`() {
        val read = Setup.parse("triangulito://pair?v=1&name=Triangulito%20de%20Juan")!!
        assertEquals("Triangulito de Juan", read.robotName)
    }

    @Test
    fun `codes that are not ours are refused`() {
        // Anything else has to come back null so the screen can say so. Accepting a stranger's
        // code and then connecting to whatever is nearby would look like it worked.
        assertNull(Setup.parse("https://example.com"))
        assertNull(Setup.parse("WIFI:S=casa;T=WPA;P=secreto;;"))
        assertNull(Setup.parse(""))
    }

    @Test
    fun `the bare word works, for a code written by hand`() {
        val read = Setup.parse("triangulito")!!
        assertTrue(read.paired)
        assertEquals("Triangulito", read.robotName)
    }
}
