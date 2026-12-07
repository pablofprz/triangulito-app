# Grabaciones del celular

Acá van los `.wav` que larga el botón **Grabar 25 s** de la app (se comparten
desde el celular por Drive o mail y se copian a esta carpeta).

`WavReplayTest` los levanta solos y los pasa por **el mismo código que corre en
el celular** — `Spectral`, `Detector`, `TempoTracker` —, imprimiendo segundo a
segundo qué nivel vio, si consideró que había música, qué tempo estimó y con
cuánta confianza.

Para qué: hasta acá cada constante del detector se ajustó contra audio
sintetizado, es decir contra mi idea de cómo es la música. El log del robot
muestra qué concluyó el detector pero nunca qué le entró. Con el `.wav` se
puede regenerar toda la cadena exacta, las veces que haga falta, sin que nadie
tenga que estar parado al lado de un parlante.

La carpeta está en `.gitignore`: los audios no se publican.
