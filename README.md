# ViciontParlante

Música compartida desde el mueble Parlante de OneBlockPlugin para Minecraft Java 1.21.11. Descarga los dos JAR en [descargas](descargas/).

![Vista previa del parlante con una cola de ejemplo](docs/Parlante.png)

La portada ocupa el lugar del altavoz cuando está disponible. El ecualizador responde a la mezcla de audio que recibe cada jugador. La imagen es una vista previa con datos de ejemplo.

## Instalación

1. Con el servidor apagado, pon **ViciontParlante-Paper-1.2.2.jar** en `plugins/` junto a OneBlockPlugin. Usa Paper 1.21.11 con Java 21. Retira el JAR anterior y conserva la configuración.
2. Inicia el servidor. El plugin prepara el audio en segundo plano. Cuando aparezca **Audio listo** en la consola, ya puedes cargar una canción.
3. Cada jugador que quiera escuchar necesita Fabric Loader 0.19.3 o posterior, Fabric API para Minecraft 1.21.11 y **ViciontParlante-Fabric-1.1.0.jar** en `mods/`. Si ya tienes este mod, solo actualiza el plugin del servidor. La interfaz sigue incluida en el mod.

## HolyHosting

En **Linux x86_64 o ARM64 con glibc** y **Windows x64**, el plugin instala automáticamente las herramientas que falten. Esto también se activa al actualizar desde una configuración anterior. No necesitas subir los programas por SFTP ni asignar permisos a las descargas del plugin.

- La primera descarga completa en Linux x86_64 ronda los 114 MB. Reserva unos 500 MB de disco libre para la instalación. Puedes ver el progreso con `parlanteestado` desde la consola o `/parlanteestado` como operador.
- Se respetan las rutas personalizadas de `config.yml`, los archivos de `plugins/ViciontParlante/bin/` y las herramientas disponibles en el PATH de Paper. Solo se descargan las que falten. Para usar exclusivamente tus propias instalaciones, pon `instalacion-automatica: false`.
- Las descargas proceden de [yt-dlp](https://github.com/yt-dlp/yt-dlp/releases/tag/2026.12.12), [ffmpeg-static](https://github.com/eugeneware/ffmpeg-static/releases/tag/b6.1.1) y [Deno](https://github.com/denoland/deno/releases/tag/v2.9.9). El JAR contiene las URLs, tamaños y sumas SHA-256 en `tools.json`. Se verifican los archivos antes de extraerlos y dar permiso de ejecución al usuario del servidor.
- Si se interrumpe una descarga, reinicia el servidor para reintentar. El plugin conserva las herramientas ya instaladas. Para usar otra versión puedes configurar su ruta absoluta en la clave `yt-dlp`, `ffmpeg` o `deno` y reiniciar.
- **OK** en cada herramienta indica que Paper pudo ejecutarla. El hosting debe permitir las descargas desde GitHub, la ejecución de programas externos y el acceso HTTPS a YouTube y Spotify. Algunos servicios pueden limitar la reproducción según la IP.

Si la consola indica `Permission denied` o bloquea la descarga, puedes enviar a soporte el resultado de `parlanteestado` junto con este mensaje.

> Uso Paper 1.21.11 con Java 21. ¿Mi plan permite descargar desde GitHub Releases y ejecutar yt-dlp, ffmpeg y deno con ProcessBuilder desde plugins/ViciontParlante/bin/? Si el contenedor lo restringe, ¿pueden instalar las tres herramientas y darme sus rutas absolutas?

## En el juego

Coloca el Parlante de la tienda de muebles. Haz clic derecho, pega un enlace público HTTPS y pulsa **Cargar** o Intro. Mayús + clic derecho conserva la recogida del mueble.

- YouTube y YouTube Music admiten enlaces de vídeos y listas. Si el enlace incluye `list=`, se carga la lista. Para una canción suelta usa el enlace sin ese parámetro.
- Spotify admite enlaces públicos de `open.spotify.com/track/…` y `open.spotify.com/playlist/…`. Se leen los títulos y artistas del reproductor público y se busca cada canción en YouTube. El audio procede de YouTube y la versión puede variar. Para Spotify se comparan hasta tres resultados por duración. Si el primer vídeo está restringido o falla su formato antes de que comience la canción, se puede probar otro resultado. La portada usa la imagen disponible o la miniatura del vídeo.
- La cola muestra cinco canciones por página y admite hasta 100 por enlace, según las que exponga el proveedor. Pulsa una canción para seleccionarla. Al terminar pasa a la siguiente. Aleatorio vuelve a mezclar al agotar la cola.
- Pulsa la barra de tiempo o los botones de 10 segundos para saltar. El servidor vuelve a cargar el audio al saltar. Una pista larga puede tardar. Si el proveedor restringe una canción, pasa a la siguiente.
- Pulsa las barras de volumen y radio para ajustar el parlante. Se oye hasta 15 bloques por defecto y pierde volumen al alejarte. La música sigue cuando cierras la pantalla. Cada jugador puede reducirla con los ajustes de música y volumen general de Minecraft.

## Diagnóstico del audio

Si un enlace falla, revisa la línea `[ViciontParlante] [Audio]` en la consola o ejecuta `/parlanteestado` como operador. El comando muestra el último fallo desde el arranque, aunque después hayas conseguido reproducir otra canción. El detalle distingue la búsqueda, la descarga desde YouTube y la conversión de FFmpeg.

Si YouTube exige validar la sesión o devuelve HTTP 403 o 429, puede afectar también a los enlaces de Spotify porque la música se obtiene de YouTube. Los tres indicadores **OK** solo comprueban que los programas arrancan. El plugin funciona sin sesión de forma predeterminada.

## Sesión opcional de YouTube

El aviso **Sign in to confirm you’re not a bot** significa que YouTube exige validar la solicitud. Puede ocurrir aunque el enlace sea público. Los enlaces de Spotify pueden fallar por el mismo motivo porque el audio también viene de YouTube.

La opción está desactivada por defecto. **Un archivo de cookies puede dar acceso a tu sesión.** Cualquier persona o plugin con acceso a los archivos del servidor, incluidas sus copias de seguridad, podría leerlo. Evita usar tu cuenta personal. Si no controlas quién accede a los archivos, deja la opción desactivada. Consulta la [documentación de yt-dlp para YouTube](https://github.com/yt-dlp/yt-dlp/wiki/Extractors#exporting-youtube-cookies) y los riesgos para la cuenta antes de decidir.

1. Apaga Paper y sustituye el JAR del plugin por la versión 1.2.2. Conserva `bin/` y el mod Fabric 1.1.0.
2. Si decides usar una sesión propia autorizada, coloca un archivo privado de cookies en formato Netscape **solo para youtube.com y sus subdominios** en `plugins/ViciontParlante/youtube-cookies.txt`. Restringe la lectura al usuario del servidor. No lo envíes por chat, no lo publiques en GitHub y no pegues su contenido en la consola o el YAML.
3. En `plugins/ViciontParlante/config.yml` añade o cambia la línea `sesion-youtube: true`. Inicia Paper.
4. Usa `/parlanteestado` como operador. El estado del archivo comprueba el formato local. Solo al reproducir una canción se sabe si YouTube acepta la sesión. Puede caducar o requerir validación adicional.

Con la opción activa, controlar los parlantes exige el permiso `viciontparlante.youtube` (OP por defecto). Si activaste `solo-propietario`, ese requisito sigue vigente. La música y los datos de la cola son compartidos. Usa solo contenido público que puedas compartir. Los jugadores no reciben el archivo de sesión. El plugin entrega una copia temporal privada a cada proceso de yt-dlp y la elimina al terminar. La consola omite el detalle de los errores de reproducción en este modo.

Para desactivar la sesión, apaga el servidor, pon `sesion-youtube: false`, retira el archivo y vuelve a iniciar Paper. Revoca la sesión en tu cuenta si sospechas que alguien pudo acceder al archivo.

## Servidor

La cola es temporal. Se descarta al retirar el mueble, descargar su chunk, reiniciar el servidor o dejar el parlante parado o en pausa sin la pantalla abierta durante diez minutos. El servidor transmite una mezcla mono de 24 kHz por oyente, hasta unos 48 kB/s por jugador antes de compresión. Necesita acceso a internet y permiso para lanzar procesos. Los clientes solo reciben audio y datos del servidor.

En config.yml, `radio`, `radio-maximo`, `volumen` y `max-parlantes` fijan los valores iniciales y límites. Por defecto cualquier jugador cercano puede controlar la música. Activa `solo-propietario` para reservar los controles al dueño y al permiso `viciontparlante.admin`. Usa música que puedas compartir. Utiliza enlaces públicos.

## Compilación con JDK 21

- En `plugin/` ejecuta `mvn package`. El JAR se genera en `target/`.
- En `mod/` ejecuta `./gradlew assemble` o `gradlew.bat assemble`. El JAR instalable de `build/libs/` es el que termina en `1.1.0.jar`.
