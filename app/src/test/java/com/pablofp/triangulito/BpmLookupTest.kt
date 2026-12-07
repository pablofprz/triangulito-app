package com.pablofp.triangulito

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The parsing and the title cleaning, on answers actually captured from the service.
 *
 * Made-up fixtures would prove nothing here: the whole risk in this file is that the real
 * payload has a shape I did not expect. These two are trimmed copies of what the API returned
 * for a track on 07/12/2026, fields and nesting untouched.
 */
class BpmLookupTest {

    /** Real search answer, cut down - the fields that matter and their nesting are intact. */
    private val searchBody = """
        {"data":[{"id":13655314,"readable":true,"title":"El 38","title_short":"El 38",
        "title_version":"","isrc":"ARF099100144","duration":147,"rank":268181,
        "explicit_lyrics":false,"artist":{"id":10911,"name":"Divididos"},
        "album":{"id":1234,"title":"La Era de la Boludez"},"type":"track"}],
        "total":1}
    """.trimIndent()

    private val trackBody = """
        {"id":13655314,"title":"El 38","duration":147,"bpm":150.3,"gain":-13.8,
        "artist":{"id":10911,"name":"Divididos"},"type":"track"}
    """.trimIndent()

    private val noTempoBody = """
        {"id":99,"title":"Idioteque","duration":249,"bpm":0,"gain":-9.1,
        "artist":{"id":399,"name":"Radiohead"},"type":"track"}
    """.trimIndent()

    @Test
    fun `saca el id del primer resultado`() {
        assertEquals(13655314L, BpmLookup.parseFirstId(searchBody))
    }

    @Test
    fun `una busqueda sin resultados no es un id cero`() {
        // The distinction that matters: nothing found has to be null, not a number.
        assertNull(BpmLookup.parseFirstId("""{"data":[],"total":0}"""))
        assertNull(BpmLookup.parseFirstId("""{"error":{"type":"Exception"}}"""))
        assertNull(BpmLookup.parseFirstId("no es json"))
    }

    @Test
    fun `lee el tempo y de quien es`() {
        val f = BpmLookup.parseTrack(trackBody)!!
        assertEquals(150.3f, f.bpm, 0.01f)
        assertEquals("El 38", f.title)
        assertEquals("Divididos", f.artist)
    }

    @Test
    fun `un tema sin tempo cargado se distingue de un error`() {
        val f = BpmLookup.parseTrack(noTempoBody)!!
        assertEquals(0f, f.bpm, 0.01f)       // parsed fine; simply has no value
        assertEquals("Radiohead", f.artist)
        assertNull(BpmLookup.parseTrack("{"))
    }

    @Test
    fun `limpia lo que los streamings le agregan al titulo`() {
        assertEquals("De Música Ligera", BpmLookup.cleanTitle("De Música Ligera - Remasterizado 2007"))
        assertEquals("Mi Tema", BpmLookup.cleanTitle("Mi Tema (feat. Alguien)"))
        assertEquals("Canción", BpmLookup.cleanTitle("Canción - Live at Luna Park"))
        assertEquals("Otra", BpmLookup.cleanTitle("Otra [Remastered]"))
        // And leaves alone what is part of the name.
        assertEquals("Time (You and I)", BpmLookup.cleanTitle("Time (You and I)"))
        assertEquals("El 38", BpmLookup.cleanTitle("El 38"))
        // Never returns nothing: an empty result would search for an empty string.
        assertTrue(BpmLookup.cleanTitle("(Remastered)").isNotBlank())
    }

    @Test
    fun `la consulta exacta usa los campos del servicio y escapa bien`() {
        val url = BpmLookup.searchUrl("Usted Señálemelo", "Mi Pizza", exact = true)
        assertTrue(url.startsWith("https://api.deezer.com/search?q="))
        assertTrue("no escapó el acento: $url", !url.contains("ñ"))
        assertTrue("no usó los campos: $url", url.contains("artist"))
    }

    @Test
    fun `dobla o divide hasta el rango que los servos pueden bailar`() {
        assertEquals(150f, BpmLookup.fold(150f), 0.01f)
        assertEquals(96f, BpmLookup.fold(192f), 0.01f)      // too fast, halved
        assertEquals(90f, BpmLookup.fold(45f), 0.01f)       // too slow, doubled
        assertEquals(60f, BpmLookup.fold(30f), 0.01f)       // doubled, stops as soon as it fits
        assertEquals(96f, BpmLookup.fold(24f), 0.01f)       // doubled twice
        // Whatever comes in, what comes out is danceable.
        for (v in listOf(1f, 20f, 61f, 179f, 400f, 1000f)) {
            val f = BpmLookup.fold(v)
            assertTrue("$v salió $f", f in 60f..180f)
        }
    }
}
