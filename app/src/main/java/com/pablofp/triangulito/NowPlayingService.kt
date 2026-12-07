package com.pablofp.triangulito

import android.service.notification.NotificationListenerService

/**
 * Exists only to be enabled.
 *
 * Reading which track is playing means asking [android.media.session.MediaSessionManager] for
 * the active media sessions, and that call will only answer a component the user has granted
 * notification access to. So the app needs a notification listener registered - but it does
 * not need to read a single notification, and this one does not: no callbacks are
 * implemented, nothing is stored, nothing leaves the phone from here.
 *
 * The permission is granted by hand in Android's settings and can be revoked there at any
 * time; there is no dialog an app can raise for it.
 */
class NowPlayingService : NotificationListenerService()
