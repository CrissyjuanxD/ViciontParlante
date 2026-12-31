# ViciontParlante

Música compartida desde el mueble Parlante de Viciont Hardcore 3 o de OneBlockPlugin, y en los efectos de [ViciontEffects](https://github.com/CrissyjuanxD/ViciontEffects), para Minecraft Java 1.21.11. [Descargar ambos JAR en un ZIP](descargas/ViciontParlante-1.21.11.zip) · [Ver archivos por separado](descargas/) · [Releases](https://github.com/CrissyjuanxD/ViciontParlante/releases)

![Vista previa del parlante con una cola de ejemplo](docs/Parlante.png)

## Novedades de la 2.6.0

- **Luces.** Con ViciontEffects puesto, la pantalla del parlante tiene el botón [Luces](#luces).
- **Canciones en los efectos.** Un efecto de ViciontEffects puede llevar una [canción con su enlace](#canciones-de-los-efectos), que oyen igual de fuerte todos los que lo ven.
- **Funciona con los muebles de Viciont Hardcore 3** además de con los de OneBlockPlugin, que ya no es obligatorio.

La 1.4.0 tiene un número suelto: se hizo por error a partir de la 1.3.0 y le falta todo lo de la 2.x. No la uses.

## Novedades de la 2.5.0

- **Cargas más rápidas y con menos fallos.** Cada canción de YouTube le cuesta a WaterMedia una ejecución de yt-dlp (de 5 a 10 s en un PC modesto). Las versiones anteriores lanzaban varias a la vez: versiones de reserva a los 6 s, la siguiente canción al cambiar de tema, otra «de repuesto» a los 3 s… y como WaterMedia solo tiene cuatro hilos y no puede cancelarlas, se estorbaban entre sí y cada una tardaba de 15 a 35 s. Además el mod abandonaba el enlace a los 20 s, a veces justo antes de que llegara. Ahora se pide **un enlace cada vez**, igual que ViciontMedia: sin versiones en paralelo, sin cortar a los 20 s (se espera lo que tarde yt-dlp) y la siguiente canción se prepara una sola vez, cuando la actual ya lleva 3 s sonando. Si saltas canciones seguidas, las que pasan en menos de 0,7 s ni se piden.
- **Si YouTube rechaza el audio (HTTP 403)**, WaterMedia abría el vídeo sin sonido y se quedaba en silencio. Ahora se detecta al instante y se pide un enlace nuevo; si vuelve a fallar, se prueba otra versión.
- **La barra no avanza hasta que suena para todos.** El servidor espera a que todos los jugadores cercanos tengan la canción sonando (en silencio y en pausa en el punto de partida); si alguno tarda más de 5 s desde el primero, empieza igual y ese jugador entra por donde vaya. Adelantar mientras carga ya no pone el reloj en marcha. Mientras tanto se ve «Esperando al resto…».
- **Si tú no la oyes pero otros sí**, tu mod lo vuelve a intentar solo hasta 3 veces (a los 15, 30 y 60 s).
- **Botón «Añadir»**: añade el enlace al final de la cola en lugar de sustituirla, así vas haciendo tu propia lista (también sobre una lista de Spotify ya cargada). Si la lista había terminado, empieza a sonar lo añadido. Para quitar una canción, pasa el ratón por encima en la cola y pulsa la **×**.
- **Las listas de YouTube vuelven a funcionar.** YouTube cambió el formato de sus listas y las versiones anteriores no leían ningún vídeo. Un enlace `watch?v=…&list=…` empieza por ese vídeo.
- La preparación de yt-dlp se hace 10 s después de entrar al servidor, y solo si aún no se ha pedido ninguna canción.

## Cómo funciona

YouTube bloquea las IP de servidores y hostings: desde ahí pide «iniciar sesión» o «confirmar que no eres un bot» casi siempre. Por eso las versiones 1.x, que descargaban el audio en el servidor, fallaban.

Desde la 2.0.0 el audio se reproduce **en el PC de cada jugador**, con su propia conexión, igual que otros mods de música y vídeo:

- **El plugin (Paper)** solo coordina: guarda la cola, el volumen, el radio y el momento exacto de la canción, y avisa a los jugadores cercanos. No descarga ni procesa audio, así que no consume CPU ni ancho de banda del hosting.
- **El mod (Fabric)** lee el enlace, saca título, artista y duración, y le pide el audio a **[WaterMedia](https://github.com/SrRapero720/watermedia)**, que lo reproduce situado en el parlante. Todos los jugadores cercanos escuchan la misma parte de la canción al mismo tiempo.

### Todo el audio pasa por WaterMedia

Desde la 2.2.0 el mod **no incluye ningún reproductor, librería nativa (DLL) ni programa propio**: usa WaterMedia 3.x como API, el mismo que usan los mods de vídeo. WaterMedia se encarga de YouTube (yt-dlp y el po_token antibots), de decodificar el audio con FFmpeg y de reproducirlo con OpenAL. Gracias a eso:

- El mod pesa menos de **100 KB** (antes 17 MB) y no lleva ejecutables que el antivirus pueda confundir con un troyano.
- Las canciones cargan en pocos segundos, como los vídeos de WaterMedia. El mod usa WaterMedia igual que ViciontMedia: le pide el enlace, mira en cada tick si ya está listo (sin hilos esperando) y abre el reproductor en cuanto llega.
- Los vídeos de YouTube traen la imagen y el sonido por separado, y WaterMedia abría siempre la imagen en 1440p aunque el parlante no la dibuje. Desde la 2.4.0 se pide la imagen más pequeña (144p): el audio abre antes, adelantar es más rápido y se gasta mucha menos conexión.
- **Pausar, reanudar, adelantar, atrasar o reiniciar es instantáneo**: se mueve el mismo reproductor, sin volver a buscar la canción.
- La canción **no empieza hasta que el audio suena de verdad**: mientras carga, el tiempo y la barra quedan en 0:00. Desde la 2.4.3 el mod solo avisa al servidor cuando el audio ya avanza (no cuando el reproductor dice que está «listo»), así que la barra no se mueve antes de que se oiga nada. Desde la 2.5.0 espera a todos los jugadores cercanos (como mucho 5 s desde el primero).
- **Las canciones suenan hasta el final.** Antes el servidor usaba la duración redondeada que da YouTube o Spotify y podía pasar a la siguiente 2-4 s antes de tiempo. Desde la 2.4.3 el mod le manda la duración real del audio y el servidor espera a que termine.
- WaterMedia empieza a preparar el audio mientras el mod lee el título y la duración del enlace, así que la primera canción entra antes.
- En una cola, **la siguiente canción se abre 25 segundos antes** de que acabe la actual (en pausa y sin sonido), y el cambio de canción es inmediato. Solo hay una canción preparada a la vez.
- **De dónde sale el audio:** un enlace de YouTube o de YouTube Music suena con ese mismo vídeo. Las canciones de Spotify se buscan en YouTube: se elige la versión con la duración más parecida y del mismo artista, se prefiere el «audio oficial» y se evitan las versiones en vivo, remix, 8D, etc. La búsqueda de YouTube Music de la 2.4.2 se ha quitado porque hacía las cargas más lentas y a veces saltaba canciones, y tampoco se fuerza ya ninguna región: YouTube responde según el país de cada jugador. Si la misma búsqueda ya está en marcha (por ejemplo, al precargar la siguiente canción), se espera a esa en lugar de repetirla.
- Para las canciones de Spotify se buscan varias versiones y se prueban de una en una. Con un enlace de YouTube concreto solo se busca otra versión si ese vídeo no se puede reproducir. Si el audio no abre en 12 s, se pide de nuevo y luego se pasa a la siguiente versión.
- **Si nadie cerca puede reproducir una canción, el parlante pasa solo a la siguiente** (avisa en la barra de acción). Tras 5 canciones seguidas que no se pueden reproducir, o si era la última de la lista, se para con «No se pudo reproducir» en lugar de quedarse en rojo sin avanzar. Si otros jugadores sí la oyen, tu mod lo vuelve a intentar a los 15, 30 y 60 s.
- **La primera canción de cada sesión tarda más** porque WaterMedia comprueba si hay un yt-dlp nuevo y el sistema tiene que arrancarlo en frío (en Windows además se descomprime y el antivirus lo revisa). Desde la 2.5.0 ese arranque se hace 10 s después de entrar al servidor.
- En la pantalla se ve en qué paso va: «Buscando canción…» (solo las de Spotify, menos de un segundo), «Preparando audio…» (WaterMedia saca el enlace del audio con yt-dlp) y «Cargando audio…» (se abre el audio).
- Ya no hay «cortes raros» al sincronizar: antes el mod corregía cualquier desfase de más de 0,3 s saltando en la canción, y cada salto se oía como un corte. Ahora solo corrige si el desfase pasa de 2 s.
- Si el audio se queda en silencio mientras debería sonar (por un tirón del juego, de la red o de OpenAL), el mod lo detecta y lo reanuda solo en un par de segundos; si vuelve a pasar enseguida, reabre el audio en el mismo punto.
- Al entrar al servidor, reconectarte o cambiar de servidor con un proxy, el mod vuelve a presentarse solo. Si estás cerca de un parlante que suena, oyes la canción por donde va sin tocar nada.
- **Recargar recursos (F3+T) o cambiar de auriculares ya no cierra el juego.** En la 2.4.2, si recargabas texturas o el sonido del juego con un parlante sonando, Minecraft reiniciaba su motor de sonido (OpenAL) por debajo de WaterMedia y el juego se cerraba (`wm_err:1004`). Desde la 2.4.3 el mod suelta el audio del parlante justo antes de que Minecraft apague el sonido y lo vuelve a abrir por donde iba en cuanto vuelve, en alrededor de un segundo y sin buscar la canción otra vez. Si algún parlante fallara por otra causa, se vuelve a cargar solo en lugar de cerrar el juego.

También se pueden pegar **enlaces directos a un archivo de audio** por HTTPS (MP3, OGG, M4A, FLAC, WAV…). No se admiten radios en directo.

### Cada parlante guarda su música entre reinicios

Desde la 2.4.3 cada parlante es independiente y recuerda su **volumen, radio, modo aleatorio, cola y la canción que sonaba**, con el segundo exacto. Si se reinicia el servidor (o se recarga el plugin), cuando alguien vuelve a la zona y se carga el parlante, la canción sigue donde se quedó; si estaba en pausa, sigue en pausa. En la consola sale `Parlante recuperado: «Título» desde el segundo N`.

El estado se guarda en el propio mueble, y la cola, comprimida, en `plugins/ViciontParlante/parlantes/` (unos pocos KB por parlante, solo títulos y enlaces, nunca audio). Se guarda cada 5 segundos, al descargarse la zona y al apagar el servidor. Las colas de muebles que ya no existen se borran solas si nadie las usa en 90 días.

### Memoria y disco

El audio se reproduce en streaming y el mod no guarda canciones. Solo hay un reproductor por parlante y se libera al cambiar de canción, al alejarse o al salir del servidor, así que la memoria no crece con la duración de la cola.

WaterMedia tiene su propia caché de red: guarda en la carpeta temporal del sistema (`%TEMP%/watermedia/cache`) los archivos pequeños, de hasta 10 MB, durante 7 días, para que vuelvan a cargar al instante. Esto es de WaterMedia, no de ViciontParlante. Si no quieres que guarde nada, pon `cache = false` en la sección `[codecs.ffmpeg]` de `config/watermedia.toml`.

## Luces

![Luces de ViciontEffects alrededor del parlante](docs/Luces.jpg)

Con [ViciontEffects](https://github.com/CrissyjuanxD/ViciontEffects) 1.2.0 en el servidor y en los jugadores sale el botón **Luces** en la pantalla del parlante. Las luces siguen la música que oye cada uno, se apagan en pausa y siguen encendidas de una canción a otra. Cada parlante recuerda si las tenía puestas.

Son el efecto `conciertos/disco` y se cambian en el juego con `/vfx`. En `plugins/ViciontParlante/config.yml`:

- `luces`: qué efecto usar. Vacío (`''`) quita el botón.
- `luces-encendidas`: `true` para que cada parlante nuevo empiece con ellas puestas.

## Canciones de los efectos

Un efecto de ViciontEffects puede llevar el enlace de una canción de YouTube, de Spotify o de un archivo de audio. Se pega en el editor de efectos, no en el parlante.

- Suena con el mismo sistema que el parlante, en el PC de cada jugador, pero **la oyen igual de fuerte todos los que ven el efecto**: no baja con la distancia.
- El efecto espera a que los jugadores la tengan lista, como mucho 5 s desde el primero. Quien tarde más entra por donde vaya.
- Cada jugador la sube o la baja con **Bloques musicales**, no con el control del parlante.

## Instalación

1. **Servidor:** apaga el servidor. Usa Java 21, Paper 1.21.11 y el plugin que tenga los muebles: el de Viciont Hardcore 3 o OneBlockPlugin. Retira el JAR anterior de ViciontParlante y coloca **ViciontParlante-Paper-2.6.0.jar** en `plugins/`. Se respeta `plugins/ViciontParlante/config.yml`.
2. **Jugadores:** cada jugador que quiera escuchar necesita, en `mods/`:
   - Fabric Loader 0.19.3 o posterior y Fabric API para 1.21.11.
   - **[WaterMedia](https://modrinth.com/mod/watermedia) 3.x** con sus binarios (*WaterMedia Binaries*). Si ya tienes un mod de vídeo que usa WaterMedia, ya lo tienes.
   - **ViciontParlante-Fabric-2.6.0.jar**. Retira las versiones anteriores: el servidor avisa si alguien entra con una que no es compatible.

3. **Opcional:** ViciontEffects 1.2.0 en el servidor y en los jugadores, para las luces y las canciones de los efectos.

**Actualiza los dos a la vez.** La 2.5.0 y la 2.6.0 usan el mismo protocolo (el 6), así que el parlante suena aunque alguien siga con la 2.5.0, pero sin luces ni canciones de los efectos. Un mod 2.4.x o anterior no funciona, y el servidor avisa a quien entre con él.

Si vienes de 1.2.x o 1.3.x: la carpeta `plugins/ViciontParlante/bin/` y el archivo `youtube-cookies.txt` ya no se usan. Si subiste cookies, retíralas del hosting y cierra esa sesión desde tu cuenta.

## Uso

Haz clic derecho sobre un Parlante de la tienda de muebles. Pega un enlace y pulsa **Cargar** o Intro para sustituir la cola, o **Añadir** para ponerlo al final. Para quitar una canción de la cola, pasa el ratón por encima y pulsa la **×**. Mayús + clic derecho conserva la recogida del mueble.

- Funcionan enlaces de YouTube y YouTube Music (vídeos, `youtu.be`, shorts y listas con `list=`), de Spotify (canciones, álbumes y listas públicas) y enlaces HTTPS directos a archivos de audio.
- Con Spotify, el mod lee título, artista, duración y portada, y busca en YouTube la versión que mejor coincide (prioriza audio oficial con la misma duración y evita versiones en vivo, remix, 8D, etc.).
- Si el vídeo exacto no se puede reproducir en el PC de un jugador, el mod busca automáticamente otra versión de la misma canción.
- Todos los jugadores con el mod que estén a un máximo de seis bloques pueden cambiar la canción, pausar, saltar, ajustar volumen y radio o activar el modo aleatorio. No se necesita OP.
- **La cola** admite hasta 500 temas. Se recorre con la rueda del ratón o la barra lateral, y el **buscador** de arriba filtra por título o artista al instante (sin distinguir mayúsculas ni tildes). **Ir a la actual** vuelve a la canción que suena.
- Las listas de YouTube se leen enteras hasta 500 vídeos. **Spotify solo deja leer las primeras 100 canciones** de una lista o álbum sin iniciar sesión. Su API oficial tampoco sirve: desde febrero de 2026 las aplicaciones normales solo reciben las canciones de listas propias o colaborativas. Para listas más largas, pásala a YouTube o YouTube Music (por ejemplo con TuneMyMusic) y pega ese enlace.
- La música sigue al cerrar la pantalla y se atenúa con la distancia hasta el radio configurado (15 bloques por defecto). Desde la 2.4.3 se oye a todo volumen junto al parlante y baja con una curva suave hasta desaparecer justo en el borde del radio, sin el corte brusco del final.
- El volumen y el radio son de cada parlante: cambiar uno no toca los demás.
- El estado de la pantalla sale en morado pastel cuando todo va bien («Listo», «Reproduciendo», «En pausa»…) y en rojo pastel solo si hay un problema.
- Cada jugador tiene su propio control **Viciont Parlante** en *Opciones → Música y sonidos* para subir o bajar el volumen de los parlantes sin tocar el resto de sonidos.

## Diagnóstico

Cada canción deja en `logs/latest.log` del cliente una línea como esta, que dice dónde se fue el tiempo:

```
«Título» lista en 5221 ms (enlace de WaterMedia en 3276 ms, apertura del audio en 1944 ms)
```

Comando de administración (permiso `viciontparlante.admin`, OP por defecto; también desde la consola):

- `/viciontparlante estado`: jugadores con el mod, parlantes activos y canciones de efectos.
- `/viciontparlante reload`: vuelve a leer `config.yml` (radio, radio máximo, volumen, máximo de parlantes y luces) sin reiniciar el servidor.
- `/viciontparlante detener`: para todos los parlantes que están sonando.

En la pantalla del parlante aparece en rojo el motivo si un jugador no puede reproducir algo:

- **Bloqueo de YouTube:** YouTube rechaza la conexión de ese jugador (pasa con VPN, conexiones compartidas o redes de centros de datos). Si los vídeos de YouTube sí se ven en otro mod con WaterMedia, debería funcionar igual.
- **Instala WaterMedia:** falta WaterMedia 3.x en `mods/` (Minecraft no arranca el mod sin él).
- **WaterMedia sin FFmpeg:** faltan los binarios de WaterMedia (*WaterMedia Binaries*).
- **Sitio bloqueado en WaterMedia:** la lista blanca o negra de `config/watermedia.toml` no permite ese dominio.
- **No es un archivo de audio compatible / Solo archivos de audio, no radios:** el enlace directo no es un audio que se pueda reproducir.
- **Vídeo no disponible / Restringido por edad:** el vídeo es privado, se ha borrado o requiere cuenta.
- **Sin conexión con YouTube / Tiempo agotado:** problema de red del jugador.

## Compilación

Con JDK 21:

- Plugin: `mvn clean package` en `plugin/` → `target/ViciontParlante-Paper-2.6.0.jar`.
- Mod: `./gradlew build` (o `gradlew.bat build`) en `mod/` → `build/libs/ViciontParlante-Fabric-2.6.0.jar` (no el que termina en `-sources`).

`plugin/libs/` trae la API de ViciontEffects, que solo hace falta para compilar. Cada versión que se sube a `descargas/` se publica sola en Releases.
