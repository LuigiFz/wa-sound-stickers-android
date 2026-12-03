# Sound Stickers (Android)

App Android nativa en Kotlin para crear **stickers de WhatsApp con sonido** desde el propio
teléfono y enviarlos a tu cuenta de WhatsApp.

No usa servidores: el WebP animado y el audio Ogg/Opus se generan en el dispositivo.

> [!WARNING]
> **Beta, no oficial y bajo tu responsabilidad.** Esta app no está afiliada a WhatsApp ni a Meta.
> Para enviar stickers con sonido usa tu sesión de WhatsApp Web con funciones internas que no son
> públicas. WhatsApp podría considerarlo contrario a sus condiciones y **limitar o suspender tu
> cuenta**. Úsala con moderación. Proyecto personal y no comercial (PolyForm Noncommercial 1.0.0).

## Qué hace

1. Eliges un vídeo, GIF o imagen y, opcionalmente, un audio aparte.
2. Recortas el tramo, el tamaño (512/384/256 px) y los FPS (30/20/12/8).
3. La app codifica:
   - **WebP animado** con muxer RIFF propio (`ANMF`/`ANIM`) y EXIF `0x5741` con `sound-sha256`.
   - **Audio Opus** con `MediaCodec` y muxer **Ogg** propio (fallback AAC/M4A).
4. Puedes:
   - **Enviar** por WhatsApp Web (WebView con inyector) y luego reenviarlo desde la app nativa.
   - **Guardar** el `.webp` + `.ogg` en `Descargas/Sound Stickers`.
   - **Compartir sin sonido** el WebP por el selector de Android.
   - **Abrir WhatsApp** en el teléfono.

## Estado actual

- Crear desde vídeo, GIF o imagen; audio del vídeo o aparte.
- Recorte, 512/384/256 px, 30/20/12/8 fps, **sincronía A/V ±200 ms**.
- Preview animada, guardar, compartir WebP, abrir WhatsApp.
- Envío real con `stickerAudio` por WhatsApp Web (chat, uno mismo o grupo por nombre).
- **Crear y enviar** en un toque al grupo guardado.
- **Compartir desde WhatsApp → Sound Stickers**.
- Diseño glass/aurora, skeleton con shimmer, animaciones, parallax, text reveal,
  y **3D tilt** con glare en la preview.
- Audio corregido para HE-AAC (usa la frecuencia real del decoder).

## Documentación

- [`docs/PROTOCOL.md`](docs/PROTOCOL.md) — formato del audio-sticker y envío.
- [`docs/ROADMAP.md`](docs/ROADMAP.md) — siguientes bloques.

## Estructura

```
app/src/main/java/com/luigi/wasoundstickers/
  MainActivity.kt      UI, selección, sliders, resultado, WebView, puente
  StickerEngine.kt     orquestador: audio + cuadros + EXIF + WebP
  AudioPipeline.kt     decode/MediaCodec → mono 48 kHz → Opus/AAC
  WebpMuxer.kt         contenedor WebP animado (RIFF/VP8X/ANIM/ANMF/EXIF)
  OggMuxer.kt          contenedor Ogg/Opus (páginas, CRC, OpusHead/Tags)
  SenderInjector.kt    envía el sticker al WebView por trozos base64
  DebugLog.kt          log en /sdcard/Android/data/.../files/debug.log
  AuroraView.kt        fondo aurora animado
  SkeletonView.kt      skeleton con shimmer para WhatsApp Web
  RevealTextView.kt    titular con text reveal
  TiltController.kt    3D tilt + glare con acelerómetro
  VideoFrameSampler.kt decoder nativo EXPERIMENTAL (desactivado)
app/src/main/assets/sender/sender.js
  Inyector en el mundo principal de WhatsApp Web: AB props, subida de audio,
  MediaPrep.sendToChat({ stickerAudio }), ACK y diálogo Reenviar.
```

## Compilar

Requisitos: JDK 17+, Android SDK 36. El proyecto incluye Gradle wrapper.

```powershell
.\gradlew.bat :app:assembleDebug
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

También puedes abrirlo con Android Studio y sincronizar.

APK: `app/build/outputs/apk/debug/app-debug.apk`.

### Build de release firmada

1. Crea tu clave **una sola vez** y guárdala fuera del repo (si la pierdes, no podrás publicar
   actualizaciones con la misma firma):

   ```powershell
   keytool -genkeypair -v -keystore C:\ruta\segura\sound-stickers.jks -alias soundstickers -keyalg RSA -keysize 4096 -validity 10000
   ```

2. Crea `keystore.properties` en la raíz del proyecto (está en `.gitignore`, no se sube):

   ```properties
   storeFile=C:/ruta/segura/sound-stickers.jks
   storePassword=TU_CONTRASEÑA
   keyAlias=soundstickers
   keyPassword=TU_CONTRASEÑA
   ```

3. Compila:

   ```powershell
   .\gradlew.bat :app:assembleRelease
   ```

APK firmado: `app/build/outputs/apk/release/app-release.apk`. Sin `keystore.properties` se genera
`app-release-unsigned.apk` (no instalable). La build de release no incluye el hook de depuración JS.

## Uso

1. Abre la app y elige el vídeo o imagen.
2. Ajusta el recorte y pulsa **Crear sticker**.
3. Para enviarlo con sonido:
   - Pestaña **WhatsApp**.
   - En el mismo teléfono **no puedes escanear tu propio QR**: toca
     **«Iniciar sesión con número de teléfono»** y escribe el código de 8 caracteres
     desde WhatsApp → Dispositivos vinculados.
   - Abre un chat y pulsa **Enviar al chat**, o **Enviar a mí**.
4. El mensaje sale desde tu cuenta y aparece en la app de WhatsApp del teléfono;
   desde ahí puedes reenviarlo con audio.

### Atajo: compartir desde WhatsApp

En WhatsApp, abre un vídeo o imagen → **Compartir** → **Sound Stickers**.
La app se abre con el archivo ya cargado; ajusta y pulsa **Crear sticker**.

El botón **«Enviar a <grupo>»** de la tarjeta de resultado envía directamente al
último grupo usado (configurable). Se cambia desde **Enviar a un grupo…**.

El botón **«Crear y enviar a <grupo>»**, sobre el CTA, crea y envía en un solo
paso. El slider **Sincronía A/V** del bloque Formato mueve el audio ±200 ms.

## Formato (resumen)

- Sticker: WebP animado, lado máximo 512 px, ~1 MB máximo.
- Audio: `audio/ogg; codecs=opus` (o `audio/mp4`), ≤1 MB, mono 48 kHz ~32 kbps.
- El WebP lleva EXIF TIFF big-endian con el tag `0x5741` y un JSON con
  `sticker-pack-id`, `sticker-pack-name`, `sticker-pack-publisher`, `emojis` y `sound-sha256`.
- El envío usa los módulos internos de WhatsApp Web
  (`WAWebMediaPrep`, `WAWebUploadManagerMainThread`, `WAWebSoundStickerUtils`).

## Limitaciones

- WhatsApp no ofrece API/intent para stickers con sonido en Android: el envío depende de
  WhatsApp Web y de sus nombres internos, que pueden cambiar.
- El sticker con sonido es un mensaje, no un pack: no se importa en la galería de stickers.
- La app nativa solo puede compartir el WebP **sin audio**.
- Rendimiento: la extracción con `MediaMetadataRetriever` tarda ~0,6 s por cuadro;
  clips largos tardan más. Baja FPS o duración para acelerar.
- El decoder nativo (`VideoFrameSampler`) está desactivado: en el dispositivo de
  pruebas se queda esperando frames. No activar `USE_NATIVE_DECODER` sin probarlo.
- Uso personal. Revisa los términos de WhatsApp antes de distribuirla.

## Depuración

```powershell
adb shell cat /sdcard/Android/data/com.luigi.wasoundstickers/files/debug.log
```

El WebView de WhatsApp Web está a `initialScale(60)` para que quepa el layout de escritorio;
puedes hacer pinch-zoom dentro del WebView.
