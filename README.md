# ViciontParlante

Música compartida desde el mueble Parlante de OneBlockPlugin para Minecraft Java 1.21.11. Descarga los dos JAR en [Releases](https://github.com/CrissyjuanxD/ViciontParlante/releases).

## Instalación

1. En el servidor usa Java 21, Paper 1.21.11 y OneBlockPlugin. Coloca el JAR **Paper** en `plugins/`.
2. Instala [yt-dlp](https://github.com/yt-dlp/yt-dlp/releases), [FFmpeg](https://ffmpeg.org/download.html) y [Deno](https://deno.com/) en la máquina del servidor. Usa una versión actual de yt-dlp con soporte de JavaScript para YouTube. Los tres ejecutables deben estar disponibles en el PATH del proceso de Paper. Si tu hosting los restringe, consulta si admite ejecutables externos.
3. Cada jugador que quiera escuchar instala Fabric Loader 0.19.3 o posterior, Fabric API para 1.21.11 y el JAR **Fabric** en `mods/`. El mod incluye la interfaz y funciona sin ViciontGuis.
4. Reinicia el servidor. Si hace falta, configura las rutas absolutas de yt-dlp y ffmpeg en `plugins/ViciontParlante/config.yml` y reinicia de nuevo.

## En el juego

Coloca el Parlante de la tienda de muebles. Haz clic derecho, pega un enlace público HTTPS y pulsa **Cargar** o Intro. Mayús + clic derecho conserva la recogida del mueble.

- YouTube y YouTube Music admiten enlaces de vídeos y listas. Si el enlace incluye `list=`, se carga la lista. Para una canción suelta usa el enlace sin ese parámetro.
- Spotify admite enlaces públicos de `open.spotify.com/track/…` y `open.spotify.com/playlist/…`. Se leen los títulos y artistas del reproductor público y se busca cada canción en YouTube. El audio procede de YouTube y la versión puede variar. La portada usa la imagen disponible o la miniatura del vídeo.
- La cola muestra cinco canciones por página y admite hasta 100 por enlace, según las que exponga el proveedor. Pulsa una canción para seleccionarla. Al terminar pasa a la siguiente. Aleatorio vuelve a mezclar al agotar la cola.
- Pulsa la barra de tiempo o los botones de 10 segundos para saltar. El servidor vuelve a cargar el audio al saltar. Una pista larga puede tardar. Si el proveedor restringe una canción, pasa a la siguiente.
- Pulsa las barras de volumen y radio para ajustar el parlante. Se oye hasta 15 bloques por defecto y pierde volumen al alejarte. La música sigue cuando cierras la pantalla. Cada jugador puede reducirla con los ajustes de música y volumen general de Minecraft.

## Servidor

La cola es temporal. Se descarta al retirar el mueble, descargar su chunk, reiniciar el servidor o dejar el parlante parado o en pausa sin la pantalla abierta durante diez minutos. El servidor transmite una mezcla mono de 24 kHz por oyente, hasta unos 48 kB/s por jugador antes de compresión. Necesita acceso a internet y permiso para lanzar procesos. Los clientes solo reciben audio y datos del servidor.

En config.yml, `radio`, `radio-maximo`, `volumen` y `max-parlantes` fijan los valores iniciales y límites. Por defecto cualquier jugador cercano puede controlar la música. Activa `solo-propietario` para reservar los controles al dueño y al permiso `viciontparlante.admin`. Usa música que puedas compartir. No se admiten cuentas privadas ni contenido que requiera iniciar sesión.

## Compilación con JDK 21

- En `plugin/` ejecuta `mvn package`. El JAR se genera en `target/`.
- En `mod/` ejecuta `./gradlew assemble` o `gradlew.bat assemble`. El JAR instalable de `build/libs/` es el que termina en `1.0.0.jar`.
