# ViciontParlante

Música compartida desde el mueble Parlante de Viciont Hardcore 3 o de OneBlockPlugin para Minecraft Java 1.21.11. [Descargar ambos JAR en un ZIP](descargas/ViciontParlante-1.21.11.zip) · [Ver archivos por separado](descargas/)

![Vista previa del parlante con una cola de ejemplo](docs/Parlante.png)

La portada ocupa el lugar del altavoz cuando está disponible. El ecualizador responde a la mezcla de audio que recibe cada jugador. La imagen usa datos de ejemplo.

## Instalación en HolyHosting

1. Apaga el servidor. Usa Java 21, Paper 1.21.11 y el plugin que tenga los muebles: el de Viciont Hardcore 3 o OneBlockPlugin. Retira el JAR anterior de ViciontParlante y coloca **ViciontParlante-Paper-1.4.0.jar** en `plugins/`.
2. Inicia Paper. El JAR incluye [LavaPlayer 2.2.7](https://github.com/lavalink-devs/lavaplayer) y [YouTube Source 1.18.2](https://github.com/lavalink-devs/youtube-source) con los componentes de audio para Linux x64 y ARM64 con glibc y Windows x64. No hace falta instalar Lavalink, yt-dlp, FFmpeg ni Deno.
3. Cada jugador que quiera escuchar necesita Fabric Loader 0.19.3 o posterior, Fabric API para 1.21.11 y **ViciontParlante-Fabric-1.4.0.jar** en `mods/`. El mod 1.1.0 sigue sirviendo para oír el parlante, pero no tiene el botón de luces ni oye las canciones de los efectos.
4. Opcional: con [ViciontEffects](https://github.com/CrissyjuanxD/ViciontEffects) 1.1.0 en el servidor y en los jugadores, el parlante tiene luces y los efectos pueden llevar canciones de YouTube y Spotify.

### Si vienes de 1.2.x

Se respetan `radio`, `radio-maximo`, `volumen` y `max-parlantes` en `plugins/ViciontParlante/config.yml`. Las opciones antiguas de propietario, herramientas y sesión ya no tienen efecto. La carpeta `plugins/ViciontParlante/bin/` queda sin uso y puedes retirarla si solo contiene las herramientas anteriores.

El plugin ya no lee cookies. Si subiste `youtube-cookies.txt`, retíralo del hosting y revoca esa sesión desde tu cuenta. El plugin no borra archivos del servidor al actualizarse.

## Uso

Haz clic derecho sobre un Parlante de la tienda de muebles. Pega un enlace público HTTPS y pulsa **Cargar** o Intro. Mayús + clic derecho conserva la recogida del mueble.

- Todos los jugadores con el mod que abran la interfaz y permanezcan a un máximo de seis bloques pueden cambiar la canción, pausar, ajustar volumen y radio o activar el modo aleatorio. El cambio se aplica al parlante y a todos sus oyentes. No se necesita OP ni ser propietario.
- YouTube y YouTube Music admiten enlaces de vídeos y listas. Si el enlace incluye `list=`, se carga la lista. Para una canción suelta usa el enlace sin ese parámetro.
- Para enlaces públicos de Spotify, el plugin lee título, artista y portada del reproductor web e intenta encontrar la canción en YouTube. Compara hasta tres resultados por duración. La versión puede variar. El audio de ambos tipos de enlace procede de YouTube.
- La cola muestra cinco canciones por página y admite hasta 100 temas según los que publique el proveedor. Selecciona cualquier canción para reproducirla. Al terminar pasa a la siguiente. El modo aleatorio vuelve a mezclar al agotar la cola.
- Pulsa la barra de tiempo o los botones de diez segundos para saltar. Cada jugador puede ajustar el volumen personal con los controles de música y volumen general de Minecraft. La música continúa al cerrar la pantalla y se atenúa al alejarse hasta el radio configurado, de 15 bloques por defecto.

## Luces

![Luces de ViciontEffects alrededor del parlante](docs/Luces.jpg)

Con ViciontEffects puesto sale el botón **Luces** en la pantalla del parlante. Las luces siguen la música que suena, se apagan en pausa y siguen de una canción a otra.

Son el efecto `conciertos/disco` y se cambian en el juego con `/vfx`. En `plugins/ViciontParlante/config.yml`:

- `luces`: qué efecto usar. Vacío (`''`) quita el botón.
- `luces-encendidas`: `true` para que cada parlante empiece con ellas puestas.

## Canciones de los efectos

Un efecto de ViciontEffects puede llevar un enlace de YouTube o Spotify, que se pega en su editor. Suena con el mismo sistema que el parlante, pero la oyen igual de fuerte todos los que ven el efecto, sin bajar con la distancia. Cada jugador la ajusta con **Bloques musicales**; la del parlante, con **Música**.

## Diagnóstico

En la consola escribe `parlanteestado` o usa `/parlanteestado` con el permiso `viciontparlante.admin`. Muestra el motor, el número de parlantes activos y el último fallo desde el arranque. Para más detalles busca `[ViciontParlante] [Audio]` en la consola.

El servidor necesita acceso HTTPS a YouTube, Spotify y sus servicios de imágenes. YouTube puede exigir verificación, rechazar una solicitud o limitar las peticiones del hosting. Esto puede afectar también a los enlaces de Spotify. El plugin funciona sin sesión. Usa solo música pública que puedas compartir.

## Servidor y compilación

La cola es temporal. Se descarta al retirar el mueble, descargar su chunk, reiniciar el servidor o dejar el parlante parado o en pausa sin la pantalla abierta durante diez minutos. El servidor transmite una mezcla mono de 24 kHz por oyente, hasta unos 48 kB/s por jugador antes de compresión. Con 80 jugadores oyendo a la vez son unos 31 Mbps de subida.

Con JDK 21, ejecuta `mvn clean package` en `plugin/` y utiliza `target/ViciontParlante-Paper-1.4.0.jar`. El archivo con prefijo `original-` carece de las bibliotecas de audio. En `mod/` ejecuta `./gradlew assemble` o `gradlew.bat assemble` y usa el JAR de `build/libs/` que termina en `1.4.0.jar`.

Cada versión que se sube a `descargas/` se publica sola en [Releases](https://github.com/CrissyjuanxD/ViciontParlante/releases). `plugin/libs/` trae la API de ViciontEffects, que solo hace falta para compilar.
