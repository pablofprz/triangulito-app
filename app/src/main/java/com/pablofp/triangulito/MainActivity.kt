package com.pablofp.triangulito

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.provider.Settings
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pablofp.triangulito.theme.TriangulitoTheme

private val SERVO_NAMES = listOf("brazo izq", "brazo der", "piernas")

// Fixed colours, not taken from the theme. The meter has to stay readable whatever palette
// the phone decides to hand the app, and a bar the same colour as its background is a bar
// that is not there.
private val METER_BG = Color(0xFF12151B)
private val BAR_QUIET = Color(0xFF51607A)
private val BAR_LOUD = Color(0xFF4ADE80)
private val THRESHOLD_LINE = Color(0xFFF87171)
private val GATE_LINE = Color(0xFFFCA5A5)
private val ROBOT_LINE = Color(0xFFFBBF24)

// The scale of the meter, in dBFS. It used to stop at -20, which meant loud music ran off the
// top: every bar reached full height and the bars stopped looking like bars at all. Zero is
// the real ceiling of the microphone, so nothing can clip off the top of this.
private const val METER_TOP_DB = 0f
private const val METER_BOTTOM_DB = -80f

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Robot.init(this)
        DanceService.seed(this)
        enableEdgeToEdge()
        setContent {
            TriangulitoTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Panel()
                }
            }
        }
    }
}

/** Everything Android wants granted before any of this works. */
private fun neededPermissions(listening: Boolean): Array<String> {
    val p = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        p += Manifest.permission.BLUETOOTH_SCAN
        p += Manifest.permission.BLUETOOTH_CONNECT
    } else {
        // Before Android 12 a BLE scan counted as locating the phone, so there was no way to
        // scan without asking for location. It is not used for anything else here.
        p += Manifest.permission.ACCESS_FINE_LOCATION
    }
    if (listening) {
        p += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            p += Manifest.permission.POST_NOTIFICATIONS
        }
    }
    return p.toTypedArray()
}

@Composable
private fun Panel() {
    val ctx = LocalContext.current
    val robot by Robot.state.collectAsStateWithLifecycle()
    val ear by Listening.state.collectAsStateWithLifecycle()

    // What the permission dialog should do once it comes back with an answer.
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        val ok = granted.values.all { it } || granted.isEmpty()
        if (ok) pending?.invoke()
        pending = null
    }

    fun withPermissions(listening: Boolean, action: () -> Unit) {
        pending = action
        ask.launch(neededPermissions(listening))
    }

    // Listening to the phone's own output needs the screen-cast consent. Android offers no
    // audio-only version of that dialog, so it says "grabar o transmitir" and that is simply
    // what has to be accepted; nothing here looks at the screen.
    val tap = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == Activity.RESULT_OK && res.data != null) {
            ctx.startForegroundService(
                Intent(ctx, DanceService::class.java)
                    .setAction(DanceService.ACTION_TAP)
                    .putExtra(DanceService.EXTRA_PROJECTION_CODE, res.resultCode)
                    .putExtra(DanceService.EXTRA_PROJECTION_DATA, res.data)
            )
        }
    }

    fun askForTap() {
        withPermissions(listening = true) {
            val mgr = ctx.getSystemService(MediaProjectionManager::class.java)
            tap.launch(mgr.createScreenCaptureIntent())
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(24.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Triangulito", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.width(8.dp))
            // Read from the package, not from a constant: a version number kept in two
            // places is a version number that lies in one of them.
            Text(
                remember {
                    runCatching {
                        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                    }.getOrNull() ?: "?"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // ---------------------------------------------------------------- link
        Section("Conexión") {
            Text(robot.link, style = MaterialTheme.typography.bodyMedium)
            Text(
                "Por Bluetooth: no hace falta ninguna red, el celular conserva su internet.",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !robot.connected && !robot.scanning,
                    onClick = {
                        withPermissions(listening = false) {
                            Robot.connect()
                            DanceService.send(ctx, DanceService.ACTION_LINK)
                        }
                    }
                ) { Text(if (robot.scanning) "Buscando…" else "Conectar") }

                Button(
                    enabled = robot.connected,
                    onClick = {
                        Robot.disconnect()
                        DanceService.shutdown(ctx)
                    }
                ) { Text("Desconectar") }
            }
        }

        // ---------------------------------------------------------------- dance
        Section("Baile") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val dancing = robot.playing && robot.mode == 1
                Button(
                    enabled = robot.connected,
                    onClick = { Robot.setPlaying(!dancing) }
                ) { Text(if (dancing) "Parar" else "Bailar") }

                Button(
                    enabled = ear.on,
                    onClick = { DanceService.send(ctx, DanceService.ACTION_QUIET) }
                ) { Text("Cortar oído") }
            }
        }

        // ---------------------------------------------------------------- tempo
        Section("Tempo") {
            Text(
                "¿De dónde sale la velocidad del baile?",
                style = MaterialTheme.typography.bodyMedium
            )
            // Three sources, not "automatic with a fallback". They fail in ways that have
            // nothing to do with each other, so which one is answering has to be a choice
            // you made and can see, never something the app decided quietly.
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickButton("Micrófono", selected = ear.tempoMode == TempoMode.MIC) {
                        DanceService.saveTempoMode(ctx, TempoMode.MIC)
                    }
                    PickButton("Base de BPM", selected = ear.tempoMode == TempoMode.DATABASE) {
                        DanceService.saveTempoMode(ctx, TempoMode.DATABASE)
                    }
                }
                PickButton("Manual", selected = ear.tempoMode == TempoMode.MANUAL) {
                    DanceService.saveTempoMode(ctx, TempoMode.MANUAL)
                }
            }

            when (ear.tempoMode) {
                TempoMode.MIC -> {
                    Text(
                        "Automático, oyendo: el celular escucha la música, le mide el tempo " +
                            "y se lo manda al robot. Anda con cualquier cosa que suene, " +
                            "pero puede errarle.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Labelled("Sensib.", "${(ear.sensitivity * 100).toInt()}%") {
                        Slider(
                            value = ear.sensitivity.coerceIn(0f, 1f),
                            onValueChange = { DanceService.saveSensitivity(ctx, it) },
                            valueRange = 0f..1f,
                        )
                    }
                    Text(
                        "Cuánta evidencia pide antes de arriesgar un tempo. A la derecha " +
                            "caza antes y se equivoca más seguido; a la izquierda solo " +
                            "habla cuando está seguro. 50% es como venía andando.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                TempoMode.DATABASE -> {
                    Text(
                        "Automático, por nombre: lee qué tema está sonando (Spotify, " +
                            "YouTube Music, cualquiera) y busca su tempo en una base " +
                            "pública. No usa el micrófono, así que no le molesta el ruido " +
                            "ni el parlante. Sirve para Spotify, que no deja capturar su " +
                            "audio.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Ojo: la base no tiene todos los temas. Probado sobre diez temas " +
                            "tuyos, cuatro tenían el dato. Cuando no está, te lo dice acá " +
                            "abajo en vez de quedarse callado.",
                        style = MaterialTheme.typography.bodySmall
                    )

                    val listener = remember { NowPlaying.available(ctx) }
                    if (!listener) {
                        Text(
                            "Esta versión no trae el lector de notificaciones, así que este " +
                                "modo no funciona acá. Es la variante «lite», la que Play " +
                                "Protect no bloquea. Para usar Base de BPM hace falta la " +
                                "versión completa.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else if (!ear.notifAccess) {
                        Text(
                            "Para ver qué suena hace falta darle acceso a notificaciones. " +
                                "Es el único permiso que Android no deja pedir con un " +
                                "cartel: se activa a mano y lo podés sacar cuando quieras.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(onClick = {
                            ctx.startActivity(
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            )
                        }) { Text("Abrir el permiso de notificaciones") }
                    }

                    Button(
                        enabled = robot.connected && ear.notifAccess && listener,
                        onClick = { DanceService.send(ctx, DanceService.ACTION_FOLLOW) }
                    ) { Text("Seguir lo que suena") }

                    Text(
                        buildString {
                            appendLine(ear.track ?: "nada todavía")
                            ear.trackBpm?.let { appendLine("%.0f BPM".format(it)) }
                            ear.trackNote?.let { appendLine(it) }
                        }.trim(),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                    )
                }

                TempoMode.MANUAL -> {
                    Text(
                        "Lo fijás vos con el slider y nada lo pisa.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            // The slider belongs to manual, and is also the way out when neither automatic
            // mode has an answer - so it stays reachable there too, just not as the default.
            if (ear.tempoMode == TempoMode.MANUAL) {
                Labelled("Tempo", "${robot.bpm.toInt()} BPM") {
                    Slider(
                        value = robot.bpm.coerceIn(50f, 200f),
                        onValueChange = { Robot.send("bpm ${it.toInt()}") },
                        valueRange = 50f..200f,
                        enabled = robot.connected,
                    )
                }
            }
        }

        // ---------------------------------------------------------------- the ear
        Section("Oído") {
            // Two sources, picked here. Switching restarts the ear, and each one keeps its
            // own threshold, because a loudspeaker heard across a room and the output bus
            // itself are tens of decibels apart.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val mic = ear.on && !ear.internal
                val tapOn = ear.on && ear.internal
                PickButton("Micrófono", selected = mic) {
                    withPermissions(listening = true) {
                        DanceService.send(ctx, DanceService.ACTION_LISTEN)
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    PickButton("Lo que suena acá", selected = tapOn) { askForTap() }
                }
            }
            if (ear.error != null) {
                Text(ear.error!!, style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                when {
                    !ear.on -> "oído apagado"
                    ear.internal && ear.music -> "audio del celular: suena"
                    ear.internal -> "audio del celular: nada todavía"
                    ear.music -> "música: sí"
                    else -> "escuchando, sin música"
                },
                style = MaterialTheme.typography.bodyMedium
            )
            if (ear.internal) {
                Text(
                    "Escuchando directo lo que reproduce el celular: sin sala, sin " +
                        "distancia y sin el ruido de los servos. Ojo: cada app decide si " +
                        "deja capturarla, y varias de música dicen que no. Si las barras " +
                        "quedan planas con música sonando, es eso y no un problema del " +
                        "robot.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            LevelMeter(
                levels = ear.levels,
                thresholdDb = ear.thresholdDb,
                gateDb = ear.gateDb,
                robotDb = ear.robotDb,
                onThreshold = { DanceService.saveThreshold(ctx, it) },
            )
            Text(
                "Arrastrá la línea roja hasta justo encima del ruido de fondo. Las barras que " +
                    "la pasan son música (verdes); las que no, silencio. Queda guardada en el " +
                    "teléfono.",
                style = MaterialTheme.typography.bodySmall
            )
            // The numbers stay. A picture shows what is happening; a number is what you can
            // read back to someone else when it is not happening.
            Text(
                ("grave %.0f   corte %.0f   golpes %d\n" +
                    "tempo %s (conf %.2f)   robot %.0f BPM\n" +
                    "entrada %s   apagado %s").format(
                    ear.bassDb, ear.gateDb, ear.beats,
                    ear.estimateBpm?.toInt()?.toString() ?: "sin estimar",
                    ear.confidence, robot.bpm,
                    ear.sourceName, ear.effectsOff.ifBlank { "nada" },
                ),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
            )

            // The recording. Not a feature for using the robot - a way of getting the real
            // signal off the phone, so the next round of tuning is measured instead of
            // guessed against music I made up.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = ear.on && ear.recordingLeft == 0,
                    onClick = { DanceService.send(ctx, DanceService.ACTION_RECORD) }
                ) {
                    Text(
                        if (ear.recordingLeft > 0) "Grabando… ${ear.recordingLeft} s"
                        else "Grabar 25 s"
                    )
                }
                if (ear.recordedPath != null) {
                    Button(onClick = {
                        val f = java.io.File(ear.recordedPath!!)
                        val uri = FileProvider.getUriForFile(
                            ctx, ctx.packageName + ".files", f
                        )
                        ctx.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND)
                                    .setType("audio/wav")
                                    .putExtra(Intent.EXTRA_STREAM, uri)
                                    .putExtra(Intent.EXTRA_SUBJECT, f.name)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                                "Mandar la grabación"
                            )
                        )
                    }) { Text("Compartir") }
                }
            }
            Text(
                if (ear.recordedPath != null)
                    "Grabado. Mandala a Drive o por mail y se analiza en la compu con el " +
                        "mismo código que corre acá."
                else
                    "Graba 25 segundos de lo que está oyendo, tal cual entra. Sirve para " +
                        "encontrar por qué falla el tempo con una canción concreta, en vez " +
                        "de a ciegas.",
                style = MaterialTheme.typography.bodySmall
            )

            // Only for the microphone. The robot cannot get into a tap on the phone's own
            // output bus, so there is nothing to measure and nothing to protect against.
            if (!ear.internal) {
            Button(
                enabled = robot.connected && !ear.calibrating,
                onClick = {
                    withPermissions(listening = true) {
                        DanceService.send(ctx, DanceService.ACTION_CALIBRATE)
                    }
                }
            ) {
                Text(
                    if (ear.calibrating) "Midiendo… silencio por favor"
                    else "Medir el ruido del robot"
                )
            }
            Text(
                if (ear.robotDb != null)
                    "El robot solo llega a %.0f dB desde donde está el teléfono (línea " +
                        "amarilla). El umbral quedó arriba de eso, así que no puede " +
                        "dispararse con su propio ruido."
                            .format(ear.robotDb)
                else
                    "Si el robot se oye a sí mismo y no para, apretá ese botón: lo hace " +
                        "bailar en silencio, mide cuánto ruido hace desde donde está el " +
                        "teléfono y deja el umbral justo por encima.",
                style = MaterialTheme.typography.bodySmall
            )
            }
        }

        // ---------------------------------------------------------------- servos
        Section("Servos") {
            SERVO_NAMES.forEachIndexed { i, name ->
                Labelled(name, "${robot.live[i].toInt()}°") {
                    Slider(
                        value = robot.live[i].coerceIn(0f, 180f),
                        onValueChange = { Robot.send("servo $i ${it.toInt()}") },
                        valueRange = 0f..180f,
                        enabled = robot.connected,
                    )
                }
            }
        }

        // ---------------------------------------------------------------- ranges
        Ranges(robot)

        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun Ranges(robot: Robot.State) {
    val ctx = LocalContext.current

    // Seeded once from the robot and never overwritten afterwards. The panel used to refresh
    // these four times a second and wipe out whatever was half typed; keeping the text purely
    // local removes that whole class of bug instead of racing it with a timer.
    val from = remember { mutableStateListOf("", "", "") }
    val to = remember { mutableStateListOf("", "", "") }
    var seeded by remember { mutableStateOf(false) }
    if (!seeded && robot.connected) {
        for (i in 0..2) {
            from[i] = robot.start[i].toInt().toString()
            to[i] = robot.end[i].toInt().toString()
        }
        seeded = true
    }

    Section("Recorridos") {
        Text(
            "Inicio y fin del vaivén de cada servo. Al tocar un campo el servo va a ese " +
                "ángulo, para que veas dónde queda antes de fijarlo.",
            style = MaterialTheme.typography.bodySmall
        )
        SERVO_NAMES.forEachIndexed { i, name ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(name, Modifier.width(92.dp), style = MaterialTheme.typography.bodySmall)
                AngleField(from[i], robot.connected, { from[i] = it },
                    preview = { from[i].toFloatOrNull()?.let { Robot.send("servo $i $it") } },
                    commit = { sendRange(i, from[i], to[i]) })
                AngleField(to[i], robot.connected, { to[i] = it },
                    preview = { to[i].toFloatOrNull()?.let { Robot.send("servo $i $it") } },
                    commit = { sendRange(i, from[i], to[i]) })
            }
        }
        Button(enabled = robot.connected, onClick = {
            for (i in 0..2) sendRange(i, from[i], to[i])
            Robot.send("save")
        }) { Text("Guardar en el robot") }
    }
}

private fun sendRange(i: Int, a: String, b: String) {
    val s = a.toFloatOrNull() ?: return
    val e = b.toFloatOrNull() ?: return   // half-typed: say nothing rather than send junk
    Robot.send("range $i $s $e")
}

@Composable
private fun AngleField(
    value: String,
    enabled: Boolean,
    onChange: (String) -> Unit,
    preview: () -> Unit,
    commit: () -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.filter(Char::isDigit).take(3)) },
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier
            .width(86.dp)
            .onFocusChanged { if (it.isFocused) preview() else commit() }
    )
}

/**
 * The level over the last few seconds as bars, with the threshold as a line you drag.
 *
 * This replaced a slider, and the difference is not cosmetic. A slider asks you to pick a
 * number and then guess whether it was the right one; here the background noise is drawn
 * right next to the line, so setting it is just putting the line above the noise and under
 * the music. The numbers below stay for when you have to tell someone what you are seeing.
 */
@Composable
private fun LevelMeter(
    levels: List<Float>,
    thresholdDb: Float,
    gateDb: Float,
    robotDb: Float?,
    onThreshold: (Float) -> Unit,
) {
    val span = METER_TOP_DB - METER_BOTTOM_DB

    Canvas(
        Modifier
            .fillMaxWidth()
            .height(180.dp)
            .pointerInput(Unit) {
                fun report(y: Float) {
                    val h = size.height.toFloat()
                    if (h > 0f) onThreshold(
                        (METER_TOP_DB - (y / h) * span)
                            .coerceIn(METER_BOTTOM_DB, METER_TOP_DB)
                    )
                }
                detectVerticalDragGestures(
                    onDragStart = { report(it.y) },
                    onVerticalDrag = { change, _ -> report(change.position.y) },
                )
            }
    ) {
        val h = size.height
        val w = size.width
        fun yOf(db: Float) =
            ((METER_TOP_DB - db.coerceIn(METER_BOTTOM_DB, METER_TOP_DB)) / span) * h

        drawRect(METER_BG)

        // Always divided into the full history, so the bars march leftwards as they fill
        // instead of stretching to fit and making a quiet room look like a loud one.
        val barWidth = w / Listening.HISTORY
        levels.forEachIndexed { i, db ->
            val y = yOf(db)
            // A floor of two pixels: a very quiet block still gets a visible tick, so an
            // empty-looking meter always means "no readings", never "readings of nothing".
            val barHeight = maxOf(h - y, 2f)
            drawRect(
                // Coloured against the gate that actually decides, not against the threshold.
                // Those are the same number until the music starts, and one hysteresis step
                // apart afterwards - and that gap is what made the robot carry on with the
                // bars apparently under the line.
                color = if (db > gateDb) BAR_LOUD else BAR_QUIET,
                topLeft = Offset(i * barWidth, h - barHeight),
                size = Size(maxOf(barWidth - 1f, 1f), barHeight),
            )
        }

        // The robot's own noise, if it has been measured. Everything under this line is the
        // robot hearing itself, and the threshold belongs above it.
        robotDb?.let {
            val ry = yOf(it)
            drawLine(ROBOT_LINE, Offset(0f, ry), Offset(w, ry), strokeWidth = 3f)
        }

        // Once the music is running, what has to drop below to stop it is the gate, not the
        // threshold. Draw it, faintly, whenever the two are not the same line.
        val gy = yOf(gateDb)
        val ty = yOf(thresholdDb)
        if (kotlin.math.abs(gy - ty) > 1f) {
            drawLine(GATE_LINE, Offset(0f, gy), Offset(w, gy), strokeWidth = 3f)
        }
        drawLine(THRESHOLD_LINE, Offset(0f, ty), Offset(w, ty), strokeWidth = 6f)
    }
}

/**
 * One option of a set. Filled when it is the one in force, outlined when it is one you could
 * switch to - so which is active is visible without reading anything.
 */
@Composable
private fun PickButton(label: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) Button(onClick = onClick) { Text(label) }
    else OutlinedButton(onClick = onClick) { Text(label) }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Labelled(label: String, value: String, slider: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(72.dp), style = MaterialTheme.typography.bodySmall)
        Column(Modifier.weight(1f)) { slider() }
        Text(value, Modifier.width(76.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
    }
}

