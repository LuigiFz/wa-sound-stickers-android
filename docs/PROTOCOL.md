# Protocolo del sticker con sonido de WhatsApp

> Obtenido del análisis del repo `Shirtep/WA-audio-stickers`, de stickers reales
> y del código de WhatsApp Web (noviembre–diciembre 2026). WhatsApp puede
> cambiar cualquiera de estos detalles.

---

## 1. Dos archivos, un mensaje

Un sticker con sonido **no es un WebP con audio dentro**. Son dos archivos
separados dentro del mismo mensaje:

| Pieza | Formato | Límite | Dónde va |
|---|---|---|---|
| Sticker | WebP animado 512 px | ~1 MB | `stickerMessage` |
| Audio | Ogg/Opus (o M4A) | 1 MB | `audioMessage` anidado |

El WebP lleva en su **EXIF** el SHA-256 (base64) del audio sin cifrar, en la
clave `sound-sha256`. El vínculo real está en el mensaje.

---

## 2. EXIF del WebP

Bloque TIFF **big-endian** con un único tag `0x5741` ("WA") que contiene un JSON:

```json
{
  "sticker-pack-id": "uuid",
  "sticker-pack-name": "Pack",
  "sticker-pack-publisher": "Autor",
  "emojis": ["🔊"],
  "sound-sha256": "base64-del-sha256-del-audio"
}
```

Implementación: `WebpMuxer.exifWhatsApp()` en `StickerEngine.buildExif()`.

Estructura del bloque (26 bytes de cabecera + JSON):

- `MM 00 2A` (big-endian)
- offset IFD = 8
- 1 entrada
- tag `0x5741`, tipo 7 (UNDEFINED), count = longitud del JSON
- offset del valor = 26

---

## 3. Estructura del mensaje (protobuf)

```
Message {
  audioStickerMessage (134): FutureProofMessage {
    message (1): Message {
      stickerMessage (26): StickerMessage {
        url, fileSha256, fileEncSha256, mediaKey, mimetype = "image/webp",
        height, width, directPath, fileLength, mediaKeyTimestamp,
        isAnimated, emojis, …
        audioMessage (26): AudioMessage {   // oneof "audio"
          url, directPath, mediaKey, mediaKeyTimestamp,
          fileSha256, fileEncSha256, fileLength,
          seconds, mimetype = "audio/ogg; codecs=opus"
        }
      }
    }
  }
}
```

- Se envía con `<message type="media">` y `<enc mediatype="sticker">`.
- Al recibir, el audio se descarta si `mediaKey`, `fileSha256` o
  `fileEncSha256` no miden 32 bytes, si falta `directPath`/`url`, o si el
  `mimetype` no es válido.

---

## 4. Audio

| Aspecto | Valor |
|---|---|
| Formatos aceptados | `audio/ogg; codecs=opus`, `audio/mp4`, `audio/m4a`, `audio/x-m4a` |
| Peso máximo | 1.000.000 bytes |
| Tipo de subida | `audio` (claves "WhatsApp Audio Keys") |
| Formato habitual | Opus mono 48 kHz ~32 kbps |
| Duración | `seconds` entero; conviene que coincida con la animación |

En la app:

1. `MediaExtractor` + `MediaCodec` decodifican el audio.
2. Se usa la **frecuencia de salida real del decoder** (importante con HE-AAC/SBR:
   el contenedor puede decir 22050 y el decoder entregar 44100).
3. Se pasa a mono 48 kHz con resample lineal y fundido de 8 ms.
4. Se codifica con `MediaCodec` (`audio/opus`) o fallback AAC/M4A.
5. `OggMuxer` arma las páginas Ogg (CRC, `OpusHead`, `OpusTags`, granule).

---

## 5. Sticker WebP

- WebP animado, lado máximo 512 px.
- Contenedor RIFF: `VP8X` (animación + EXIF), `ANIM`, `ANMF` por cuadro, `EXIF`.
- Cada cuadro es un WebP estático codificado con `Bitmap.compress`; se extraen
  sus chunks `VP8 `/`VP8L`/`ALPH` y se meten en `ANMF`.
- El servidor rechaza > ~1 MB (HTTP 413).
- Guía oficial: cada cuadro dura al menos 8 ms.
- La app deduce frames idénticos y fusiona duraciones.

---

## 6. Envío desde WhatsApp Web

Módulos internos usados (pueden cambiar):

```
WAWebChatCollection
WAWebMsgCollection
WAWebMediaPrep
WAWebMediaOpaqueData
WAWebUploadManagerMainThread
WAWebUploadManager
WAWebCreateMediaUploadMetrics
WAWebMmsMediaTypes
WAWebMediaGetUploadOriginForChat
WAWebSoundStickerGating
WAWebSoundStickerUtils
WAWebABProps
WAWebModalManager
WAWebForwardMessageFlowLoadable
WAWebStateUtils
WAWebUserPrefsMeUser
WAWebFindChatAction
WAWebSendMsgResultAction
WAWebAck
react / WALogger
```

Flujo:

1. Parchear `WAWebABProps.getABPropConfigValue` para devolver `true` en:
   - `sound_stickers_consumption_enabled`
   - `sound_stickers_creation_enabled`
   - `sound_stickers_audio_playing_enabled`
2. Parchear `WAWebSoundStickerGating` si existe.
3. Subir el Ogg con `WAWebUploadManagerMainThread.encryptAndUpload`
   (`type: MEDIA_TYPES.AUDIO`).
4. Construir `stickerAudio`:
   - `deprecatedMms3Url` (url)
   - `directPath`
   - `mediaKey` (base64)
   - `mediaKeyTimestamp`
   - `filehash` (SHA-256 base64 del audio)
   - `encFilehash` (base64)
   - `size`
   - `mimetype`
   - `duration` (segundos)
5. Validar con `WAWebSoundStickerUtils.isCompleteStickerAudio`.
6. Enviar:
   ```js
   const opaque = await WAWebMediaOpaqueData.createFromData(webpBlob, "image/webp");
   const data = { type:"sticker", mediaBlob:opaque, mimetype:"image/webp",
                  size:webpBlob.size, fullWidth:512, fullHeight:512,
                  isAnimated:true, emojis:["🔊"] };
   const prep = new MediaPrep("sticker", Promise.resolve(data));
   await prep.sendToChat({ chat, options: { stickerAudio } });
   ```
7. Esperar `msg.ack >= WAWebAck.ACK.SENT`.
8. Opcional: abrir `WAWebForwardMessageFlowLoadable` para reenviar.

Implementación: `app/src/main/assets/sender/sender.js`.

---

## 7. Límites y sincronía

- WhatsApp no exige que audio y animación duren lo mismo. La app usa la
  duración del clip y recorta el audio; el slider de sincronía mueve el inicio
  del audio ±200 ms.
- Un sticker fijo con sonido es válido para el protocolo, pero no está
  comprobado que todos los clientes lo reproduzcan.
- El audio se descarta si el gate de la cuenta no está activo; la app lo fuerza
  solo en el navegador.

---

## 8. Referencias

- `docs/como-funciona.md` del repo original.
- `Shirtep/WA-audio-stickers` (PolyForm Noncommercial 1.0.0).
- Código de WhatsApp Web (módulos internos), sujeto a cambios.
