# Roadmap priorizado

Ordenado por **impacto en el usuario / esfuerzo**. No es una lista de deseos:
cada bloque tiene criterio de aceptación.

---

## P0 — Ahora

### 1. Recientes / historial persistente
**Por qué:** hoy el resultado vive en memoria; si se cierra la app se pierde.

- Guardar en `filesDir/recents/<timestamp>/`: `sticker.webp`, `audio.ogg`,
  `meta.json` (grupo, side, fps, frames, audioMime, duración, fecha).
- Tira de miniaturas en Crear; tocar → cargar en la tarjeta de resultado.
- Mantener: guardar/compartir/borrar. Límite: 20.
- Criterio: cerrar la app, abrirla y reenviar un sticker sin recrearlo.

### 2. Doctor de conexión
**Por qué:** cuando falla el envío no se sabe si es sesión, módulos o red.

- Hoja con: sesión vinculada, `window.require`, módulos clave, AB props,
  último error, URL actual.
- Botones: **Copiar log**, **Reintentar**, **Re-vincular**.
- Criterio: detectar una sesión caducada y explicar el siguiente paso.

### 3. Onboarding de 3 pasos
- 1) 1 MB / 512 px; 2) vincular WhatsApp Web una vez; 3) crear → enviar.
- Solo la primera vez (`SharedPreferences`).
- Criterio: un usuario nuevo entiende el flujo sin leer la ayuda.

### 4. Decoder rápido (retomar)
- Salida por `ByteBuffer` (`COLOR_FormatYUV420Flexible`) o GL, no Surface.
- Watchdog de 2 s y fallback automático.
- Medir: 10 s a 12 fps en < 20 s.
- Criterio: no cuelga en el dispositivo y baja el tiempo a menos de la mitad.
- **No activar en release hasta cumplir el criterio.**

---

## P1 — Editor

### 5. Filmstrip + waveform
- Miniaturas del tramo + onda del audio.
- Handles de inicio/fin, scrubber y «probar selección».
- Criterio: recortar sin adivinar.

### 6. Crop / zoom / rotar / voltear
- Viewport cuadrado con gesto de pinza y arrastre.
- Fondo configurable para PNG/transparentes.
- Criterio: encuadrar un sujeto que no está centrado.

### 7. Modos de ajuste
- `repetir`, `congelar`, `independiente` cuando animación y audio duran distinto.
- Criterio: un clip de 3 s con audio de 8 s se comporta como se elige.

### 8. Servicio en primer plano
- Codificación fuera de la Activity + notificación de progreso.
- Criterio: cambiar de app durante la creación no la cancela.

---

## P2 — Producto

### 9. Packs / lote
- Varios stickers por proyecto, reordenar, enviar en serie.
- Exportar pack normal (sin sonido) por la API de stickers de Android.
- Criterio: crear 5 stickers y enviarlos sin repetir el flujo.

### 10. Overlays
- Texto, emoji, formas y filtros simples.
- Criterio: añadir un rótulo sin salir de la app.

### 11. Cámara / grabar audio
- Captura directa y recorte.
- Criterio: crear un sticker sin archivos previos.

### 12. Inglés
- Extraer strings y añadir `values-en`.
- Criterio: toda la UI y los errores en inglés.

### 13. Quick Settings / widget
- «Nuevo sticker» desde fuera.
- Criterio: abrir el flujo en un toque.

---

## P3 — Extra

- Galería de stickers propios con búsqueda.
- Favoritos.
- Exportar/importar proyecto.
- Perfiles de ajustes (presets).
- Diagnóstico de compatibilidad por dispositivo.

---

## Lo que NO se hará

- Subida a la nube / cuentas.
- Bot con número aparte (riesgo de ban).
- iOS (no hay API de audio-stickers).
- Automatización de la app nativa por Accessibility.
- Filtros/fotos que comprometan el límite de 1 MB sin avisar.
