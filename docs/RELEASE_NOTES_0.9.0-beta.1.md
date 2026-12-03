# Sound Stickers 0.9.0-beta.1

Primera beta pública. Crea **stickers de WhatsApp con sonido** desde un vídeo, GIF o imagen,
todo en tu teléfono, y envíalos con tu propia sesión de WhatsApp Web dentro de la app.

> [!WARNING]
> **App no oficial y bajo tu responsabilidad.** No está afiliada a WhatsApp ni a Meta. Usa
> funciones internas de WhatsApp Web que no son públicas: WhatsApp podría considerarlo contrario
> a sus condiciones y **limitar o suspender tu cuenta**. Úsala con moderación.

## Novedades

- **Editor tipo CapCut**: reproductor en bucle con el audio exacto del sticker, línea de tiempo
  con asas para recortar, y herramientas de Encuadre (Llenar / Encajar), Audio, Formato y Pack.
- **Vista previa con sonido** del sticker terminado antes de enviarlo.
- **Vinculación guiada** de WhatsApp por número de teléfono (sin QR), con código de 8 caracteres.
- **Recientes**: los últimos 20 stickers, para reenviarlos o borrarlos.
- **Doctor de conexión**: comprueba la sesión y los módulos de WhatsApp Web, y copia el log.
- Corregido: los vídeos grabados con la cámara (girados) salían de lado.

## Instalación

1. Descarga `SoundStickers-0.9.0-beta.1.apk` (abajo, en *Assets*).
2. Ábrelo en el teléfono y permite «Instalar apps de origen desconocido» si te lo pide.
3. Requiere **Android 10 o superior**.

SHA-256 del APK:
`c76dfb81b8ba98689c45b6e4fe05b1e8d4be44ba8b28d9a62e0ea4bece47cf01`

## Limitaciones conocidas

- Crear un sticker es lento (~45 s para un clip de 6 s); mejor clips cortos de 2–5 s.
- Con imagen o GIF el editor muestra el encuadre fijo (sin animación en la vista previa).
- Solo en español.
- Probada sobre todo en un único dispositivo (Android 16). Si falla en el tuyo, abre un issue.

## Reportar un problema

Abre el **Doctor** (icono ✓ de la cabecera) → **Copiar log**, y pégalo en un
[issue](https://github.com/LuigiFz/wa-sound-stickers-android/issues) junto con tu modelo de
teléfono. Revisa antes el log: puede incluir nombres de archivos.
