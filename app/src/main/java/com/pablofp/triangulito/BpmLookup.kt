package com.pablofp.triangulito

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Looks up a track's tempo in a public database, given its name.
 *
 * Why it exists: Spotify will not let its audio be captured, so the only thing available
 * about what is playing is the title and the artist ([NowPlaying]). Turning that into a tempo
 * needs somebody else's measurement.
 *
 * **Its coverage was measured before it was built, and it is partial.** On ten tracks of the
 * kind of music this is for, the only database that answers without credentials returned a
 * usable tempo for four: four had no value stored and two were not found by name at all. So
 * this is a mode that sometimes works, and the one thing it must never do is fail quietly -
 * every outcome below is a distinct, named result, and the screen says which one happened.
 * A source that is wrong half the time and silent about it is the exact shape of bug this
 * project keeps paying for.
 *
 * Only the track name leaves the phone. No account, no identifier, nothing about who is
 * listening.
 */
object BpmLookup {

    private const val SEARCH = "https://api.deezer.com/search"
    private const val TRACK = "https://api.deezer.com/track"

    /** What the robot can be told, plus what to show. */
    data class Found(val bpm: Float, val title: String, val artist: String)

    sealed interface Result {
        data class Ok(val found: Found) : Result
        /** The track exists in the database but has no tempo stored. */
        data class NoTempo(val title: String) : Result
        /** Nothing matched the name. */
        data object NotFound : Result
        /** Network, or an answer that did not parse. */
        data class Failed(val why: String) : Result
    }

    private val json = Json { ignoreUnknownKeys = true }

    // ------------------------------------------------------------------ pure, so testable

    /**
     * Strip what streaming services add to a title and databases do not have.
     *
     * "De Música Ligera - Remasterizado 2007" and "Mi Tema (feat. Alguien)" miss by name
     * against a catalogue that stores the plain title, and a miss here is indistinguishable
     * from the track not existing.
     */
    fun cleanTitle(raw: String): String {
        var t = raw
        // Everything from a dash-separated suffix onwards: remaster, version, live, mix.
        t = t.replace(Regex("""\s+-\s+(?i)(remaster|remasteriz|version|versión|live|mono|stereo|single|radio|album|edit|mix|from\b|feat).*$"""), "")
        // Bracketed additions, which are almost always the same kind of thing.
        t = t.replace(Regex("""\s*[(\[][^)\]]*(?i)(remaster|remasteriz|version|versión|live|feat|con |mix|edit|bonus|deluxe)[^)\]]*[)\]]"""), "")
        return t.trim().ifBlank { raw.trim() }
    }

    /** Deezer's own field syntax first: it is far more precise than a bag of words. */
    fun searchUrl(artist: String, title: String, exact: Boolean): String {
        val q = if (exact && artist.isNotBlank()) """artist:"$artist" track:"$title""""
        else listOf(artist, title).filter { it.isNotBlank() }.joinToString(" ")
        return "$SEARCH?q=" + URLEncoder.encode(q, "UTF-8")
    }

    fun trackUrl(id: Long): String = "$TRACK/$id"

    fun parseFirstId(body: String): Long? = runCatching {
        json.parseToJsonElement(body).jsonObject["data"]?.jsonArray
            ?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.long
    }.getOrNull()

    /** @return the track with whatever tempo it has; a bpm of 0 means "no value stored". */
    fun parseTrack(body: String): Found? = runCatching {
        val o: JsonObject = json.parseToJsonElement(body).jsonObject
        Found(
            bpm = o["bpm"]?.jsonPrimitive?.float ?: 0f,
            title = o["title"]?.jsonPrimitive?.content ?: "",
            artist = o["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.content ?: "",
        )
    }.getOrNull()

    /**
     * Bring a tempo into the range the robot's dance is built for by doubling or halving it.
     *
     * Databases disagree about the octave as much as any detector does - the same song is
     * filed at 75 in one place and 150 in another - and both are "right". What matters is
     * that the servos get something they can move at.
     */
    fun fold(bpm: Float, min: Float = 60f, max: Float = 180f): Float {
        var v = bpm
        var guard = 0
        while (v < min && guard++ < 6) v *= 2f
        while (v > max && guard++ < 6) v /= 2f
        return v.coerceIn(min, max)
    }

    // ------------------------------------------------------------------ the part that talks

    private fun fetch(url: String, timeoutMs: Int = 6000): String? {
        var conn: HttpURLConnection? = null
        return runCatching {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                // A generic client name on purpose: nothing identifying goes out of here.
                setRequestProperty("User-Agent", "triangulito/1.0")
            }
            if (conn!!.responseCode !in 200..299) null
            else conn!!.inputStream.bufferedReader().use { it.readText() }
        }.getOrNull().also { runCatching { conn?.disconnect() } }
    }

    /** Blocking. Call it off the main thread. */
    fun lookup(artist: String, rawTitle: String): Result {
        val clean = cleanTitle(rawTitle)
        // Three attempts, narrowest first. The cleaned title is tried last rather than first
        // so an exact match on the real title is never thrown away by the cleaning.
        val urls = listOf(
            searchUrl(artist, rawTitle, exact = true),
            searchUrl(artist, rawTitle, exact = false),
            searchUrl(artist, clean, exact = false),
        ).distinct()

        var reachable = false
        for (url in urls) {
            val body = fetch(url) ?: continue
            reachable = true
            val id = parseFirstId(body) ?: continue
            val track = parseTrack(fetch(trackUrl(id)) ?: continue) ?: continue
            if (track.bpm > 0f) {
                return Result.Ok(track.copy(bpm = fold(track.bpm)))
            }
            // Found by name but with no tempo stored: a real and distinct outcome, not a
            // failure to find it, and the screen has to be able to say which.
            return Result.NoTempo(track.title.ifBlank { rawTitle })
        }
        return if (reachable) Result.NotFound else Result.Failed("sin internet")
    }
}
