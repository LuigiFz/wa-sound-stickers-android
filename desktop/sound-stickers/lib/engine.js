// Motor del creador en el navegador: cuadros (vídeo/GIF/imagen) → WebP animado, audio → Ogg/Opus.
// Mismas reglas que StickerEngine.kt: ≤ 1 MB, lado 512 máx., ajuste por calidad → fps → tamaño.
import { build, animationInfo, replaceExif } from "./webp.js";
import { buildOpus } from "./ogg.js";
import { buildExif, sha256Base64 } from "./exif.js";

export const MAX_BYTES = 1_000_000;
const SAFE_BYTES = 900_000;
const SAMPLE_RATE = 48000;
const OPUS_FRAME = 960;           // 20 ms a 48 kHz
const OPUS_PRE_SKIP = 312;        // retardo del codificador libopus a 48 kHz
const START_QUALITY = 0.72;
const MIN_QUALITY = 0.45;
const QUALITY_STEP = 0.14;
const MAX_FIT_ATTEMPTS = 10;
const FPS_STEPS = [60, 48, 30, 24, 20, 15, 12, 10, 8, 6, 5, 4];
const SIDE_STEPS = [512, 448, 384, 320, 256, 192, 160];

/** Qué es el archivo: vídeo, GIF, imagen o sticker animado de WhatsApp. */
export async function detectKind(file) {
  if (file.type.startsWith("video/")) return "video";
  if (file.type === "image/gif") return "gif";
  if (file.type === "image/webp" || /\.webp$/i.test(file.name)) {
    const bytes = new Uint8Array(await file.arrayBuffer());
    return animationInfo(bytes) ? "sticker" : "image";
  }
  if (file.type.startsWith("image/")) return "image";
  throw new Error("Formato no admitido: elige un vídeo, GIF, imagen o sticker WebP");
}

// ---------------------------------------------------------------- fuentes de cuadros

async function videoSource(file) {
  const video = document.createElement("video");
  video.muted = true;
  video.playsInline = true;
  video.preload = "auto";
  video.src = URL.createObjectURL(file);
  await new Promise((ok, fail) => {
    video.onloadeddata = ok;
    video.onerror = () => fail(new Error("El navegador no puede leer este vídeo"));
  });
  return {
    width: video.videoWidth,
    height: video.videoHeight,
    duration: video.duration,
    async frameAt(t) {
      const target = Math.min(Math.max(0, t), Math.max(0, video.duration - 0.001));
      if (Math.abs(video.currentTime - target) > 0.0005) {
        await new Promise((ok) => { video.onseeked = ok; video.currentTime = target; });
      }
      return video;
    },
    close() { URL.revokeObjectURL(video.src); },
  };
}

async function animatedImageSource(file, type) {
  if (!("ImageDecoder" in window)) throw new Error("Este navegador no puede leer GIF animados (usa Chrome o Edge)");
  const decoder = new ImageDecoder({ data: await file.arrayBuffer(), type });
  await decoder.tracks.ready;
  const count = decoder.tracks.selectedTrack.frameCount;
  const frames = [];
  let t = 0;
  for (let i = 0; i < count; i++) {
    const { image } = await decoder.decode({ frameIndex: i });
    const bitmap = await createImageBitmap(image);
    const dur = (image.duration || 100_000) / 1e6; // µs → s; GIF sin duración: 100 ms
    image.close();
    frames.push({ start: t, bitmap });
    t += Math.max(0.02, dur);
  }
  decoder.close();
  const loop = t;
  return {
    width: frames[0].bitmap.width,
    height: frames[0].bitmap.height,
    duration: loop,
    async frameAt(time) {
      const local = ((time % loop) + loop) % loop; // si el clip es más largo que el GIF, se repite
      let pick = frames[0];
      for (const f of frames) { if (f.start <= local) pick = f; else break; }
      return pick.bitmap;
    },
    close() { frames.forEach((f) => f.bitmap.close()); },
  };
}

async function imageSource(file) {
  const bitmap = await createImageBitmap(file);
  return { width: bitmap.width, height: bitmap.height, duration: Infinity, frameAt: async () => bitmap, close: () => bitmap.close() };
}

export async function openSource(file, kind) {
  if (kind === "video") return videoSource(file);
  if (kind === "gif") return animatedImageSource(file, "image/gif");
  if (kind === "image") return imageSource(file);
  throw new Error("Un sticker importado no se recodifica");
}

// ---------------------------------------------------------------- cuadros

/** Rectángulo de destino: «square» recorta al cuadrado central, «fit» encaja con bordes transparentes. */
export function placement(w, h, side, mode) {
  const scale = mode === "fit" ? side / Math.max(w, h) : side / Math.min(w, h);
  const dw = w * scale, dh = h * scale;
  return [(side - dw) / 2, (side - dh) / 2, dw, dh];
}

async function encodeFrame(canvas, quality) {
  const blob = await new Promise((ok) => canvas.toBlob(ok, "image/webp", quality));
  if (!blob || blob.type !== "image/webp") throw new Error("El navegador no codifica WebP (usa Chrome o Edge)");
  return new Uint8Array(await blob.arrayBuffer());
}

async function buildFrames(source, { start, duration, side, fps, quality, mode, still }, onProgress) {
  const canvas = document.createElement("canvas");
  canvas.width = canvas.height = side;
  const ctx = canvas.getContext("2d");
  ctx.imageSmoothingQuality = "high";
  const [x, y, w, h] = placement(source.width, source.height, side, mode);
  const count = still ? 1 : Math.min(600, Math.max(1, Math.round(duration * fps)));
  // Hacia abajo: redondear cada cuadro hacia arriba podía pasar el total de 10 s.
  const frameMs = Math.floor(still ? Math.max(10, duration * 1000) : Math.max(10, (duration * 1000) / count));
  const frames = [];
  for (let i = 0; i < count; i++) {
    const image = await source.frameAt(start + i * (duration / count));
    ctx.clearRect(0, 0, side, side);
    ctx.drawImage(image, x, y, w, h);
    frames.push({ data: await encodeFrame(canvas, quality), durationMs: frameMs });
    onProgress?.(0.2 + 0.7 * ((i + 1) / count), `Cuadro ${i + 1} de ${count}`);
  }
  return frames;
}

// ---------------------------------------------------------------- audio

/** PCM mono a 48 kHz del tramo [start, start+duration] (decodeAudioData remuestrea al contexto). */
export async function decodeMono48k(file, start, duration) {
  const ctx = new OfflineAudioContext(1, 1, SAMPLE_RATE);
  let buffer;
  try {
    buffer = await ctx.decodeAudioData(await file.arrayBuffer());
  } catch {
    throw new Error("No encontré audio en el archivo: elige un audio aparte");
  }
  const from = Math.max(0, Math.round(start * SAMPLE_RATE));
  const to = Math.min(buffer.length, from + Math.round(duration * SAMPLE_RATE));
  if (to - from < OPUS_FRAME) throw new Error("El tramo de audio es demasiado corto");
  const pcm = new Float32Array(to - from);
  for (let c = 0; c < buffer.numberOfChannels; c++) {
    const data = buffer.getChannelData(c);
    for (let i = 0; i < pcm.length; i++) pcm[i] += data[from + i] / buffer.numberOfChannels;
  }
  return pcm;
}

async function encodeOpus(pcm, bitrate) {
  if (!("AudioEncoder" in window)) throw new Error("Este navegador no codifica Opus (usa Chrome o Edge)");
  const packets = [];
  let failure = null;
  const encoder = new AudioEncoder({
    output: (chunk) => { const b = new Uint8Array(chunk.byteLength); chunk.copyTo(b); packets.push(b); },
    error: (e) => { failure = e; },
  });
  encoder.configure({ codec: "opus", sampleRate: SAMPLE_RATE, numberOfChannels: 1, bitrate, opus: { frameDuration: 20000 } });
  for (let off = 0; off < pcm.length; off += OPUS_FRAME) {
    const data = new Float32Array(OPUS_FRAME);
    data.set(pcm.subarray(off, off + OPUS_FRAME));
    const audio = new AudioData({ format: "f32-planar", sampleRate: SAMPLE_RATE, numberOfFrames: OPUS_FRAME, numberOfChannels: 1, timestamp: Math.round((off * 1e6) / SAMPLE_RATE), data });
    encoder.encode(audio);
    audio.close();
  }
  await encoder.flush();
  encoder.close();
  if (failure) throw failure;
  return buildOpus(packets, OPUS_PRE_SKIP, pcm.length);
}

/** Mismo criterio que AudioPipeline.bitrateFor: lo que quepa en 0,9 MB, entre 12 y 32 kbps. */
export function bitrateFor(seconds) {
  return Math.min(32000, Math.max(12000, Math.floor((0.9 * MAX_BYTES * 8) / Math.max(1, seconds))));
}

export async function encodeAudio(file, start, duration) {
  const pcm = await decodeMono48k(file, start, duration);
  let bitrate = bitrateFor(duration);
  let ogg = await encodeOpus(pcm, bitrate);
  if (ogg.length > MAX_BYTES) { bitrate = Math.max(12000, bitrate / 2); ogg = await encodeOpus(pcm, bitrate); }
  if (ogg.length > MAX_BYTES) throw new Error("El audio pasa de 1 MB: recorta el tramo");
  return { ogg, bitrate, seconds: Math.max(1, Math.round(duration)) };
}

// ---------------------------------------------------------------- sticker

function nextFps(current, ratio) {
  const target = current * ratio * 0.95;
  const lower = FPS_STEPS.filter((f) => f < current);
  return lower.find((f) => f <= target) ?? lower.at(-1) ?? current;
}

/**
 * @param {{file: File, kind: string, audioFile?: File, start: number, duration: number, side: number,
 *          fps: number, mode: "square"|"fit", syncMs?: number, packName?: string, publisher?: string}} o
 */
/**
 * WhatsApp Web rechaza por dentro los stickers de más de 10 s (STICKER_MAX_ANIMATION_DURATION_MS):
 * el envío se cuelga y el mensaje parpadea en el chat. Igual que StickerEngine.MAX_ANIMATION_MS.
 */
export const MAX_ANIMATION_MS = 10_000;

export async function createSticker(o, onProgress = () => {}) {
  if (o.duration < 0.2) throw new Error("El clip es demasiado corto");
  if (o.duration * 1000 > MAX_ANIMATION_MS) throw new Error("WhatsApp solo admite stickers de hasta 10 s");
  const separateAudio = !!o.audioFile;
  if (!separateAudio && o.kind !== "video") throw new Error("Elige un audio para el sticker");

  onProgress(0.02, "Preparando audio…");
  // Imagen y sticker no tienen línea de tiempo propia: el tramo elegido es el del audio aparte.
  // Vídeo/GIF con audio aparte: el audio empieza desde 0 (igual que StickerEngine.kt).
  const audioTimeline = o.kind === "image" || o.kind === "sticker";
  const audioStart = Math.max(0, (!separateAudio || audioTimeline ? o.start : 0) + (o.syncMs || 0) / 1000);
  const audio = await encodeAudio(o.audioFile || o.file, audioStart, o.duration);
  onProgress(0.16, "Audio Opus listo");
  const exif = await buildExif({ packName: o.packName, publisher: o.publisher, soundSha: await sha256Base64(audio.ogg) });
  const base = { audio: audio.ogg, audioMime: "audio/ogg; codecs=opus", seconds: audio.seconds, bitrate: audio.bitrate };

  if (o.kind === "sticker") {
    const original = new Uint8Array(await o.file.arrayBuffer());
    const info = animationInfo(original);
    if (info.loopMs > MAX_ANIMATION_MS) throw new Error("Ese sticker dura más de 10 s: WhatsApp no lo enviaría");
    const webp = replaceExif(original, exif);
    if (webp.length > MAX_BYTES) throw new Error("El sticker pasa de 1 MB");
    onProgress(1, "Sticker listo");
    return { ...base, webp, side: info.width, frames: info.frames, fps: Math.max(1, Math.round((info.frames * 1000) / Math.max(1, info.loopMs))), animated: true };
  }

  const source = await openSource(o.file, o.kind);
  try {
    const still = o.kind === "image";
    let side = o.side, fps = o.fps, quality = START_QUALITY;
    const make = () => buildFrames(source, { start: o.start, duration: o.duration, side, fps, quality, mode: o.mode, still }, onProgress);
    let frames = await make();
    let webp = build(frames, side, exif);
    for (let attempt = 0; webp.length > SAFE_BYTES && attempt < MAX_FIT_ATTEMPTS; attempt++) {
      const ratio = SAFE_BYTES / webp.length;
      if (quality > MIN_QUALITY) { quality = Math.max(MIN_QUALITY, quality - QUALITY_STEP); onProgress(0.2, "Ajustando calidad…"); }
      else if (!still && frames.length > 2 && fps > FPS_STEPS.at(-1)) { fps = nextFps(fps, ratio); onProgress(0.2, `Bajando a ${fps} fps para no pasar de 1 MB…`); }
      else if (side > SIDE_STEPS.at(-1)) { side = SIDE_STEPS.find((s) => s < side); onProgress(0.2, `Reduciendo a ${side} px…`); }
      else break;
      frames = await make();
      webp = build(frames, side, exif);
    }
    if (webp.length > MAX_BYTES) throw new Error("El sticker pasa de 1 MB: recorta el clip o elige 256 px");
    onProgress(1, "Sticker listo");
    return { ...base, webp, side, fps, frames: frames.length, animated: frames.length > 1, quality };
  } finally {
    source.close();
  }
}
