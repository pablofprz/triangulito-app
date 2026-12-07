package com.pablofp.triangulito

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where the dance's tempo comes from. Three answers, and the user picks.
 *
 * [MIC] and [DATABASE] are both "automatic" but they are not variations of one thing: one
 * measures the sound in the room, the other asks a database what somebody else measured.
 * They fail in completely different ways - the microphone can mishear, the database can
 * simply not have the song - so they are separate choices rather than a fallback chain where
 * you cannot tell which one answered.
 */
enum class TempoMode {
    /** Listen, measure the tempo, send it. Works with anything that makes a sound. */
    MIC,

    /** Read what is playing from the media session and look its tempo up by name. */
    DATABASE,

    /** The slider decides and nothing overrides it. */
    MANUAL,
}

/** What the ear is hearing, for the screen to show. */
object Listening {

    /** About nine seconds of level at ten readings a second: enough to see a rhythm. */
    const val HISTORY = 90

    data class S(
        val on: Boolean = false,
        val bassDb: Float = -120f,
        val wideDb: Float = -120f,
        val peakDb: Float = -120f,
        val music: Boolean = false,
        val beats: Int = 0,
        val thresholdDb: Float = -55f,
        /** The level that actually decides: the threshold, or one step below while playing. */
        val gateDb: Float = -55f,
        /** The tempo this phone has worked out, and how sure it is. Null until it is. */
        val estimateBpm: Float? = null,
        val confidence: Float = 0f,
        val error: String? = null,
        /** Oldest first, in dBFS. Drawn as the bars behind the threshold line. */
        val levels: List<Float> = emptyList(),
        /** Peak the robot reaches by itself, measured in a silent room. Null until measured. */
        val robotDb: Float? = null,
        val calibrating: Boolean = false,
        /** True while listening to the phone's own playback instead of the microphone. */
        val internal: Boolean = false,
        /** Which input actually opened, and which processing effects were turned off. */
        val sourceName: String = "-",
        val effectsOff: String = "",
        /** 0 strict, 1 permissive. See [Detector.sensitivity]. */
        val sensitivity: Float = Detector.SENSITIVITY_DEFAULT,
        val tempoMode: TempoMode = TempoMode.MIC,
        /** Whether notification access has been granted; [TempoMode.DATABASE] needs it. */
        val notifAccess: Boolean = false,
        /** What the media session says is playing, for the screen. */
        val track: String? = null,
        /** The tempo found for it, and a line saying why there is none when there is none. */
        val trackBpm: Float? = null,
        val trackNote: String? = null,
        /** Seconds left of a recording in progress, 0 when none is running. */
        val recordingLeft: Int = 0,
        /** The last recording written, ready to be shared. */
        val recordedPath: String? = null,
    )

    private val _state = MutableStateFlow(S())
    val state: StateFlow<S> = _state.asStateFlow()

    internal fun update(f: (S) -> S) { _state.value = f(_state.value) }
}

/**
 * The reason this app exists.
 *
 * A browser tab cannot keep a microphone open once it stops being the thing on screen:
 * Android throttles its timers to about one tick a minute and will freeze the page outright.
 * No amount of work inside the page fixes that - it is policy, not a bug. A foreground
 * service with a visible notification is the one construct Android grants that permission to,
 * which is why the listening and the Bluetooth link both live here and not in the Activity.
 *
 * Consequence worth keeping in mind: the screen can be closed and the robot keeps dancing,
 * because the screen was never the thing doing the work. It only looks at this.
 */
class DanceService : Service() {

    companion object {
        private const val CHANNEL = "dance"
        private const val NOTIF_ID = 1

        const val ACTION_LINK = "link"        // just stay alive holding the BLE connection
        const val ACTION_LISTEN = "listen"    // ...and open the microphone
        const val ACTION_TAP = "tap"          // ...or listen to what the phone is playing
        const val ACTION_QUIET = "quiet"      // ...and close it again
        const val ACTION_CALIBRATE = "calibrate"
        const val ACTION_RECORD = "record"
        const val ACTION_FOLLOW = "follow"      // ...or follow the media session + database
        const val ACTION_SHUTDOWN = "shutdown"

        /** The screen-capture consent, handed over from the Activity that collected it. */
        const val EXTRA_PROJECTION_CODE = "projectionCode"
        const val EXTRA_PROJECTION_DATA = "projectionData"

        /** Mirrors Mode in the firmware: manual 0, dance 1, listen 2. */
        private const val MODE_DANCE = 1
        private const val MODE_LISTEN = 2

        private const val PREFS = "triangulito"
        private const val KEY_THRESHOLD = "thresholdDb"
        /**
         * A second threshold, for playback capture.
         *
         * Not tidiness: the two sources are nowhere near each other in level. The microphone
         * hears a loudspeaker across a room, forty-odd decibels down; a tap on the output
         * bus hears the mix itself, a few decibels under full scale. One saved number for
         * both would mean every switch of source silently moves the line to the wrong place,
         * and the symptom - "no para" or "no arranca nunca" - looks like a detection bug.
         */
        private const val KEY_THRESHOLD_INTERNAL = "thresholdInternalDb"
        private const val KEY_ROBOT = "robotDb"
        private const val KEY_SENSITIVITY = "sensitivity"
        private const val KEY_TEMPO_MODE = "tempoMode"

        /** How far above the robot's own noise the threshold is parked. */
        private const val ROBOT_MARGIN_DB = 4f

        private fun thresholdKey(internal: Boolean) =
            if (internal) KEY_THRESHOLD_INTERNAL else KEY_THRESHOLD

        fun loadThreshold(ctx: Context, internal: Boolean = false): Float =
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getFloat(thresholdKey(internal), if (internal) -34f else -55f)

        fun loadSensitivity(ctx: Context): Float =
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getFloat(KEY_SENSITIVITY, Detector.SENSITIVITY_DEFAULT)

        fun loadTempoMode(ctx: Context): TempoMode =
            runCatching {
                TempoMode.valueOf(
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getString(KEY_TEMPO_MODE, null) ?: TempoMode.MIC.name
                )
            }.getOrDefault(TempoMode.MIC)

        /** Saved on the phone, like the threshold, so a setting survives closing the app. */
        fun saveSensitivity(ctx: Context, v: Float) {
            val c = v.coerceIn(0f, 1f)
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putFloat(KEY_SENSITIVITY, c).apply()
            Listening.update { it.copy(sensitivity = c) }
            ear?.sensitivity = c
        }

        fun saveTempoMode(ctx: Context, mode: TempoMode) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_TEMPO_MODE, mode.name).apply()
            Listening.update { it.copy(tempoMode = mode, trackNote = null) }
        }

        fun loadRobotDb(ctx: Context): Float? =
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getFloat(KEY_ROBOT, Float.NaN)
                .takeUnless { it.isNaN() }

        /** Saved on the phone, so calibration survives closing the app. */
        fun saveThreshold(ctx: Context, v: Float) {
            val internal = Listening.state.value.internal
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putFloat(thresholdKey(internal), v).apply()
            Listening.update { it.copy(thresholdDb = v) }
            ear?.thresholdDb = v
        }

        private var ear: Ear? = null

        /**
         * Put the saved settings on screen before the service has ever run.
         *
         * The panel reads [Listening], and [Listening] used to be filled in only by
         * onCreate - so opening the app and looking at the sliders showed the defaults, not
         * what had been saved, until something started the service. That reads exactly like
         * a setting that does not stick.
         */
        fun seed(ctx: Context) {
            Listening.update {
                it.copy(
                    thresholdDb = loadThreshold(ctx, internal = it.internal),
                    robotDb = loadRobotDb(ctx),
                    sensitivity = loadSensitivity(ctx),
                    tempoMode = loadTempoMode(ctx),
                    notifAccess = NowPlaying.enabled(ctx),
                )
            }
        }

        fun send(ctx: Context, action: String) {
            val i = Intent(ctx, DanceService::class.java).setAction(action)
            ctx.startForegroundService(i)
        }

        fun shutdown(ctx: Context) {
            ctx.stopService(Intent(ctx, DanceService::class.java))
        }
    }

    private var lastTelemetryMs = 0L
    private var lastSyncMs = 0L
    private var projection: MediaProjection? = null
    private var follower: Thread? = null

    @Volatile
    private var following = false


    /**
     * Keep telling the robot what it should be doing, instead of telling it once.
     *
     * "La música vuelve y no retoma el baile" came from here. Announcing the edges - one
     * "listen" when the music starts, one "stop" when it ends - assumes the robot both hears
     * the announcement and keeps obeying it afterwards. It does neither reliably: its own beat
     * timeout can stop the dance while this side still believes there is music, and from then
     * on the two halves disagree forever because nobody ever says it again.
     *
     * The side that can actually hear re-asserts what it wants, once a second. Repeats are
     * free: "listen" is idempotent on the robot, and it refreshes the timeout as a bonus.
     */
    private fun reconcile() {
        val robot = Robot.state.value
        if (!robot.connected) return
        val wantMusic = Listening.state.value.music
        val listening = robot.playing && robot.mode == MODE_LISTEN
        if (wantMusic && !listening) Robot.send("listen")
        else if (!wantMusic && listening) Robot.send("stop")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL, "Baile", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Mantiene el micrófono y la conexión con el robot"
                setShowBadge(false)
            }
        )
        Listening.update {
            it.copy(
                thresholdDb = loadThreshold(this@DanceService, internal = false),
                robotDb = loadRobotDb(this@DanceService),
                sensitivity = loadSensitivity(this@DanceService),
                tempoMode = loadTempoMode(this@DanceService),
                notifAccess = NowPlaying.enabled(this@DanceService),
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHUTDOWN -> {
                stopFollowing(); stopListening(); stopSelf(); return START_NOT_STICKY
            }
            ACTION_LISTEN -> {
                stopFollowing(); stopListening(); promote(withMic = true); startListening(null)
            }
            ACTION_TAP -> { stopFollowing(); startTap(intent) }
            ACTION_QUIET -> { stopFollowing(); stopListening(); promote(withMic = false) }
            ACTION_RECORD -> recordSample()
            ACTION_FOLLOW -> { stopListening(); promote(withMic = false); startFollowing() }
            ACTION_CALIBRATE -> {
                promote(withMic = true)
                if (ear == null) startListening(null)
                calibrate()
            }
            else -> promote(withMic = Listening.state.value.on)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopFollowing()
        stopListening()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ foreground

    /**
     * The microphone type is only added once listening actually starts. Android 14 and up
     * refuses a microphone foreground service unless the app is visible at the moment it is
     * promoted - which it is, because a tap on the button is what gets us here.
     */
    private fun promote(withMic: Boolean, withProjection: Boolean = false) {
        var type = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        }
        if (withMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        // Android 14 and up will not hand over a MediaProjection unless a foreground service
        // of this type is ALREADY running. So this has to be promoted before the token is
        // redeemed, not after - hence the order in startTap.
        if (withProjection && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notification(), type)
    }

    /**
     * Start listening to the phone's own output, using the consent the Activity collected.
     *
     * The token is single-use and the order matters: promote first with the media-projection
     * type, redeem the token second, register the callback third (API 34 throws without it),
     * open the capture last.
     */
    private fun startTap(intent: Intent) {
        @Suppress("DEPRECATION")
        val data: Intent? = intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
        val code = intent.getIntExtra(EXTRA_PROJECTION_CODE, 0)
        if (data == null) {
            Listening.update { it.copy(error = "no se otorgó el permiso de captura") }
            promote(withMic = false)
            refreshNotification()
            return
        }
        stopListening()
        promote(withMic = true, withProjection = true)

        val mgr = getSystemService(MediaProjectionManager::class.java)
        val p = runCatching { mgr.getMediaProjection(code, data) }.getOrNull()
        if (p == null) {
            Listening.update { it.copy(error = "el permiso de captura ya no sirve, pedilo de nuevo") }
            refreshNotification()
            return
        }
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // The user can revoke this from the system notification at any moment.
                stopListening()
            }
        }, null)
        projection = p
        startListening(p)
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val quit = PendingIntent.getService(
            this, 1, Intent(this, DanceService::class.java).setAction(ACTION_SHUTDOWN),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val l = Listening.state.value
        val text = when {
            l.error != null -> l.error
            l.on && l.music -> if (l.internal) "música del celular" else "escuchando música"
            l.on -> if (l.internal) "esperando audio del celular" else "escuchando, sin música"
            Robot.state.value.playing -> "bailando a ${Robot.state.value.bpm.toInt()} BPM"
            Robot.state.value.connected -> "conectado"
            else -> "sin conectar"
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("Triangulito")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, "Cortar", quit)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun refreshNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification())
    }

    // ------------------------------------------------------------------ the ear

    private fun startListening(p: MediaProjection?) {
        if (ear != null) return

        // Park the robot before opening the microphone. Turning the ear on is not the same as
        // hearing something, and an earlier version started the dance the instant you pressed
        // listen, in dead silence, because it announced itself too early.
        Robot.send("stop")

        val e = Ear(
            onBeat = {
                Robot.send("beat")
                Listening.update { it.copy(beats = it.beats + 1) }
            },
            onTempo = { bpm ->
                // The phone works out the tempo and tells the robot. The robot used to derive
                // it from the gap between the last two beats, which cannot be stable: one
                // missed beat halved it. See TempoTracker.
                //
                // In manual mode the slider owns this number and the ear keeps quiet. It still
                // measures and still reports on screen - seeing what it would have said is
                // how you tell whether it is worth trusting - it just does not send it.
                if (Listening.state.value.tempoMode == TempoMode.MIC) {
                    Robot.send("bpm ${bpm.toInt()}")
                }
            },
            onMusic = { on ->
                // The device that can actually hear is the one that decides. The robot is told
                // explicitly when the music stops rather than being left to time out.
                Robot.send(if (on) "listen" else "stop")
                Listening.update { it.copy(music = on) }
                refreshNotification()
            },
            onLevel = { bass, wide ->
                val detector = ear?.detector
                val gate = detector?.gateDb ?: Listening.state.value.thresholdDb
                Listening.update {
                    val hist = it.levels + bass
                    it.copy(
                        bassDb = bass,
                        wideDb = wide,
                        peakDb = maxOf(it.peakDb, bass),
                        gateDb = gate,
                        estimateBpm = detector?.tempoBpm,
                        confidence = detector?.tempoConfidence ?: 0f,
                        levels = if (hist.size > Listening.HISTORY)
                            hist.subList(hist.size - Listening.HISTORY, hist.size) else hist,
                    )
                }
                val now = System.currentTimeMillis()
                // The failure text can appear long after the source opened: playback capture
                // of an app that forbids it opens perfectly and then delivers zeros.
                val src = ear?.sourceName ?: "-"
                val fx = ear?.effectsOff ?: ""
                if (src != Listening.state.value.sourceName ||
                    fx != Listening.state.value.effectsOff
                ) {
                    Listening.update { st -> st.copy(sourceName = src, effectsOff = fx) }
                }
                val left = ear?.recordingLeft ?: 0
                if (left != Listening.state.value.recordingLeft && left > 0) {
                    Listening.update { st -> st.copy(recordingLeft = left) }
                }
                val live = ear?.failure
                if (live != Listening.state.value.error) {
                    Listening.update { st -> st.copy(error = live) }
                    refreshNotification()
                }
                if (now - lastSyncMs > 1000) {
                    lastSyncMs = now
                    reconcile()
                }
                if (now - lastTelemetryMs > 500) {
                    lastTelemetryMs = now
                    // Echoed over USB by the firmware. Without it the phone side is a black
                    // box, readable only through someone describing a bar on a screen.
                    val l = Listening.state.value
                    // bpm and conf are in here because the tempo once stopped being sent
                    // at all and nothing said so: 311 commands in the robot's log and not one
                    // of them a tempo. A number that can quietly stop existing has to be on
                    // the wire where it can be seen.
                    Robot.send(
                        ("mic bass=%.1f gate=%.0f music=%d beats=%d bpm=%s conf=%.2f " +
                            "blk=%.1f sens=%.2f src=%s tempo=%s in=%s fxoff=%s").format(
                            bass, gate, if (l.music) 1 else 0, l.beats,
                            l.estimateBpm?.toInt()?.toString() ?: "-", l.confidence,
                            ear?.blockMs ?: 0f, l.sensitivity,
                            if (l.internal) "int" else "mic",
                            l.tempoMode.name.lowercase().take(3),
                            l.sourceName, l.effectsOff.ifBlank { "-" },
                        )
                    )
                }
            },
            projection = p,
        )
        e.thresholdDb = loadThreshold(this, internal = p != null)
        e.sensitivity = loadSensitivity(this)
        ear = e
        e.start()

        Listening.update {
            it.copy(
                on = true, peakDb = -120f, beats = 0, error = e.failure,
                internal = p != null,
                thresholdDb = loadThreshold(this, internal = p != null),
            )
        }
        refreshNotification()
    }

    // ------------------------------------------------------------------ the database mode

    /**
     * Follow the media session and the tempo database, with the microphone switched off.
     *
     * Nothing is heard in this mode, and that is the point: what is playing and whether it is
     * playing come from the media session, which is exact, and the tempo comes from a lookup
     * by name. The microphone cannot be fooled by the room because it is not involved, and
     * the robot's own racket is irrelevant for the same reason.
     *
     * It uses MODE_DANCE on the robot rather than MODE_LISTEN, because there are no beats to
     * send here - only a tempo. MODE_LISTEN would time out waiting for beats that are never
     * coming, which would read as the dance stopping for no reason.
     */
    private fun startFollowing() {
        if (following) return
        following = true
        Listening.update {
            it.copy(
                on = false, music = false, error = null,
                notifAccess = NowPlaying.enabled(this),
                track = null, trackBpm = null, trackNote = null,
            )
        }
        follower = Thread({ followLoop() }, "follow").apply { start() }
        refreshNotification()
    }

    private fun stopFollowing() {
        if (!following) return
        following = false
        follower?.join(500)
        follower = null
        Robot.send("stop")
        Listening.update { it.copy(music = false, track = null) }
    }

    private fun followLoop() {
        var lastLabel: String? = null
        var bpm: Float? = null

        while (following) {
            val granted = NowPlaying.enabled(this)
            val track = if (granted) NowPlaying.current(this) else null

            if (!granted) {
                set(
                    error = "falta el acceso a notificaciones: sin eso no puedo ver qué suena",
                    track = null, note = null, granted = false, playing = false,
                )
            } else if (track == null) {
                set(
                    error = null, track = null,
                    note = "no veo ningún reproductor con un tema cargado",
                    granted = true, playing = false,
                )
                bpm = null
                lastLabel = null
            } else {
                if (track.label != lastLabel) {
                    lastLabel = track.label
                    bpm = null
                    set(
                        error = null, track = track.label, note = "buscando el tempo…",
                        granted = true, playing = track.playing,
                    )
                    // Blocking, on this thread, which is why this thread exists.
                    when (val r = BpmLookup.lookup(track.artist, track.title)) {
                        is BpmLookup.Result.Ok -> {
                            bpm = r.found.bpm
                            set(
                                error = null, track = track.label,
                                note = null, granted = true, playing = track.playing,
                                foundBpm = r.found.bpm,
                            )
                            Robot.send("bpm ${r.found.bpm.toInt()}")
                        }
                        is BpmLookup.Result.NoTempo -> set(
                            error = null, track = track.label,
                            note = "«${r.title}» está en la base pero sin tempo cargado",
                            granted = true, playing = track.playing,
                        )
                        BpmLookup.Result.NotFound -> set(
                            error = null, track = track.label,
                            note = "no encontré este tema en la base por el nombre",
                            granted = true, playing = track.playing,
                        )
                        is BpmLookup.Result.Failed -> set(
                            error = null, track = track.label,
                            note = "no pude consultar la base (${r.why})",
                            granted = true, playing = track.playing,
                        )
                    }
                } else {
                    Listening.update { it.copy(music = track.playing) }
                }

                // Only dance when there is a tempo AND the track is actually playing.
                val robot = Robot.state.value
                if (robot.connected) {
                    val shouldDance = track.playing && bpm != null
                    val dancing = robot.playing && robot.mode == MODE_DANCE
                    if (shouldDance && !dancing) {
                        Robot.send("bpm ${bpm!!.toInt()}")
                        Robot.send("play")
                    } else if (!shouldDance && robot.playing) {
                        Robot.send("stop")
                    }
                }
            }

            refreshNotification()
            Thread.sleep(1500)
        }
    }

    /** One place to write the follower's state, so no field is ever left stale. */
    private fun set(
        error: String?,
        track: String?,
        note: String?,
        granted: Boolean,
        playing: Boolean,
        foundBpm: Float? = null,
    ) {
        Listening.update {
            it.copy(
                error = error, track = track, trackNote = note,
                notifAccess = granted, music = playing,
                trackBpm = foundBpm ?: if (note != null) null else it.trackBpm,
            )
        }
    }

    /**
     * Capture what the ear is hearing, as a .wav, so it can be replayed through the same code
     * on a computer.
     *
     * This is the instrument this round was missing. Every threshold and every constant in
     * the detector has been tuned against audio I synthesised, and the robot's log can show
     * what the detector concluded but never what it was given. Twenty-five seconds of the
     * real thing closes that gap: the front end, the flux, the correlation and the tempo can
     * all be regenerated from it exactly, as many times as needed, with nobody standing next
     * to a speaker.
     */
    private fun recordSample() {
        val e = ear ?: run {
            Listening.update { it.copy(error = "prendé el oído antes de grabar") }
            refreshNotification()
            return
        }
        if (Listening.state.value.recordingLeft > 0) return
        val seconds = 25
        Listening.update { it.copy(recordingLeft = seconds, recordedPath = null) }
        e.record(seconds) { samples, count, rate ->
            val dir = getExternalFilesDir(null)
            val name = "triangulito-%s-%s.wav".format(
                if (Listening.state.value.internal) "celular" else "mic",
                java.text.SimpleDateFormat("MMdd-HHmm", java.util.Locale.US)
                    .format(java.util.Date())
            )
            val f = runCatching { Wav.write(java.io.File(dir, name), samples, count, rate) }
                .getOrNull()
            Listening.update {
                it.copy(recordingLeft = 0, recordedPath = f?.absolutePath)
            }
            refreshNotification()
        }
    }

    /**
     * Measure how loud the robot is to this phone, from wherever the phone is lying, and park
     * the threshold just above that.
     *
     * This is the fix for the robot hearing itself and never stopping. The microphone rides
     * far enough from the servos that the bass band is mostly free of them - but "far enough"
     * depends on where the phone is, and when it sits next to the robot the servos get into
     * the band after all. Rather than guess a number, make the robot dance in silence and
     * measure it: after this, its own noise is below the gate by construction, whatever the
     * distance happens to be. The literature calls the problem ego noise.
     */
    private fun calibrate() {
        val e = ear ?: return
        if (Listening.state.value.calibrating) return
        // Nothing to measure when the ear is a tap on the phone's own output: the robot's
        // noise is in the room, and the room is not in that signal at all.
        if (e.internal) return
        Thread({
            Listening.update { it.copy(calibrating = true) }
            e.muted = true                 // measure, but do not act on what is measured
            Robot.send("play")
            Thread.sleep(1200)             // let it get up to speed before sampling

            var peak = -200f
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < 4000) {
                peak = maxOf(peak, Listening.state.value.bassDb)
                Thread.sleep(40)
            }

            Robot.send("stop")
            e.muted = false

            val thr = (peak + ROBOT_MARGIN_DB).coerceIn(-90f, -5f)
            saveThreshold(this, thr)
            getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putFloat(KEY_ROBOT, peak).apply()
            Listening.update { it.copy(calibrating = false, robotDb = peak, peakDb = -120f) }
            refreshNotification()
        }, "calibrate").start()
    }

    private fun stopListening() {
        ear?.let {
            it.stop()
            ear = null
            Robot.send("stop")
        }
        projection?.let { runCatching { it.stop() } }
        projection = null
        Listening.update { it.copy(on = false, music = false, internal = false) }
    }
}
