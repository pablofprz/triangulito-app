package com.pablofp.triangulito

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Move a swing so that it sits around [centre], without changing how wide it is.
 *
 * This is what "this is the middle" means when a horn ends up mounted a few degrees out of
 * true: the robot is not swinging the wrong amount, it is swinging the right amount around
 * the wrong place. So the width is the thing to preserve and the position is the thing to fix
 * - a calibration that quietly narrowed the dance every time it was used would be worse than
 * no calibration.
 *
 * Kept out of the object, and free of anything Android, so it can be tested without a phone.
 * The direction of the swing is preserved too: a servo calibrated from 120 down to 60 means
 * something to whoever typed it that way.
 */
internal fun recentre(start: Float, end: Float, centre: Float): Pair<Float, Float> {
    val half = (end - start) / 2f
    var a = centre - half
    var b = centre + half

    // Keep it inside what a servo can do by SLIDING the whole swing, never by squashing it.
    // Clamping each end separately is the version of this that silently changes the amplitude.
    var shift = 0f
    val lo = minOf(a, b)
    val hi = maxOf(a, b)
    if (lo < 0f) shift = -lo
    else if (hi > 180f) shift = 180f - hi
    a += shift
    b += shift

    // Only reachable if the swing is wider than the servo's whole travel, which nothing in
    // the app can produce. Say something rather than return a swing that is off the dial.
    return a.coerceIn(0f, 180f) to b.coerceIn(0f, 180f)
}

/** Which of the three servos take part in the dance. */
enum class Parts(val label: String, val moving: Set<Int>) {
    ALL("Cuerpo completo", setOf(0, 1, 2)),
    ARMS("Solo los brazos", setOf(0, 1)),
    ARM_R("Solo el brazo derecho", setOf(1)),
    ARM_L("Solo el brazo izquierdo", setOf(0)),
    LEGS("Solo las piernas", setOf(2)),
}

/**
 * What this phone knows about its robot: whether it has ever been introduced to one, and the
 * settings that belong to the robot rather than to the ear.
 *
 * ## Why pairing goes through a QR code
 *
 * Connecting used to be "find anything advertising the service and talk to it", which works
 * while exactly one robot exists. The code on the robot carries its identity, so a second
 * robot does not become an ambiguity to resolve by being the only one switched on. It is
 * asked for once and then remembered: a code you have to show every time would be a toll,
 * not a setup step.
 *
 * ## Why the body-part choice lives here and not in the firmware
 *
 * The robot has no idea which limbs are meant to be still, and teaching it would mean a new
 * command and reflashing every robot already built. It does know that a servo whose swing
 * starts and ends at the same angle does not move. So "only the arms" is the legs' range
 * collapsed onto the middle of itself, which needs nothing the firmware does not already do.
 *
 * The catch that has to be handled rather than discovered later: once a range is collapsed,
 * the robot reports the collapsed one, so the robot can no longer be asked what the real
 * range was. The real one is therefore kept here, this side is the authority on it, and the
 * robot is only ever told the result.
 */
object Setup {

    private const val PREFS = "triangulito"
    private const val KEY_PAIRED = "paired"
    private const val KEY_NAME = "robotName"
    private const val KEY_MAC = "robotMac"
    private const val KEY_PARTS = "parts"
    private const val KEY_RANGES = "trueRanges"

    /** The firmware's own defaults, used until a robot says otherwise. */
    private val DEFAULT_START = listOf(60f, 60f, 58f)
    private val DEFAULT_END = listOf(120f, 120f, 122f)

    data class S(
        val paired: Boolean = false,
        val robotName: String = Robot.DEVICE_NAME,
        /** Bluetooth address from the code, when it carries one. Null means "search by name". */
        val mac: String? = null,
        val parts: Parts = Parts.ALL,
        /** The swing each servo really has, with no part selection applied. */
        val start: List<Float> = DEFAULT_START,
        val end: List<Float> = DEFAULT_END,
        /** False until a real robot has told us its ranges, or they were edited by hand. */
        val rangesKnown: Boolean = false,
    )

    private val _state = MutableStateFlow(S())
    val state: StateFlow<S> = _state.asStateFlow()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun seed(ctx: Context) {
        val p = prefs(ctx)
        val ranges = p.getString(KEY_RANGES, null)?.split(',')?.mapNotNull { it.toFloatOrNull() }
        val known = ranges != null && ranges.size == 6
        _state.value = S(
            paired = p.getBoolean(KEY_PAIRED, false),
            robotName = p.getString(KEY_NAME, null) ?: Robot.DEVICE_NAME,
            mac = p.getString(KEY_MAC, null),
            parts = runCatching {
                Parts.valueOf(p.getString(KEY_PARTS, null) ?: Parts.ALL.name)
            }.getOrDefault(Parts.ALL),
            start = if (known) listOf(ranges!![0], ranges[2], ranges[4]) else DEFAULT_START,
            end = if (known) listOf(ranges!![1], ranges[3], ranges[5]) else DEFAULT_END,
            rangesKnown = known,
        )
    }

    // ------------------------------------------------------------------ pairing

    /**
     * Read a scanned code.
     *
     * Accepts `triangulito://pair?v=1&name=...&mac=...`, and the bare word on its own so a
     * code printed by hand still works. Anything else is refused rather than half-understood:
     * a wrong code that connected to whatever was nearby would be worse than one that says no.
     */
    fun parse(text: String): S? {
        val t = text.trim()
        if (!t.lowercase().startsWith("triangulito")) return null
        val query = t.substringAfter('?', "")
        val fields = query.split('&')
            .mapNotNull {
                val k = it.substringBefore('=', "")
                val v = it.substringAfter('=', "")
                if (k.isBlank()) null else k.lowercase() to v
            }.toMap()
        val mac = fields["mac"]
            ?.uppercase()
            ?.takeIf { it.matches(Regex("([0-9A-F]{2}:){5}[0-9A-F]{2}")) }
        return S(
            paired = true,
            robotName = fields["name"]?.replace("%20", " ")?.takeIf { it.isNotBlank() }
                ?: Robot.DEVICE_NAME,
            mac = mac,
        )
    }

    /** Remember the robot from a scanned code. Returns false if the code was not one of ours. */
    fun pair(ctx: Context, text: String): Boolean {
        val read = parse(text) ?: return false
        prefs(ctx).edit()
            .putBoolean(KEY_PAIRED, true)
            .putString(KEY_NAME, read.robotName)
            .putString(KEY_MAC, read.mac)
            .apply()
        _state.value = _state.value.copy(
            paired = true, robotName = read.robotName, mac = read.mac
        )
        return true
    }

    /**
     * Accept this robot without a code.
     *
     * There has to be a way through: a camera that will not focus, a sticker that peeled off,
     * or a phone whose owner refuses the camera permission would otherwise leave the app with
     * no path to its own robot at all. It connects the way the app always did, by looking for
     * the service, and it does not pretend to know which robot it found.
     */
    fun pairWithoutCode(ctx: Context) {
        prefs(ctx).edit()
            .putBoolean(KEY_PAIRED, true)
            .putString(KEY_NAME, Robot.DEVICE_NAME)
            .remove(KEY_MAC)
            .apply()
        _state.value = _state.value.copy(
            paired = true, robotName = Robot.DEVICE_NAME, mac = null
        )
    }

    fun forget(ctx: Context) {
        prefs(ctx).edit()
            .putBoolean(KEY_PAIRED, false)
            .remove(KEY_NAME)
            .remove(KEY_MAC)
            .apply()
        _state.value = _state.value.copy(paired = false, mac = null)
    }

    // ------------------------------------------------------------------ ranges and parts

    private fun storeRanges(ctx: Context, start: List<Float>, end: List<Float>) {
        val flat = (0..2).flatMap { listOf(start[it], end[it]) }.joinToString(",")
        prefs(ctx).edit().putString(KEY_RANGES, flat).apply()
        _state.value = _state.value.copy(start = start, end = end, rangesKnown = true)
    }

    /**
     * Take the ranges the robot reports as the real ones - but only the first time, and only
     * while nothing is parked. With a part selection in force what the robot reports is the
     * collapsed range, and believing that would erase the real swing permanently.
     */
    fun learnRanges(ctx: Context, start: List<Float>, end: List<Float>) {
        val s = _state.value
        if (s.rangesKnown) return
        if (start.size < 3 || end.size < 3) return
        // A swing with both ends on the same angle is a limb somebody parked, not a
        // calibration. Learning it would record "does not move" as this robot's real swing.
        if ((0..2).any { start[it] == end[it] }) return
        storeRanges(ctx, start, end)
    }

    /** One end of one servo's swing, edited by hand in the advanced panel. */
    fun saveRange(ctx: Context, i: Int, from: Float, to: Float) {
        val s = _state.value
        val start = s.start.toMutableList().also { it[i] = from }
        val end = s.end.toMutableList().also { it[i] = to }
        storeRanges(ctx, start, end)
    }

    /**
     * Take the angle the servo is sitting at as the middle of its swing.
     *
     * Needs no cable and no reprogramming: the robot works out every angle of the dance by
     * interpolating between the two ends of the swing, and both ends are sent from here. The
     * robot also comes to rest at the middle of its saved swing, so a servo calibrated this
     * way boots straight as well.
     */
    fun centre(ctx: Context, i: Int, angle: Float) {
        val s = _state.value
        val (a, b) = recentre(s.start[i], s.end[i], angle)
        saveRange(ctx, i, a, b)
        push()
    }

    /**
     * Put the firmware's own swings back, in the phone and in the robot's flash.
     *
     * The way out when the numbers in here stop matching the machine. Everything about a
     * robot's calibration lives in two places that can disagree - this phone and the robot's
     * flash - and when they do, the robot's limbs sit somewhere nobody chose. Typing six
     * numbers back in by hand is a recovery that needs somebody to know what the six numbers
     * were.
     */
    fun factoryRanges(ctx: Context) {
        prefs(ctx).edit().putString(KEY_PARTS, Parts.ALL.name).apply()
        _state.value = _state.value.copy(parts = Parts.ALL)
        storeRanges(ctx, DEFAULT_START, DEFAULT_END)
        saveToRobot()
    }

    fun saveParts(ctx: Context, p: Parts) {
        prefs(ctx).edit().putString(KEY_PARTS, p.name).apply()
        _state.value = _state.value.copy(parts = p)
        push()
    }

    /**
     * Tell the robot the swing each servo should have right now: its real one if it is taking
     * part, and a single angle in the middle of that swing if it is not.
     *
     * Sent on every connection as well as on every change, because the robot keeps its own
     * copy in flash and may have been left parked by a previous session.
     */
    fun push() {
        if (!Robot.state.value.connected) return
        val s = _state.value
        // Nothing to say yet. This used to let a part selection through while the real swings
        // were still unknown, which sent the firmware's factory defaults to a robot that had
        // been calibrated to something else - and the robot has no way to say that is not what
        // it had. If we do not know this robot's swings, we have no business writing any.
        if (!s.rangesKnown) return
        for (i in 0..2) {
            if (i in s.parts.moving) {
                Robot.send("range $i ${s.start[i]} ${s.end[i]}")
            } else {
                val mid = (s.start[i] + s.end[i]) / 2f
                Robot.send("range $i $mid $mid")
            }
        }
    }

    /**
     * Write the real ranges into the robot's flash.
     *
     * Deliberately the real ones and not what is being danced: the robot remembers what it is
     * told, and saving a parked limb would turn a view of the dance into a permanent amputation.
     * The part selection is pushed again afterwards so the screen and the robot still agree.
     */
    fun saveToRobot() {
        if (!Robot.state.value.connected) return
        val s = _state.value
        for (i in 0..2) Robot.send("range $i ${s.start[i]} ${s.end[i]}")
        Robot.send("save")
        push()
    }
}
