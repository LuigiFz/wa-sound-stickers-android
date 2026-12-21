<p align="center"><img src="art/logo-256.png" width="128" alt="Logo de Sound Stickers"></p>

# Sound Stickers

Crea **stickers de WhatsApp con sonido** desde un vídeo, GIF o imagen, directamente en tu
teléfono Android. Todo el procesado (WebP animado y audio Ogg/Opus) ocurre en el dispositivo:
sin servidores, sin cuentas y sin telemetría.

<p align="center">
  <a href="https://github.com/LuigiFz/wa-sound-stickers-android/releases/latest/download/SoundStickers.apk">
    <img src="https://img.shields.io/github/v/release/LuigiFz/wa-sound-stickers-android?label=Descargar%20APK&style=for-the-badge&logo=android&logoColor=white&color=25D366" alt="Descargar APK (última versión)">
  </a>
  <br>
  <sub>Android 10 o superior · 10 MB · <a href="https://github.com/LuigiFz/wa-sound-stickers-android/releases">todas las versiones</a> · <a href="https://sound-stickers.vercel.app/">web</a></sub>
</p>

> [!WARNING]
> **No oficial y bajo tu responsabilidad.** Esta app no está afiliada a WhatsApp ni a Meta.
> Para enviar stickers con sonido usa tu sesión de WhatsApp Web con funciones internas que no son
> públicas. WhatsApp podría considerarlo contrario a sus condiciones y **limitar o suspender tu
> cuenta**. Úsala con moderación. Proyecto personal y no comercial.

<p align="center">
  <a href="https://sound-stickers.vercel.app/assets/anuncio.mp4">
    <img src="docs/screenshots/anuncio.webp" width="280" alt="Anuncio de Sound Stickers (fragmento animado)">
  </a>
  <br>
  <sub>▶ <a href="https://sound-stickers.vercel.app/assets/anuncio.mp4">Ver el anuncio completo con sonido</a> (45 s)</sub>
</p>

<p align="center">
  <img src="docs/screenshots/editor.png" width="280" alt="Editor: vista previa con encuadre y línea de tiempo">
  &nbsp;&nbsp;
  <img src="docs/screenshots/resultado.png" width="280" alt="Sticker terminado, listo para enviar">
</p>

## Características

- **Editor** a pantalla completa con las herramientas abajo: vista previa en bucle con el audio exacto
  del sticker, línea de tiempo con asas y onda de audio (tramo de hasta 10 s, el límite de WhatsApp),
  encuadre **Cuadrado** o **Completo** (bordes transparentes); gira 90° y voltea en horizontal.
- **Texto** sobre el sticker: 6 letras, 7 colores y 4 estilos; se mueve arrastrando y se agranda pellizcando.
- **Audio** del propio vídeo, **tu voz grabada**, otro archivo o **sin sonido** (sticker normal), con ajuste de sincronía ±200 ms.
- **Efectos de voz**: Ardilla, Grave, Robot y Eco; se oyen en la vista previa tal como saldrán.
- **En español, inglés y portugués**, según el idioma del teléfono.
- **Formato**: calidad (512/384/256 px) y movimiento (8–60 fps), ajustado automáticamente al límite de 1 MB.
- **Vista previa con sonido** del sticker terminado antes de enviarlo.
- **Envío** al chat abierto, a ti mismo o a un grupo por nombre, desde WhatsApp Web dentro de la app.
- **Vinculación guiada** por número de teléfono (sin escanear QR).
- **Recientes** para reenviar los últimos 20 stickers.
- **Doctor de conexión** para diagnosticar problemas con WhatsApp Web.
- **Compartir → Sound Stickers** desde WhatsApp o la galería.

## Descargar

1. Descarga **[SoundStickers.apk](https://github.com/LuigiFz/wa-sound-stickers-android/releases/latest/download/SoundStickers.apk)** desde el móvil.
2. Ábrelo y, si te lo pide, permite «Instalar apps de origen desconocido» para tu navegador.
3. Requiere **Android 10 o superior**. Las versiones anteriores están en
   [Releases](https://github.com/LuigiFz/wa-sound-stickers-android/releases).

### En el ordenador (beta, también si tienes iPhone)

Extensión para Chrome y Edge en `desktop/sound-stickers`: crea el sticker en el navegador
(WebCodecs, sin subir nada) y lo envía con tu WhatsApp Web usando el mismo `sender.js` que la app.

1. Descarga **[sound-stickers-extension.zip](https://sound-stickers.vercel.app/assets/sound-stickers-extension.zip)** y descomprímelo.
2. Abre `chrome://extensions` (o `edge://extensions`) y activa el **Modo de desarrollador**.
3. **Cargar descomprimida** → elige la carpeta `sound-stickers`.
4. Pulsa el icono de Sound Stickers, crea el sticker y envíalo.

Para desarrollar: `node desktop/build.mjs` copia `sender.js` de la app y genera el zip en `docs/assets/`;
`node --test desktop/test/*.test.mjs` prueba los muxers WebP/Ogg y el EXIF.

## Uso

1. Abre la app y acepta el aviso.
2. **Vincula WhatsApp**: escribe tu número, copia el código de 8 caracteres y pégalo en
   WhatsApp → Ajustes → Dispositivos vinculados → Vincular con el número de teléfono.
3. **Elige un vídeo**, recorta el tramo en la línea de tiempo y ajusta encuadre, audio y formato.
4. Pulsa **Crear sticker**, escucha el resultado y pulsa **Enviar**.
5. El sticker aparece en tu WhatsApp; desde ahí puedes reenviarlo con su audio.

## Compilar

Requisitos: JDK 17+ y Android SDK 36. El proyecto incluye Gradle wrapper.

```powershell
.\gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

### Release firmada

1. Crea una clave una sola vez y guárdala fuera del repositorio:

   ```powershell
   keytool -genkeypair -v -keystore C:\ruta\segura\sound-stickers.jks -alias soundstickers -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Crea `keystore.properties` en la raíz (ignorado por git):

   ```properties
   storeFile=C:/ruta/segura/sound-stickers.jks
   storePassword=TU_CONTRASEÑA
   keyAlias=soundstickers
   keyPassword=TU_CONTRASEÑA
   ```

3. `.\gradlew.bat :app:assembleRelease` → `app/build/outputs/apk/release/app-release.apk`.

Sin `keystore.properties` se genera un APK sin firmar.

## Cómo funciona

Un sticker con sonido no es un WebP con audio dentro: son **dos archivos en el mismo mensaje**.

- **Sticker**: WebP animado (contenedor RIFF/VP8X/ANIM/ANMF propio) con un bloque EXIF
  que incluye el SHA-256 del audio.
- **Audio**: Opus mono 48 kHz codificado con `MediaCodec` en un contenedor Ogg propio
  (con respaldo AAC/M4A).
- **Envío**: WhatsApp no ofrece API para esto en Android, así que la app usa tu sesión de
  WhatsApp Web en un WebView y construye el mensaje `audioStickerMessage`.

Los cuadros de vídeo se decodifican de una sola pasada con `MediaCodec` (~5 s para un clip de
8 s a 12 fps), con respaldo a `MediaMetadataRetriever`.

Detalles del formato y del envío en [`docs/PROTOCOL.md`](docs/PROTOCOL.md).

## Estructura

```
app/src/main/java/com/luigi/wasoundstickers/
  MainActivity.kt          pantalla principal, WebView y envío
  Editor.kt                editor: reproductor, encuadre y línea de tiempo
  StickerEngine.kt         orquestador: audio + cuadros + EXIF + WebP
  SequentialDecoder.kt     decodificación de vídeo de una pasada (MediaCodec)
  AudioPipeline.kt         audio → mono 48 kHz → Opus/AAC
  VoiceRecorder.kt         grabación de voz con el micrófono
  VoiceFx.kt               efectos de voz
  WebpMuxer.kt             contenedor WebP animado
  OggMuxer.kt              contenedor Ogg/Opus
  SenderInjector.kt        pasa el sticker al WebView
  OnboardingController.kt  bienvenida, aviso y vinculación guiada
  LinkKeepAliveService.kt  mantiene viva la app mientras se vincula
  RecentsStore.kt          historial local
  DebugLog.kt              log local para diagnóstico
app/src/main/assets/sender/sender.js   envío dentro de WhatsApp Web
docs/                                  protocolo, hoja de ruta y notas de versión
```

## Limitaciones

- El envío depende de módulos internos de WhatsApp Web y puede dejar de funcionar si cambian.
- El sticker con sonido es un mensaje, no un pack: no se añade a la galería de stickers.
- Compartir fuera de WhatsApp Web envía solo el WebP, sin audio.
- La web y la extensión de escritorio están solo en español.

## Privacidad

Sound Stickers no recoge ni envía datos a ningún servidor propio. Los vídeos se procesan en el
teléfono y los stickers solo salen hacia WhatsApp, desde tu propia sesión. El número de teléfono
que escribes para vincular se guarda únicamente en el dispositivo.

El micrófono solo se usa mientras grabas tu voz para un sticker. La grabación se queda en el teléfono
hasta que envías el sticker, y WhatsApp Web no recibe acceso al micrófono dentro de la app.

Para avisarte de versiones nuevas, la app consulta al abrirse (o cuando pulsas «Buscar
actualizaciones» en Ayuda) la lista pública de Releases de este repositorio en GitHub. Solo lee esa
lista y no envía ningún dato; GitHub ve la dirección IP como al visitar cualquier web. El aviso
automático se puede desactivar en Ayuda.

## Reportar un problema

Abre el **Doctor** (icono ✓) → **Copiar log** y pégalo en un
[issue](https://github.com/LuigiFz/wa-sound-stickers-android/issues/new/choose), indicando tu
modelo de teléfono y versión de Android.

## Licencia y créditos

[PolyForm Noncommercial 1.0.0](LICENSE): uso personal y no comercial.

Idea y formato del sticker con sonido basados en el trabajo de
[Shirtep/WA-audio-stickers](https://github.com/Shirtep/WA-audio-stickers); esta app es una
implementación independiente para Android. WhatsApp es una marca de Meta Platforms, Inc.
