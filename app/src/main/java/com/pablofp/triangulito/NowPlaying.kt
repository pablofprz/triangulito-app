package com.pablofp.triangulito

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import androidx.core.app.NotificationManagerCompat

/**
 * What the phone is playing, read from the media session rather than from the audio.
 *
 * This is the only thing an app can learn about Spotify: Spotify forbids being captured, and
 * that is its decision and not a permission anyone can grant (see the project notes). The
 * session, on the other hand, is public to any app the user has given notification access to,
 * and it carries the title, the artist and whether it is playing right now.
 *
 * What it does NOT carry is a tempo, which is why this is only half of [BpmLookup]'s job.
 */
object NowPlaying {

    data class Track(
        val title: String,
        val artist: String,
        val playing: Boolean,
        /** Which app it is coming from, for the screen. */
        val app: String,
    ) {
        /** Identity for "is this still the same song", and what gets shown. */
        val label: String get() = if (artist.isBlank()) title else "$artist — $title"
    }

    /**
     * Whether this build ships the listener at all.
     *
     * The "lite" build removes it, because Play Protect blocks sideloaded apps that declare
     * one. Asked at runtime by looking for the component rather than from a build flag:
     * either way there is one source of truth, and this one cannot drift from the manifest
     * that actually shipped. Without it the screen would offer a permission that does not
     * exist and send you to a settings page where the app is not listed - a dead end that
     * looks exactly like a bug.
     */
    fun available(ctx: Context): Boolean = runCatching {
        ctx.packageManager.getServiceInfo(
            ComponentName(ctx, NowPlayingService::class.java), 0
        )
        true
    }.getOrDefault(false)

    /** Whether the user has granted notification access. Nothing works without it. */
    fun enabled(ctx: Context): Boolean =
        available(ctx) && runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)
        }.getOrDefault(false)

    /**
     * The session that is playing, or failing that any session at all.
     *
     * Falling back to a paused session on purpose: showing "Spotify, en pausa" is useful,
     * and showing nothing when something is obviously loaded is the kind of silence this
     * project has a rule against.
     */
    fun current(ctx: Context): Track? {
        if (!enabled(ctx)) return null
        val mgr = ctx.getSystemService(MediaSessionManager::class.java) ?: return null
        val component = ComponentName(ctx, NowPlayingService::class.java)
        val sessions = runCatching { mgr.getActiveSessions(component) }.getOrNull() ?: return null

        val chosen = sessions.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: sessions.firstOrNull() ?: return null

        val meta = chosen.metadata ?: return null
        val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            ?: return null
        val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: ""
        return Track(
            title = title,
            artist = artist,
            playing = chosen.playbackState?.state == PlaybackState.STATE_PLAYING,
            app = chosen.packageName,
        )
    }
}
