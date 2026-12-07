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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pablofp.triangulito.theme.TriangulitoTheme

private val SERVO_NAMES = listOf("brazo izq", "brazo der", "piernas")

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Robot.init(this)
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

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(24.dp))
        Text("Triangulito", style = MaterialTheme.typography.headlineMedium)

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
                Button(
                    enabled = robot.connected,
                    onClick = {
                        Robot.send(if (robot.playing && robot.mode == 1) "stop" else "play")
                    }
                ) { Text(if (robot.playing && robot.mode == 1) "Stop" else "Play") }

                Button(
                    enabled = robot.connected,
                    onClick = {
                        if (ear.on) {
                            DanceService.send(ctx, DanceService.ACTION_QUIET)
                        } else {
                            withPermissions(listening = true) {
                                DanceService.send(ctx, DanceService.ACTION_LISTEN)
                            }
                        }
                    }
                ) { Text(if (ear.on) "Cortar oído" else "Escuchar") }
            }

            Labelled("Tempo", "${robot.bpm.toInt()} BPM") {
                Slider(
                    value = robot.bpm.coerceIn(50f, 200f),
                    onValueChange = { Robot.send("bpm ${it.toInt()}") },
                    valueRange = 50f..200f,
                    enabled = robot.connected,
                )
            }
        }

        // ---------------------------------------------------------------- the ear
        Section("Oído") {
            if (ear.error != null) {
                Text(ear.error!!, style = MaterialTheme.typography.bodyMedium)
            }
            Text(
                when {
                    !ear.on -> "micrófono apagado"
                    ear.music -> "música: sí"
                    else -> "escuchando, sin música"
                },
                style = MaterialTheme.typography.bodyMedium
            )
            // Raw numbers on purpose. Two numbers next to each other can be lined up by
            // looking; a bar has to be guessed at, and guessing is what cost whole evenings.
            Text(
                "grave %.0f   pico %.0f   umbral %.0f   total %.0f   golpes %d".format(
                    ear.bassDb, ear.peakDb, ear.thresholdDb, ear.wideDb, ear.beats
                ),
                fontFamily = FontFamily.Monospace,
                fontSize = 13.sp,
            )
            Labelled("Umbral", "${ear.thresholdDb.toInt()} dB") {
                Slider(
                    value = ear.thresholdDb,
                    onValueChange = { DanceService.saveThreshold(ctx, it) },
                    valueRange = -90f..-20f,
                )
            }
            Text(
                "Más alto = menos sensible. La música suele leer cerca de -30 y una " +
                    "habitación en silencio cerca de -60: poné el corte en el medio. " +
                    "Queda guardado en el teléfono.",
                style = MaterialTheme.typography.bodySmall
            )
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

