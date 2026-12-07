# Triangulito

App Android para controlar **Triangulito**, un robot que baila el meme del Dancing Triangle: dos brazos (servos SG90), las piernas (un MG996R que mueve las dos a la vez) y una ESP32-S3.

La app le habla al robot **por Bluetooth Low Energy**, no por WiFi. Esa decisión es el punto del proyecto, no un detalle: la versión anterior era un panel web servido por el propio robot, y tenía cuatro problemas que resultaron ser todos el mismo problema.

- Había que unir el celular a la red del robot, y ahí se perdía internet.
- Android saltaba de vuelta a la red que sí tiene internet y cortaba la conexión.
- La IP del robot cambiaba todo el tiempo.
- Chrome congelaba la pestaña al salir de ella, así que el robot dejaba de escuchar.

Ninguno era un bug a arreglar: eran el precio de tener una red en el medio. Con BLE no hay red. Y el cuarto se resuelve con un **foreground service**, que es el único mecanismo al que Android le permite tener el micrófono abierto con la pantalla apagada y otra app adelante.

## Qué hace

- Conecta al robot por BLE y le manda comandos de texto (`play`, `servo 0 90`, `range 2 58 122`).
- Control directo de los tres servos, y calibración del inicio y fin del recorrido de cada uno, con vista previa: al tocar un campo el servo va a ese ángulo.
- Play/stop con tempo manual.
- **Modo escucha**: el micrófono del celular detecta los golpes de la música y le manda al robot solo el evento del golpe, unos pocos bytes. No se transmite audio.
- Lo que se calibra se guarda: los recorridos en la memoria del robot, el umbral de detección en el teléfono.

## Por qué escucha el celular y no el robot

El robot tiene un micrófono a bordo (INMP441) y está descartado. Medido en el banco: bailando en una sala en silencio, el micrófono lee 188.284; la música lee entre 150.000 y 195.000. Son indistinguibles, así que ningún umbral los podía separar.

Es un problema conocido en la literatura de *robot audition* y se llama **ego noise**: el micrófono viaja montado en la máquina que hace el ruido. Las soluciones publicadas necesitan varios micrófonos o más cómputo del que hay. La salida fue mover el oído: escucha el celular, que no está atornillado a los servos.

Dos cosas del detector que se aprendieron a los golpes y conviene no deshacer:

- **El umbral es absoluto, en dBFS**, y lo ajusta la persona mirando el número en pantalla. Cada versión que calculaba sola un piso de ruido y ponía el umbral un margen por encima falló de una forma distinta: calibró con la música ya sonando y tomó la música por silencio; se persiguió a sí misma hacia arriba hasta auto-bloquearse; el silencio real de la habitación quedó por encima del umbral de salida, así que el silencio era inalcanzable. Una referencia que el programa calcula solo es una hipótesis disfrazada de medición.
- **La decisión se toma sobre la banda grave sola**, no sobre todo el espectro. Un servo es chico y rígido y no puede radiar frecuencias bajas: no mueve suficiente aire. Un parlante está construido para hacer exactamente eso.

## Instalar

El APK está en la pestaña [Releases](../../releases/latest). Es un build de debug, así que Android va a avisar que viene de un origen desconocido y hay que permitirlo una vez.

Pide permisos de Bluetooth y de micrófono. En Android 11 o anterior también pide ubicación, porque hasta Android 12 un escaneo BLE contaba como una forma de ubicar el teléfono; no se usa para nada más.

## Compilar

Sin Android Studio. Hacen falta JDK 17 y el SDK de Android:

```powershell
winget install -e --id Microsoft.OpenJDK.17
winget install -e --id Google.PlatformTools
winget install -e --id Google.AndroidCLI
```

```powershell
$env:JAVA_HOME = (Get-ChildItem 'C:\Program Files\Microsoft' -Directory -Filter 'jdk-17*')[0].FullName
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat assembleDebug
```

El APK sale en `app/build/outputs/apk/debug/app-debug.apk`. Para ver qué pasa adentro, `adb logcat`.

## Cómo está armada

| Archivo | Qué es |
|---|---|
| `Robot.kt` | El enlace BLE. Usa el Nordic UART Service, el estándar de facto para mandar texto por BLE, así que apps genéricas como nRF Connect pueden manejar el robot a mano para aislar problemas. Tiene una cola de escrituras: BLE permite una sola a la vez, y sin cola el sistema descarta en silencio la mitad de lo que se manda al arrastrar un slider. |
| `Ear.kt` | El micrófono y la detección de golpes. Fuente de audio sin AGC ni supresión de ruido, que aplanan justamente los picos de los que está hecho un golpe. |
| `DanceService.kt` | El foreground service. La razón de que la app exista. |
| `MainActivity.kt` | La pantalla, que solo mira al servicio. Por eso se la puede cerrar y el robot sigue bailando. |

El firmware del robot (`dance_ble`, Arduino para ESP32-S3) vive aparte y no está en este repo.
