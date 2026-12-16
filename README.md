# ViciontParlante

Música compartida desde el mueble Parlante de OneBlockPlugin para Minecraft Java 1.21.11. [Descargar ambos JAR en un ZIP](descargas/ViciontParlante-1.21.11.zip) · [Ver archivos por separado](descargas/)

![Vista previa del parlante con una cola de ejemplo](docs/Parlante.png)

## Cómo funciona (versión 2.1.1)

YouTube bloquea las IP de servidores y hostings: desde ahí pide «iniciar sesión» o «confirmar que no eres un bot» casi siempre. Por eso las versiones 1.x, que descargaban el audio en el servidor, fallaban.

Desde la 2.0.0 el audio se reproduce **en el PC de cada jugador**, con su propia conexión, igual que otros mods de música y vídeo:

- **El plugin (Paper)** solo coordina: guarda la cola, el volumen, el radio y el momento exacto de la canción, y avisa a los jugadores cercanos. No descarga ni procesa audio, así que no consume CPU ni ancho de banda del hosting.
- **El mod (Fabric)** lee el enlace, busca el audio en YouTube y lo reproduce por el sistema de sonido de Minecraft, situado en el parlante. Todos los jugadores cercanos escuchan la misma parte de la canción al mismo tiempo.

### Cómo consigue el audio de YouTube: WaterMedia

Desde finales de 2026 YouTube exige un «po_token» antibots a los reproductores que no son el navegador, y el lector integrado (YouTube Source) casi nunca basta. Por eso el mod necesita **[WaterMedia](https://github.com/SrRapero720/watermedia) 3.x**, que usan también varios mods de vídeo: el mod le pide a WaterMedia el enlace del audio y lo reproduce en streaming. WaterMedia se encarga de mantener yt-dlp y el po_token al día; **ViciontParlante no descarga ni ejecuta ningún programa**. Si WaterMedia no consigue un vídeo, el mod prueba con el lector integrado y después con otra versión de la misma canción.

También se pueden pegar **enlaces directos a un archivo de audio** por HTTPS (MP3, OGG, M4A, FLAC, WAV…). No se admiten radios en directo.

El audio se reproduce en streaming. **No se guarda ninguna canción en disco**: el mod mantiene como máximo unos 9 segundos de audio en memoria por parlante (menos de 2 MB) y los descarta al reproducirlos. Se ha probado encadenando 40 canciones y la memoria se mantiene estable.

## Instalación

1. **Servidor:** apaga el servidor. Usa Java 21, Paper 1.21.11 y OneBlockPlugin. Retira el JAR anterior de ViciontParlante y coloca **ViciontParlante-Paper-2.1.1.jar** en `plugins/`. Se respeta `plugins/ViciontParlante/config.yml`.
2. **Jugadores:** cada jugador que quiera escuchar necesita Fabric Loader 0.19.3 o posterior, Fabric API para 1.21.11, **WaterMedia 3.x** y **ViciontParlante-Fabric-2.1.1.jar** en `mods/`. Hay que retirar las versiones anteriores del mod: el servidor avisa si alguien entra con una que no es compatible.

El mod pesa unos 17 MB porque incluye [LavaPlayer 2.2.7](https://github.com/lavalink-devs/lavaplayer), [YouTube Source 1.18.2](https://github.com/lavalink-devs/youtube-source) y sus decodificadores para Windows x64, macOS (Intel y Apple Silicon) y Linux x64/ARM64. Aparte de WaterMedia no hace falta instalar nada más.

Si vienes de 1.2.x o 1.3.x: la carpeta `plugins/ViciontParlante/bin/` y el archivo `youtube-cookies.txt` ya no se usan. Si subiste cookies, retíralas del hosting y cierra esa sesión desde tu cuenta.

## Uso

Haz clic derecho sobre un Parlante de la tienda de muebles. Pega un enlace y pulsa **Cargar** o Intro. Mayús + clic derecho conserva la recogida del mueble.

- Funcionan enlaces de YouTube y YouTube Music (vídeos, `youtu.be`, shorts y listas con `list=`), de Spotify (canciones, álbumes y listas públicas) y enlaces HTTPS directos a archivos de audio.
- Con Spotify, el mod lee título, artista, duración y portada, y busca en YouTube la versión que mejor coincide (prioriza audio oficial con la misma duración y evita versiones en vivo, remix, 8D, etc.).
- Si el vídeo exacto no se puede reproducir en el PC de un jugador, el mod busca automáticamente otra versión de la misma canción.
- Todos los jugadores con el mod que estén a un máximo de seis bloques pueden cambiar la canción, pausar, saltar, ajustar volumen y radio o activar el modo aleatorio. No se necesita OP.
- La cola admite hasta 100 temas, cinco por página. La música sigue al cerrar la pantalla y se atenúa con la distancia hasta el radio configurado (15 bloques por defecto). Cada jugador puede bajar su volumen con el control **Bloques musicales** (Música y sonidos) de Minecraft.

## Diagnóstico

`parlanteestado` en la consola, o `/parlanteestado` con el permiso `viciontparlante.admin`, muestra los jugadores con el mod y los parlantes activos.

En la pantalla del parlante aparece en rojo el motivo si un jugador no puede reproducir algo:

- **Bloqueo de YouTube:** YouTube rechaza la conexión de ese jugador (pasa con VPN, conexiones compartidas o redes de centros de datos). Si los vídeos de YouTube sí se ven en otro mod con WaterMedia, debería funcionar igual.
- **Instala WaterMedia:** falta WaterMedia 3.x en `mods/`. Los enlaces directos de audio funcionan igual sin él.
- **No es un archivo de audio compatible / Solo archivos de audio, no radios:** el enlace directo no es un audio que se pueda reproducir.
- **Vídeo no disponible / Restringido por edad:** el vídeo es privado, se ha borrado o requiere cuenta.
- **Sin conexión con YouTube / Tiempo agotado:** problema de red del jugador.

## Compilación

Con JDK 21:

- Plugin: `mvn clean package` en `plugin/` → `target/ViciontParlante-Paper-2.1.1.jar`.
- Mod: `./gradlew build` (o `gradlew.bat build`) en `mod/` → `build/libs/ViciontParlante-Fabric-2.1.1.jar` (no el que termina en `-sources`).
