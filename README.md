# Triangulito

App Android para **Triangulito**, un robot que baila el meme del Dancing Triangle. Le habla por Bluetooth: no hace falta configurar nada, ni redes, ni cables.

## Bajar la app

### ⬇️ [**Descargar triangulito.apk**](../../releases/latest/download/triangulito.apk)

O escaneá este código con la cámara del celular:

<img src="qr-descargar-app.png" width="180" alt="QR para bajar la app">

Android va a avisar que viene de un origen desconocido y hay que permitirlo una vez. Si te lo bloquea, mirá [Problemas frecuentes](#problemas-frecuentes).

## Cómo se usa

**1. Prendé el robot.** Enchufá el cargador. No hay botón: arranca solo y se queda esperando.

**2. Escaneá el código del robot.** La primera vez la app te lo va a pedir. Está pegado en la base. Es una sola vez: después se conecta solo.

> Si no tenés el código, tocá **«No tengo el código»** y conecta igual, buscando el robot que esté cerca.

**3. Tocá «Conectar».**

**4. Elegí cómo querés que baile y tocá «Que baile».**

## Las dos formas de bailar

**Bailar según lo que escucha.** El micrófono del celular oye la música, le mide el ritmo y se lo manda al robot. Poné la música cerca del celular. El robot se para solo cuando la música se corta y arranca solo cuando vuelve.

**Baile manual.** Baila a la velocidad que elijas con el slider, sin escuchar nada. Es la más confiable si estás mostrándolo delante de gente: no depende de que el micrófono reconozca nada.

> El celular no transmite audio. Le manda al robot el golpe y la velocidad, unos pocos bytes. Podés cerrar la app y el robot sigue bailando.

## Qué se mueve

Un desplegable para elegir qué partes participan: **cuerpo completo** (por defecto), solo los brazos, un brazo solo, o solo las piernas. Lo que no participa se queda quieto en el medio de su recorrido.

## Opciones avanzadas

Para ajustar el robot, no para usarlo. Adentro hay:

- **Poner derecho cada servo.** Si un brazo o las piernas quedaron montados corridos, los movés con el slider hasta que estén derechos y los guardás como centro. El vaivén sigue siendo igual de amplio, solo se corre de lugar.
- **El recorrido de cada servo**, desde dónde y hasta dónde va el vaivén, y el botón para guardarlo en la memoria del robot.
- **El oído**: la sensibilidad, el medidor de nivel con la línea de corte que se arrastra, y un botón que hace bailar al robot en silencio para medir cuánto ruido hace él solo.
- **Volver a los recorridos de fábrica**, por si los números dejaron de coincidir con el robot.

### Dónde se guarda cada cosa

| Qué | Dónde | Sobrevive a |
|---|---|---|
| Los recorridos de los servos | la memoria del robot | apagar el robot, cambiar de celular |
| Sensibilidad, corte del oído, qué se mueve, qué robot es | el celular | apagar el robot |
| Desfasaje de los brazos, tiempos por vaivén, pines | el programa de la placa | todo; para cambiarlos hay que reprogramarla por USB |

---

## Problemas frecuentes

### Android no me deja instalarla

Depende de lo que diga el cartel, y son tres cosas distintas:

| Dice | Es | Se arregla |
|---|---|---|
| *«App no instalada»* o *«el paquete parece dañado»* | conflicto de firma o de paquete | desinstalando la versión anterior primero |
| *«Bloqueada por Play Protect»* o *«app dañina»* | el escáner de Google | tocando «Instalar de todos modos», o apagando Play Protect un rato |
| *«No se permiten apps de esta fuente»* | le falta el permiso al navegador o al gestor de archivos desde el que la abrís, no a la app | el mismo cartel te lleva a dárselo |

### No puedo escanear el código

Tocá **«No tengo el código»**. Conecta buscando el robot que esté encendido y cerca, que es como funcionaba antes de que existieran los códigos. Lo único que perdés es poder distinguir un robot de otro si algún día hay más de uno.

### Dice «no apareció. ¿Está encendido y cerca?»

En orden de probabilidad: el robot no tiene corriente; el Bluetooth del celular está apagado; estás lejos; el robot ya está conectado a **otro** celular (acepta uno solo por vez).

### Se conecta, baila un rato y se desconecta sola

Es alimentación, no Bluetooth. Los servos piden más corriente de la que entrega la fuente, el voltaje se hunde y la placa se reinicia, lo que corta la conexión.

Para distinguirlo de otra cosa: **si la app se desconecta sola, es esto. Si la app sigue diciendo «Conectado» y los servos simplemente se quedan quietos, no es esto** (mirá los dos casos de más abajo).

Qué mirar, en orden:

1. **Si el cargador tiene boca USB-C solamente, cambialo por uno con boca USB-A.** Un puerto USB-C no entrega nada hasta que el aparato se identifica con dos resistencias en el conector, y un cable cortado no las tiene. Un cargador de 10 W con boca USB-A le gana a uno de 90 W solo-C.
2. **Mirá los watts con cuidado.** Un cargador que dice «20 W» suele dar `5V 3A / 10V 2A / 12V 1,67A`: los 20 W salen a 10 o 12 V, y a 5 V el techo son 3 A. Pasar a un cargador de más watts **no sube ese número**.
3. **Medí en el riel de 5 V mientras baila.** Si cae a números feos (4,2 / 3,8) es caída de tensión: cable fino o soldadura con resistencia. Si pasa de 5 V a **cero limpio**, es la protección del cargador apagándose por sobrecorriente.
4. **Un capacitor electrolítico de 2200 µF en paralelo al riel de 5 V** cubre el pico de arranque de los servos, que dura microsegundos, mientras el cargador reacciona en milisegundos. Es la pieza más barata del proyecto y la que más cambia.
5. La solución definitiva es **12 V con un reductor a 5 V de 5 A**. Ojo: 12 V directos a los servos los queman, trabajan a 4,8–6 V.

### Los dos brazos se mueven juntos, y tendrían que ir alternados

Dale vuelta los dos números del recorrido de **un** brazo en Opciones avanzadas: si dice `60` y `120`, escribí `120` y `60`. Guardá.

El programa ya pone los brazos medio ciclo desfasados. Pero el cuerno de un brazo se monta al revés del otro, así que ese brazo necesita además el recorrido invertido para que el movimiento se vea espejado. Si están las dos inversiones, se cancelan y los brazos van juntos. Si invertir el derecho lo empeora, volvelo y invertí el izquierdo.

### Un brazo o las piernas no se mueven

1. Mirá el desplegable **«Qué se mueve»**: si quedó en algo que no es cuerpo completo, eso es lo que hace.
2. Si está en cuerpo completo, mirá el recorrido de ese servo en Opciones avanzadas. **Si los dos números son iguales, el servo no tiene a dónde ir.** Poné un recorrido de verdad, o usá «Volver a los recorridos de fábrica».

### Los tres servos están quietos a la vez

Casi siempre es alimentación o la masa común, no la app. Un error de software no puede tirar abajo los tres a la vez tanto en el baile como en los sliders individuales; la alimentación sí.

La excepción: si se quedan quietos **siempre en el mismo momento** (al parar, al terminarse un tema), entonces sí mirá qué manda ese momento.

### No reacciona a la música

1. Abrí Opciones avanzadas y mirá el **medidor de nivel** mientras suena. Si las barras no se mueven, el micrófono no está oyendo: fijate que le hayas dado el permiso y que nada tape el celular.
2. Si las barras se mueven pero no pasan la línea roja, **arrastrá la línea roja hasta justo encima del ruido de fondo**.
3. Si el robot se dispara solo con su propio ruido, tocá **«Medir el ruido»**: lo hace bailar en silencio, mide cuánto ruido hace él y deja el corte justo por encima.

### La música suena por el parlante del propio celular y no la reconoce

Es el **cancelador de eco** del teléfono: su trabajo es, literalmente, sacar la salida del teléfono de su entrada. Imprescindible en una llamada y exactamente lo contrario de lo que hace falta acá. La app lo apaga explícitamente junto con la supresión de ruido y el control automático de ganancia, y muestra en Opciones avanzadas qué entrada abrió y qué efectos encontró prendidos. Si aun así no lo oye, poné la música en otro parlante.

### Para solo en la mitad de un tema

El corte del oído está muy alto para los pasajes tranquilos del tema. Bajá un poco la línea roja, o subí la sensibilidad.

### El ritmo lo reconoce pero va al doble o a la mitad

Pasa con música real y no siempre es un error: un redoblante en dos y cuatro hace que el patrón se repita de verdad cada dos tiempos, así que la mitad del tempo es una respuesta defendible. La app se queda con una de las dos en vez de promediar — promediar daría un número que no es el de ninguna. Si te molesta, usá **Baile manual** y fijalo vos.

### Los sliders de los servos tardan en llegar

Es a propósito. Un servo al que se le pide un salto que no puede dar en un instante consume cerca de su corriente de bloqueo, y tres a la vez tiran abajo la alimentación. El programa de la placa limita a cuánto puede moverse por vez. Un movimiento de 90° tarda unos 450 ms.

### Cambié de teléfono y perdí todo

Los recorridos no: están en la memoria del robot. Lo que se pierde es lo del celular — sensibilidad, corte del oído, el emparejado. Volvé a escanear el código y ajustá el corte una vez.

---

## Cómo funciona por dentro

La app le habla al robot **por Bluetooth Low Energy**, no por WiFi. Esa decisión es el punto del proyecto, no un detalle: la versión anterior era un panel web servido por el propio robot, y tenía cuatro problemas que resultaron ser todos el mismo problema.

- Había que unir el celular a la red del robot, y ahí se perdía internet.
- Android saltaba de vuelta a la red que sí tiene internet y cortaba la conexión.
- La IP del robot cambiaba todo el tiempo.
- Chrome congelaba la pestaña al salir de ella, así que el robot dejaba de escuchar.

Ninguno era un bug a arreglar: eran el precio de tener una red en el medio. Con BLE no hay red. Y el cuarto se resuelve con un **foreground service**, que es el único mecanismo al que Android le permite tener el micrófono abierto con la pantalla apagada y otra app adelante.

### Por qué escucha el celular y no el robot

El robot tiene un micrófono a bordo (INMP441) y está descartado. Medido en el banco: bailando en una sala en silencio, el micrófono lee 188.284; la música lee entre 150.000 y 195.000. Son indistinguibles, así que ningún umbral los podía separar.

Es un problema conocido en la literatura de *robot audition* y se llama **ego noise**: el micrófono viaja montado en la máquina que hace el ruido. Las soluciones publicadas necesitan varios micrófonos o más cómputo del que hay. La salida fue mover el oído: escucha el celular, que no está atornillado a los servos.

Dos cosas del detector que se aprendieron a los golpes y conviene no deshacer:

- **El umbral es absoluto, en dBFS**, y lo ajusta la persona mirando el número en pantalla. Cada versión que calculaba sola un piso de ruido y ponía el umbral un margen por encima falló de una forma distinta: calibró con la música ya sonando y tomó la música por silencio; se persiguió a sí misma hacia arriba hasta auto-bloquearse; el silencio real de la habitación quedó por encima del umbral de salida, así que el silencio era inalcanzable. Una referencia que el programa calcula solo es una hipótesis disfrazada de medición.
- **La decisión se toma sobre la banda grave sola**, no sobre todo el espectro. Un servo es chico y rígido y no puede radiar frecuencias bajas: no mueve suficiente aire. Un parlante está construido para hacer exactamente eso.

### Cómo está armada

| Archivo | Qué es |
|---|---|
| `Robot.kt` | El enlace BLE. Usa el Nordic UART Service, el estándar de facto para mandar texto por BLE, así que apps genéricas como nRF Connect pueden manejar el robot a mano para aislar problemas. Tiene una cola de escrituras: BLE permite una sola a la vez, y sin cola el sistema descarta en silencio la mitad de lo que se manda al arrastrar un slider. |
| `Ear.kt` | El micrófono y la detección de golpes. Fuente de audio sin AGC ni supresión de ruido, que aplanan justamente los picos de los que está hecho un golpe. |
| `Detector.kt`, `Spectral.kt`, `TempoTracker.kt` | FFT con ventana de Hann, flujo espectral como señal de golpes y tempo por autocorrelación con suma de armónicos. |
| `Setup.kt` | El emparejado por código, qué partes se mueven y los recorridos. Este teléfono es la autoridad sobre los recorridos reales, porque un recorrido colapsado para dejar un miembro quieto vuelve imposible preguntarle al robot cuál era el verdadero. |
| `DanceService.kt` | El foreground service. La razón de que la app exista. |
| `MainActivity.kt` | La pantalla, que solo mira al servicio. Por eso se la puede cerrar y el robot sigue bailando. |

Los 55 tests corren en la PC, sin celular ni robot: `./gradlew test`.

### Compilar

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

### El firmware

El programa que corre en la placa está en `firmware/`, en Arduino para ESP32-S3. El que se usa
es **`dance_ble`**; el resto son sketches de diagnóstico y la versión vieja por WiFi, que quedó
como respaldo.

```powershell
arduino-cli compile -u -p COM4 --fqbn "esp32:esp32:esp32s3:PSRAM=opi,FlashSize=16M,CDCOnBoot=cdc,USBMode=hwcdc" firmware/dance_ble
```

`PSRAM=opi` es obligatorio (la variante R8 usa PSRAM octal) y el puerto cambia según cuál de
los dos conectores USB-C se use: por el nativo va `CDCOnBoot=cdc`, por el puente CH343 va
`default`, y con el valor equivocado el monitor serie queda mudo y parece que la placa no
arranca.

**Antes de grabar, leer el banner del puerto.** Hay otra placa ESP32-S3 en el escritorio y
`arduino-cli board list` muestra las dos igual. Triangulito imprime `Triangulito BLE`.
