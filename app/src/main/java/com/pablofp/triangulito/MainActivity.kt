package com.pablofp.triangulito

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.pablofp.triangulito.theme.Ash
import com.pablofp.triangulito.theme.Black
import com.pablofp.triangulito.theme.Coal
import com.pablofp.triangulito.theme.Red
import com.pablofp.triangulito.theme.RedDeep
import com.pablofp.triangulito.theme.Slate
import com.pablofp.triangulito.theme.TriangulitoTheme
import com.pablofp.triangulito.theme.White
import com.pablofp.triangulito.theme.Yellow

private val SERVO_NAMES = listOf("Brazo izquierdo", "Brazo derecho", "Piernas")

// The meter's own colours, taken from the palette but written down here rather than read from
// the theme: a bar the same colour as its background is a bar that is not there, and that must
// not depend on anything that could be restyled later.
private val METER_BG = Black
private val BAR_QUIET = Slate
private val BAR_LOUD = Yellow
private val THRESHOLD_LINE = Red
private val GATE_LINE = RedDeep
private val ROBOT_LINE = White

// Zero is the real ceiling of the microphone, so nothing can clip off the top of this.
private const val METER_TOP_DB = 0f
private const val METER_BOTTOM_DB = -80f

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Robot.init(this)
        DanceService.seed(this)
        Setup.seed(this)
        enableEdgeToEdge()
        setContent {
            TriangulitoTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    App()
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
private fun App() {
    val ctx = LocalContext.current
    val robot by Robot.state.collectAsStateWithLifecycle()
    val ear by Listening.state.collectAsStateWithLifecycle()
    val setup by Setup.state.collectAsStateWithLifecycle()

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

    // The robot keeps its ranges in flash, so a limb could still be parked from a previous
    // session. Saying what we want on every connection is cheaper than trying to remember
    // what state we left it in.
    // Keyed on having heard from the robot, not on being connected: the ranges arrive in a
    // notification a quarter second after the link comes up, and acting on connection alone
    // meant learning the defaults that were sitting there in the meantime - which would then
    // be remembered as this robot's real swing and pushed back over the real one.
    var applied by remember { mutableStateOf(false) }
    LaunchedEffect(robot.connected, robot.seenState) {
        if (!robot.connected) {
            applied = false
        } else if (robot.seenState && !applied) {
            applied = true
            Setup.learnRanges(ctx, robot.start, robot.end)
            Setup.push()
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Spacer(Modifier.height(28.dp))
        Header()

        if (!setup.paired) {
            Pairing(onConnect = { mac -> withPermissions(listening = false) {
                Robot.connect(mac)
                DanceService.send(ctx, DanceService.ACTION_LINK)
            } })
        } else {
            Connection(robot, setup) { mac ->
                withPermissions(listening = false) {
                    Robot.connect(mac)
                    DanceService.send(ctx, DanceService.ACTION_LINK)
                }
            }
            HowItDances(robot, ear) { listening, action -> withPermissions(listening, action) }
            WhatMoves(setup, robot.connected)
            Advanced(robot, ear, setup) { listening, action -> withPermissions(listening, action) }
        }

        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun Header() {
    val ctx = LocalContext.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        TriangleMark(Modifier.size(34.dp))
        Spacer(Modifier.width(12.dp))
        Text(
            "Triangulito",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.width(8.dp))
        // Read from the package, not from a constant: a version number kept in two places is
        // a version number that lies in one of them.
        Text(
            remember {
                runCatching {
                    ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                }.getOrNull() ?: "?"
            },
            style = MaterialTheme.typography.bodySmall,
            color = Ash,
        )
    }
}

/** The robot itself, as a shape. Same triangle as the launcher icon. */
@Composable
private fun TriangleMark(modifier: Modifier = Modifier, color: Color = Yellow) {
    Canvas(modifier) {
        val p = Path().apply {
            moveTo(size.width / 2f, 0f)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(p, color)
    }
}

// ---------------------------------------------------------------------- first run

/**
 * The first screen a new owner sees, and the only thing on it.
 *
 * Nothing else is drawn until there is a robot: a screen full of controls that cannot do
 * anything yet teaches nothing and invites pressing all of them.
 */
@Composable
private fun Pairing(onConnect: (String?) -> Unit) {
    val ctx = LocalContext.current
    var failed by remember { mutableStateOf(false) }

    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents
        if (text == null) return@rememberLauncherForActivityResult   // cancelled, not failed
        if (Setup.pair(ctx, text)) {
            failed = false
            onConnect(Setup.state.value.mac)
        } else {
            failed = true
        }
    }

    val askCamera = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) scan.launch(scanOptions())
    }

    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Coal)) {
        Column(
            Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "Presentate con tu robot",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Escaneá el código que está pegado en la base del robot. Es una sola vez: " +
                    "después se conecta solo.",
                style = MaterialTheme.typography.bodyMedium,
                color = Ash,
            )
            BigButton("Escanear el código") {
                askCamera.launch(Manifest.permission.CAMERA)
            }
            if (failed) {
                Text(
                    "Ese código no es de un Triangulito. Probá con el que vino con el robot.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Red,
                )
            }
            TextButton(onClick = {
                Setup.pairWithoutCode(ctx)
                onConnect(null)
            }) { Text("No tengo el código", color = Ash) }
        }
    }
}

private fun scanOptions() = ScanOptions()
    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    .setPrompt("Apuntá al código del robot")
    .setBeepEnabled(false)
    .setOrientationLocked(false)

// ---------------------------------------------------------------------- connection

@Composable
private fun Connection(robot: Robot.State, setup: Setup.S, onConnect: (String?) -> Unit) {
    val ctx = LocalContext.current
    Section {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(if (robot.connected) Yellow else Slate)
            )
            Spacer(Modifier.width(10.dp))
            Text(
                if (robot.connected) "Conectado" else robot.link,
                style = MaterialTheme.typography.titleMedium,
            )
        }
        if (!robot.connected) {
            BigButton(
                if (robot.scanning) "Buscando…" else "Conectar",
                enabled = !robot.scanning,
            ) { onConnect(setup.mac) }
        } else {
            OutlinedButton(
                onClick = { Robot.disconnect(); DanceService.shutdown(ctx) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Desconectar") }
        }
    }
}

// ---------------------------------------------------------------------- how it dances

/**
 * The two ways of dancing, as one choice and one button.
 *
 * They used to be two separate cards, each with its own start button, plus a third control
 * that chose where the tempo came from - three places to press for two behaviours, and a
 * combination (listening with the tempo set by hand) that fought itself in the firmware.
 * There are two things it can do, so there are two options.
 */
@Composable
private fun HowItDances(
    robot: Robot.State,
    ear: Listening.S,
    withPermissions: (Boolean, () -> Unit) -> Unit,
) {
    val ctx = LocalContext.current
    val byEar = ear.tempoMode == TempoMode.MIC
    val running = if (byEar) ear.on else (robot.playing && robot.mode == 1)

    Section("¿Cómo baila?") {
        Choice(
            title = "Bailar según lo que escucha",
            detail = "Oye la música con el micrófono del celular y le sigue el ritmo.",
            selected = byEar,
            enabled = robot.connected,
        ) {
            // Leaving the other mode running would leave the robot taking orders from two
            // places at once.
            if (robot.playing) Robot.setPlaying(false)
            DanceService.saveTempoMode(ctx, TempoMode.MIC)
        }
        Choice(
            title = "Baile manual",
            detail = "Baila a la velocidad que elijas, sin escuchar nada.",
            selected = !byEar,
            enabled = robot.connected,
        ) {
            if (ear.on) DanceService.send(ctx, DanceService.ACTION_QUIET)
            DanceService.saveTempoMode(ctx, TempoMode.MANUAL)
        }

        if (running) {
            StopButton("Parar") {
                if (byEar) DanceService.send(ctx, DanceService.ACTION_QUIET)
                Robot.setPlaying(false)
            }
        } else {
            BigButton("Que baile", enabled = robot.connected) {
                if (byEar) {
                    withPermissions(true) {
                        DanceService.send(ctx, DanceService.ACTION_LISTEN)
                    }
                } else {
                    Robot.setPlaying(true)
                }
            }
        }

        if (byEar) {
            if (ear.error != null) {
                Text(ear.error!!, color = Red, style = MaterialTheme.typography.bodyMedium)
            }
            if (ear.on) {
                Text(
                    if (ear.music) "Hay música: está bailando."
                    else "Escuchando. Poné música cerca del celular.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (ear.music) Yellow else Ash,
                )
            }
        } else {
            Labelled("Velocidad", "${robot.bpm.toInt()} por minuto") {
                Slider(
                    value = robot.bpm.coerceIn(50f, 200f),
                    onValueChange = { Robot.send("bpm ${it.toInt()}") },
                    valueRange = 50f..200f,
                    enabled = robot.connected,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------- what moves

@Composable
private fun WhatMoves(setup: Setup.S, connected: Boolean) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }

    Section("¿Qué se mueve?") {
        Box {
            OutlinedButton(
                onClick = { open = true },
                enabled = connected,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(setup.parts.label, Modifier.weight(1f), textAlign = TextAlign.Start)
                Text("▾")
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                Parts.entries.forEach { p ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                p.label,
                                color = if (p == setup.parts) Yellow else White,
                            )
                        },
                        onClick = { open = false; Setup.saveParts(ctx, p) },
                    )
                }
            }
        }
        Text(
            "Lo que no se mueve se queda quieto en el medio de su recorrido.",
            style = MaterialTheme.typography.bodySmall,
            color = Ash,
        )
    }
}

// ---------------------------------------------------------------------- advanced

/**
 * Everything that is calibration rather than play, behind one tap.
 *
 * The rule for what belongs here: a control the owner of a finished robot never needs to
 * touch. Hiding it is not about hiding complexity, it is that a screen where everything
 * matters equally has nothing on it that matters.
 */
@Composable
private fun Advanced(
    robot: Robot.State,
    ear: Listening.S,
    setup: Setup.S,
    withPermissions: (Boolean, () -> Unit) -> Unit,
) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Coal),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                Modifier.fillMaxWidth().clickable { open = !open },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Opciones avanzadas",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(if (open) "▴" else "▾", color = Ash)
            }

            if (open) {
                Text(
                    "Esto es para ajustar el robot, no para usarlo.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ash,
                )

                HorizontalDivider(color = Slate)
                Text("El oído", style = MaterialTheme.typography.titleSmall)
                Labelled("Sensibilidad", "${(ear.sensitivity * 100).toInt()}%") {
                    Slider(
                        value = ear.sensitivity.coerceIn(0f, 1f),
                        onValueChange = { DanceService.saveSensitivity(ctx, it) },
                        valueRange = 0f..1f,
                    )
                }
                Text(
                    "Cuánta evidencia pide antes de arriesgar un ritmo. A la derecha engancha " +
                        "antes y se equivoca más seguido; a la izquierda solo habla cuando " +
                        "está seguro.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ash,
                )
                LevelMeter(
                    levels = ear.levels,
                    thresholdDb = ear.thresholdDb,
                    gateDb = ear.gateDb,
                    robotDb = ear.robotDb,
                    onThreshold = { DanceService.saveThreshold(ctx, it) },
                )
                Text(
                    "Arrastrá la línea roja hasta justo encima del ruido de fondo. Las barras " +
                        "que la pasan cuentan como música.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ash,
                )
                Text(
                    ("grave %.0f   corte %.0f   golpes %d\n" +
                        "ritmo %s (conf %.2f)   robot %.0f por minuto\n" +
                        "entrada %s   efectos apagados %s").format(
                        ear.bassDb, ear.gateDb, ear.beats,
                        ear.estimateBpm?.toInt()?.toString() ?: "sin estimar",
                        ear.confidence, robot.bpm,
                        ear.sourceName, ear.effectsOff.ifBlank { "nada" },
                    ),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = Ash,
                )
                OutlinedButton(
                    enabled = robot.connected && !ear.calibrating,
                    onClick = {
                        withPermissions(true) {
                            DanceService.send(ctx, DanceService.ACTION_CALIBRATE)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (ear.calibrating) "Midiendo… silencio por favor" else "Medir el ruido")
                }
                Text(
                    if (ear.robotDb != null)
                        ("El robot llega a %.0f dB desde donde está el celular (línea blanca). " +
                            "El corte quedó por encima, así que no se dispara con su propio " +
                            "ruido.").format(ear.robotDb)
                    else
                        "Hace bailar al robot en silencio, mide cuánto ruido hace él solo y " +
                            "deja el corte justo por encima.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ash,
                )

                HorizontalDivider(color = Slate)
                Text("Poner derecho cada servo", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Si un brazo o las piernas quedaron montados corridos, movelos con el " +
                        "slider hasta que estén derechos y guardalos como centro. El vaivén " +
                        "sigue siendo igual de amplio, solo se corre de lugar.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ash,
                )
                SERVO_NAMES.forEachIndexed { i, name ->
                    Labelled(name, "${robot.live[i].toInt()}°") {
                        Slider(
                            value = robot.live[i].coerceIn(0f, 180f),
                            onValueChange = { Robot.send("servo $i ${it.toInt()}") },
                            valueRange = 0f..180f,
                            enabled = robot.connected,
                        )
                    }
                    OutlinedButton(
                        enabled = robot.connected,
                        onClick = { Setup.centre(ctx, i, robot.live[i]) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Este es el centro de $name") }
                }

                HorizontalDivider(color = Slate)
                Ranges(setup, robot.connected)

                HorizontalDivider(color = Slate)
                Text("Dónde queda guardado cada cosa", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Los recorridos se guardan en el robot con el botón de acá arriba, y " +
                        "sobreviven a que lo apagues y lo prendas. Todo el resto " +
                        "—sensibilidad, corte del oído, qué se mueve, qué robot es— se guarda " +
                        "en este celular, así que cambiar de celular es volver a ajustarlo.\n\n" +
                        "Los parámetros del baile mismo no se tocan desde acá: el desfasaje " +
                        "entre los brazos, cuántos tiempos dura un vaivén, los límites de " +
                        "velocidad y los pines de los servos están escritos en el programa de " +
                        "la placa. Para cambiarlos hay que conectar la placa por USB a una " +
                        "computadora y reprogramarla.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Ash,
                )

                HorizontalDivider(color = Slate)
                TextButton(onClick = {
                    Robot.disconnect()
                    DanceService.shutdown(ctx)
                    Setup.forget(ctx)
                }) { Text("Olvidar este robot", color = Red) }
            }
        }
    }
}

@Composable
private fun Ranges(setup: Setup.S, connected: Boolean) {
    val ctx = LocalContext.current

    // Local text, seeded from what this phone knows and never overwritten behind the typing.
    // The panel used to refresh these from the robot four times a second and wipe out whatever
    // was half typed.
    // Keyed on the values, so pressing "this is the middle" is visible in the numbers right
    // away. Typing only reaches here when a field is committed, and reseeding a field with
    // what was just committed to it changes nothing.
    val from = remember(setup.start) {
        mutableStateOf(setup.start.map { it.toInt().toString() })
    }
    val to = remember(setup.end) {
        mutableStateOf(setup.end.map { it.toInt().toString() })
    }

    fun commit(i: Int) {
        val a = from.value[i].toFloatOrNull() ?: return
        val b = to.value[i].toFloatOrNull() ?: return   // half typed: say nothing
        Setup.saveRange(ctx, i, a, b)
        Setup.push()
    }

    Text("Recorrido de cada servo", style = MaterialTheme.typography.titleSmall)
    Text(
        "Desde dónde y hasta dónde va el vaivén. Al tocar un campo el servo va a ese ángulo, " +
            "para ver dónde queda.",
        style = MaterialTheme.typography.bodySmall,
        color = Ash,
    )
    SERVO_NAMES.forEachIndexed { i, name ->
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                name,
                Modifier.width(104.dp),
                style = MaterialTheme.typography.bodySmall,
                color = Ash,
            )
            AngleField(
                from.value[i], connected,
                onChange = { v -> from.value = from.value.toMutableList().also { it[i] = v } },
                preview = { from.value[i].toFloatOrNull()?.let { Robot.send("servo $i $it") } },
                commit = { commit(i) },
            )
            AngleField(
                to.value[i], connected,
                onChange = { v -> to.value = to.value.toMutableList().also { it[i] = v } },
                preview = { to.value[i].toFloatOrNull()?.let { Robot.send("servo $i $it") } },
                commit = { commit(i) },
            )
        }
    }
    OutlinedButton(
        enabled = connected,
        onClick = { Setup.saveToRobot() },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Guardar los recorridos en el robot") }
    Text(
        "Si los números de acá dejaron de coincidir con el robot y no sabés cuáles eran, " +
            "volvé a los de fábrica y calibralo de nuevo desde ahí.",
        style = MaterialTheme.typography.bodySmall,
        color = Ash,
    )
    TextButton(
        enabled = connected,
        onClick = { Setup.factoryRanges(ctx) },
    ) { Text("Volver a los recorridos de fábrica", color = Red) }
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

// ---------------------------------------------------------------------- pieces

@Composable
private fun BigButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(56.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Yellow,
            contentColor = Black,
            disabledContainerColor = Slate,
            disabledContentColor = Ash,
        ),
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun StopButton(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(56.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Red, contentColor = White),
    ) {
        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

/**
 * One option out of a set, with room to say what it does.
 *
 * Two buttons side by side fit two words each, and two words were not enough to tell someone
 * who has never seen the robot what the difference is. Here the explanation sits under the
 * name, and the one in force is the one with the yellow edge.
 */
@Composable
private fun Choice(
    title: String,
    detail: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) Slate else Coal,
        ),
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) Yellow else Slate),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selected) {
                    TriangleMark(Modifier.size(12.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (enabled) White else Ash,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                )
            }
            Text(detail, style = MaterialTheme.typography.bodySmall, color = Ash)
        }
    }
}

@Composable
private fun Section(title: String? = null, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = Coal)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
private fun Labelled(label: String, value: String, slider: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text(
                label,
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                color = Yellow,
                fontFamily = FontFamily.Monospace,
            )
        }
        slider()
    }
}

/**
 * The level over the last few seconds as bars, with the threshold as a line you drag.
 *
 * This replaced a slider, and the difference is not cosmetic. A slider asks you to pick a
 * number and then guess whether it was the right one; here the background noise is drawn
 * right next to the line, so setting it is just putting the line above the noise and under
 * the music.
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
            .height(160.dp)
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
