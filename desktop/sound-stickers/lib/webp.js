// Muxer WebP animado (RIFF/VP8X/ANIM/ANMF/EXIF), port de WebpMuxer.kt de la app Android.
// Recibe cuadros WebP estáticos ya codificados (canvas.toBlob) y los envuelve en un WebP animado.

const ascii = (s) => Uint8Array.from(s, (c) => c.charCodeAt(0));
const str = (b, o) => String.fromCharCode(b[o], b[o + 1], b[o + 2], b[o + 3]);
const le32 = (b, o) => (b[o] | (b[o + 1] << 8) | (b[o + 2] << 16) | (b[o + 3] << 24)) >>> 0;
const u24At = (b, o) => b[o] | (b[o + 1] << 8) | (b[o + 2] << 16);

function u24(value) {
  return new Uint8Array([value & 0xff, (value >> 8) & 0xff, (value >> 16) & 0xff]);
}

function concat(parts) {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let o = 0;
  for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
}

function chunk(fourcc, data) {
  const pad = data.length % 2;
  const out = new Uint8Array(8 + data.length + pad);
  out.set(ascii(fourcc), 0);
  new DataView(out.buffer).setUint32(4, data.length, true);
  out.set(data, 8);
  return out;
}

/** Chunks de primer nivel de un RIFF/WEBP, o null si no es un WebP válido. */
export function topChunks(webp) {
  if (webp.length < 12 || str(webp, 0) !== "RIFF" || str(webp, 8) !== "WEBP") return null;
  const chunks = [];
  let o = 12;
  while (o + 8 <= webp.length) {
    const fourcc = str(webp, o);
    const size = le32(webp, o + 4);
    if (o + 8 + size > webp.length) return null;
    chunks.push([fourcc, webp.subarray(o + 8, o + 8 + size)]);
    o += 8 + size + (size & 1);
  }
  return chunks;
}

function frameChunks(webp) {
  return (topChunks(webp) || []).filter(([f]) => f === "VP8 " || f === "VP8L" || f === "ALPH");
}

function riff(body) {
  const head = new Uint8Array(8);
  head.set(ascii("RIFF"), 0);
  new DataView(head.buffer).setUint32(4, body.length, true);
  return concat([head, body]);
}

/**
 * @param {{data: Uint8Array, durationMs: number}[]} frames cuadros WebP estáticos de side×side
 * @param {number} side lado del lienzo cuadrado
 * @param {Uint8Array} exif bloque EXIF de WhatsApp
 */
export function build(frames, side, exif) {
  if (!frames.length) throw new Error("No hay cuadros para el sticker");
  const parsed = frames.map((f) => {
    const parts = frameChunks(f.data);
    if (!parts.length) throw new Error("Cuadro WebP inválido");
    return { parts, durationMs: f.durationMs };
  });
  const hasAlpha = parsed.some((f) => f.parts.some(([c]) => c === "ALPH" || c === "VP8L"));

  const vp8x = new Uint8Array(10);
  vp8x[0] = 0x02 | 0x08 | (hasAlpha ? 0x10 : 0); // animación + EXIF (+ alfa)
  vp8x.set(u24(side - 1), 4);
  vp8x.set(u24(side - 1), 7);

  const body = [ascii("WEBP"), chunk("VP8X", vp8x), chunk("ANIM", new Uint8Array(6))]; // fondo transparente, bucle infinito
  for (const f of parsed) {
    const header = new Uint8Array(16);
    header.set(u24(side - 1), 6);
    header.set(u24(side - 1), 9);
    header.set(u24(Math.min(0xffffff, Math.max(1, Math.round(f.durationMs)))), 12);
    header[15] = 0x02; // disponer al fondo, sin mezcla
    body.push(chunk("ANMF", concat([header, ...f.parts.map(([c, d]) => chunk(c, d))])));
  }
  body.push(chunk("EXIF", exif));
  return riff(concat(body));
}

/** Lienzo, cuadros y duración de una vuelta de un WebP animado; null si es estático o no es WebP. */
export function animationInfo(webp) {
  const chunks = topChunks(webp);
  if (!chunks) return null;
  const vp8x = chunks.find(([f, d]) => f === "VP8X" && d.length >= 10);
  const frames = chunks.filter(([f, d]) => f === "ANMF" && d.length >= 16);
  if (!vp8x || !frames.length) return null;
  return {
    width: u24At(vp8x[1], 4) + 1,
    height: u24At(vp8x[1], 7) + 1,
    frames: frames.length,
    loopMs: frames.reduce((n, [, d]) => n + u24At(d, 12), 0),
  };
}

/** Mismo WebP con otro EXIF: los cuadros se copian tal cual (sin recodificar). */
export function replaceExif(webp, exif) {
  const chunks = topChunks(webp);
  if (!chunks) throw new Error("No es un WebP válido");
  if (chunks[0]?.[0] !== "VP8X") throw new Error("WebP sin cabecera extendida");
  const body = [ascii("WEBP")];
  const xmp = chunks.filter(([f]) => f === "XMP ");
  for (const [f, d] of chunks) {
    if (f === "VP8X") { const v = d.slice(); v[0] |= 0x08; body.push(chunk(f, v)); }
    else if (f !== "EXIF" && f !== "XMP ") body.push(chunk(f, d));
  }
  body.push(chunk("EXIF", exif), ...xmp.map(([f, d]) => chunk(f, d)));
  return riff(concat(body));
}
