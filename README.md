# ViciontParlante

Música compartida desde el mueble Parlante de OneBlockPlugin para Minecraft Java 1.21.11. Descarga los dos JAR en [descargas](descargas/).

![Vista previa del parlante con una cola de ejemplo](docs/Parlante.png)

La portada ocupa el lugar del altavoz cuando está disponible. El ecualizador responde a la mezcla de audio que recibe cada jugador. La imagen es una vista previa con datos de ejemplo.

## Instalación

1. Usa Java 21, Paper 1.21.11 y OneBlockPlugin en el servidor. Con el servidor apagado, coloca el JAR **Paper** en `plugins/`. Retira el JAR anterior si estás actualizando. Conserva la carpeta de configuración.
2. Cada jugador que quiera escuchar instala Fabric Loader 0.19.3 o posterior, Fabric API para 1.21.11 y el JAR **Fabric** en `mods/`. El mod incluye la interfaz y funciona sin ViciontGuis.
3. Inicia Paper y ejecuta `parlanteestado` desde la consola del panel o `/parlanteestado` como operador. Verás el sistema y la arquitectura del servidor, además del estado de yt-dlp, FFmpeg y Deno. Solo el servidor necesita estos tres programas. Si los tres muestran **OK**, ya puedes usar el parlante.

## HolyHosting

La consola de Minecraft acepta comandos de Paper. Para instalar programas con un plan de hosting compartido, consulta si tu plan permite ejecutar archivos externos y usa el gestor de archivos o SFTP. Si el proveedor ya los incluye, puedes usar los nombres del sistema o las rutas que te indique soporte.

Si el comando muestra **Linux amd64** o **Linux x86_64** con glibc, descarga en tu computadora las herramientas que falten. Si ves otra arquitectura o usas Alpine con musl, pide a soporte las versiones compatibles.

| Herramienta para Linux x86_64 | Archivo que debes subir |
| --- | --- |
| [yt-dlp autónomo](https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp_linux) | Renombra `yt-dlp_linux` a `yt-dlp`. Esta distribución incluye los componentes de JavaScript de yt-dlp. |
| [FFmpeg compilado por BtbN](https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/ffmpeg-master-latest-linux64-gpl.tar.xz) | Descomprime el archivo `.tar.xz` y extrae `bin/ffmpeg`. |
| [Deno](https://github.com/denoland/deno/releases/latest/download/deno-x86_64-unknown-linux-gnu.zip) | Descomprime el ZIP y extrae `deno`. |

1. Apaga el servidor. Crea la carpeta `bin` dentro de `plugins/ViciontParlante/` y sube los archivos extraídos. Debe quedar así.

```text
plugins/
├── ViciontParlante-Paper-1.1.0.jar
└── ViciontParlante/
    ├── config.yml
    └── bin/
        ├── yt-dlp
        ├── ffmpeg
        └── deno
```

2. Asigna permiso de ejecución a los tres archivos. Por ejemplo, en FileZilla por SFTP, selecciona los tres, haz clic derecho, abre **Permisos de archivo** y escribe **755**. Si tu plan lo impide, consulta a soporte.
3. Deja los nombres predeterminados en `config.yml`. El plugin busca primero en `bin/` y después en el PATH de Paper. Si vienes de 1.0.0, la ausencia de la clave `deno` usa el valor por defecto. Si soporte te da una ruta absoluta, puedes indicarla en la clave correspondiente.
4. Inicia el servidor y ejecuta `parlanteestado` otra vez. **OK** indica que cada programa respondió a su comando de versión. La reproducción también necesita acceso saliente HTTPS y que los servicios acepten la IP del servidor. Los proveedores pueden restringir vídeos o pedir inicio de sesión.

Si aparece `Permission denied` incluso con permisos 755, o el panel bloquea la instalación, envía este texto a soporte junto con el resultado del comando.

> Uso Paper 1.21.11 con Java 21. ¿Mi plan permite que un plugin lance yt-dlp, ffmpeg y deno con ProcessBuilder desde plugins/ViciontParlante/bin/ y acceda por HTTPS a YouTube y Spotify? Si la carpeta bloquea la ejecución, ¿podrían instalar estas herramientas en el contenedor y darme sus rutas absolutas?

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
- En `mod/` ejecuta `./gradlew assemble` o `gradlew.bat assemble`. El JAR instalable de `build/libs/` es el que termina en `1.1.0.jar`.
