# ViciontParlante

Música compartida desde el mueble Parlante de OneBlockPlugin para Minecraft Java 1.21.11. [Descargar ambos JAR en un ZIP](descargas/ViciontParlante-1.21.11.zip) · [Ver archivos por separado](descargas/)

![Vista previa del parlante con una cola de ejemplo](docs/Parlante.png)

## Cómo funciona (versión 2.3.1)

YouTube bloquea las IP de servidores y hostings: desde ahí pide «iniciar sesión» o «confirmar que no eres un bot» casi siempre. Por eso las versiones 1.x, que descargaban el audio en el servidor, fallaban.

Desde la 2.0.0 el audio se reproduce **en el PC de cada jugador**, con su propia conexión, igual que otros mods de música y vídeo:

- **El plugin (Paper)** solo coordina: guarda la cola, el volumen, el radio y el momento exacto de la canción, y avisa a los jugadores cercanos. No descarga ni procesa audio, así que no consume CPU ni ancho de banda del hosting.
- **El mod (Fabric)** lee el enlace, saca título, artista y duración, y le pide el audio a **[WaterMedia](https://github.com/SrRapero720/watermedia)**, que lo reproduce situado en el parlante. Todos los jugadores cercanos escuchan la misma parte de la canción al mismo tiempo.

### Todo el audio pasa por WaterMedia

Desde la 2.2.0 el mod **no incluye ningún reproductor, librería nativa (DLL) ni programa propio**: usa WaterMedia 3.x como API, el mismo que usan los mods de vídeo. WaterMedia se encarga de YouTube (yt-dlp y el po_token antibots), de decodificar el audio con FFmpeg y de reproducirlo con OpenAL. Gracias a eso:

- El mod pesa unos **85 KB** (antes 17 MB) y no lleva ejecutables que el antivirus pueda confundir con un troyano.
- Las canciones cargan en pocos segundos, como los vídeos de WaterMedia.
- **Pausar, reanudar, adelantar, atrasar o reiniciar es instantáneo**: se mueve el mismo reproductor, sin volver a buscar la canción.
- La canción **no empieza hasta que el audio está listo**: mientras carga, el tiempo y la barra quedan en 0:00 y luego arranca desde el principio para todos. Si el audio de un jugador no responde en 20 s, empieza igual para los demás.
- WaterMedia empieza a preparar el audio mientras el mod lee el título y la duración del enlace, así que la primera canción entra antes.
- En una cola, **la siguiente canción se abre 25 segundos antes** de que acabe la actual (en pausa y sin sonido), y el cambio de canción es inmediato. Solo hay una canción preparada a la vez.
- Si una canción no termina de abrir en 12 segundos, el mod pide a WaterMedia enlaces nuevos del mismo vídeo («Reintentando…»), después prueba otra versión («Probando otra fuente…») y, si nada funciona, muestra el motivo en rojo. Ya no se queda en «Cargando audio…» para siempre.
- Si el audio se queda en silencio mientras debería sonar (por un tirón del juego, de la red o de OpenAL), el mod lo detecta y lo reanuda solo en un par de segundos; si vuelve a pasar enseguida, reabre el audio en el mismo punto.
- Al entrar al servidor, reconectarte o cambiar de servidor con un proxy, el mod vuelve a presentarse solo. Si estás cerca de un parlante que suena, oyes la canción por donde va sin tocar nada.

También se pueden pegar **enlaces directos a un archivo de audio** por HTTPS (MP3, OGG, M4A, FLAC, WAV…). No se admiten radios en directo.

### Memoria y disco

El audio se reproduce en streaming y el mod no guarda canciones. Solo hay un reproductor por parlante y se libera al cambiar de canción, al alejarse o al salir del servidor, así que la memoria no crece con la duración de la cola.

WaterMedia tiene su propia caché de red: guarda en la carpeta temporal del sistema (`%TEMP%/watermedia/cache`) los archivos pequeños, de hasta 10 MB, durante 7 días, para que vuelvan a cargar al instante. Esto es de WaterMedia, no de ViciontParlante. Si no quieres que guarde nada, pon `cache = false` en la sección `[codecs.ffmpeg]` de `config/watermedia.toml`.

## Instalación

1. **Servidor:** apaga el servidor. Usa Java 21, Paper 1.21.11 y OneBlockPlugin. Retira el JAR anterior de ViciontParlante y coloca **ViciontParlante-Paper-2.3.1.jar** en `plugins/`. Se respeta `plugins/ViciontParlante/config.yml`.
2. **Jugadores:** cada jugador que quiera escuchar necesita, en `mods/`:
   - Fabric Loader 0.19.3 o posterior y Fabric API para 1.21.11.
   - **[WaterMedia](https://modrinth.com/mod/watermedia) 3.x** con sus binarios (*WaterMedia Binaries*). Si ya tienes un mod de vídeo que usa WaterMedia, ya lo tienes.
   - **ViciontParlante-Fabric-2.3.1.jar**. Retira las versiones anteriores: el servidor avisa si alguien entra con una que no es compatible.

Si vienes de 1.2.x o 1.3.x: la carpeta `plugins/ViciontParlante/bin/` y el archivo `youtube-cookies.txt` ya no se usan. Si subiste cookies, retíralas del hosting y cierra esa sesión desde tu cuenta.

## Uso

Haz clic derecho sobre un Parlante de la tienda de muebles. Pega un enlace y pulsa **Cargar** o Intro. Mayús + clic derecho conserva la recogida del mueble.

- Funcionan enlaces de YouTube y YouTube Music (vídeos, `youtu.be`, shorts y listas con `list=`), de Spotify (canciones, álbumes y listas públicas) y enlaces HTTPS directos a archivos de audio.
- Con Spotify, el mod lee título, artista, duración y portada, y busca en YouTube la versión que mejor coincide (prioriza audio oficial con la misma duración y evita versiones en vivo, remix, 8D, etc.).
- Si el vídeo exacto no se puede reproducir en el PC de un jugador, el mod busca automáticamente otra versión de la misma canción.
- Todos los jugadores con el mod que estén a un máximo de seis bloques pueden cambiar la canción, pausar, saltar, ajustar volumen y radio o activar el modo aleatorio. No se necesita OP.
- **La cola** admite hasta 500 temas. Se recorre con la rueda del ratón o la barra lateral, y el **buscador** de arriba filtra por título o artista al instante (sin distinguir mayúsculas ni tildes). **Ir a la actual** vuelve a la canción que suena.
- Las listas de YouTube se leen enteras hasta 500 vídeos. **Spotify solo deja leer las primeras 100 canciones** de una lista o álbum sin iniciar sesión; para listas más largas, usa la misma lista en YouTube Music.
- La música sigue al cerrar la pantalla y se atenúa con la distancia hasta el radio configurado (15 bloques por defecto).
- El estado de la pantalla sale en morado pastel cuando todo va bien («Listo», «Reproduciendo», «En pausa»…) y en rojo pastel solo si hay un problema.
- Cada jugador tiene su propio control **Viciont Parlante** en *Opciones → Música y sonidos* para subir o bajar el volumen de los parlantes sin tocar el resto de sonidos.

## Diagnóstico

Comando de administración (permiso `viciontparlante.admin`, OP por defecto; también desde la consola):

- `/viciontparlante estado`: jugadores con el mod y parlantes activos.
- `/viciontparlante reload`: vuelve a leer `config.yml` (radio, radio máximo, volumen y máximo de parlantes) sin reiniciar el servidor.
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

- Plugin: `mvn clean package` en `plugin/` → `target/ViciontParlante-Paper-2.3.1.jar`.
- Mod: `./gradlew build` (o `gradlew.bat build`) en `mod/` → `build/libs/ViciontParlante-Fabric-2.3.1.jar` (no el que termina en `-sources`).
