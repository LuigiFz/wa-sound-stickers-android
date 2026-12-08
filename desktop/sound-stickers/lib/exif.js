// EXIF de sticker de WhatsApp (JSON en la etiqueta 0x5741), igual que buildExif de StickerEngine.kt.

const toBase64 = (bytes) => btoa(String.fromCharCode(...bytes));

/** SHA-256 en base64, como «sound-sha256» y el filehash que valida WhatsApp. */
export async function sha256Base64(bytes) {
  return toBase64(new Uint8Array(await crypto.subtle.digest("SHA-256", bytes)));
}

/** Id de pack estable para el mismo nombre y autor (y aleatorio si no hay ninguno). */
export async function packId(name, author) {
  if (!name && !author) return crypto.randomUUID();
  const seed = new TextEncoder().encode(`stickers-con-sonido|${name}|${author}`);
  const h = new Uint8Array(await crypto.subtle.digest("SHA-256", seed)).slice(0, 16);
  h[6] = (h[6] & 0x0f) | 0x50; // formato UUID v5 (con SHA-256 en vez de SHA-1)
  h[8] = (h[8] & 0x3f) | 0x80;
  const x = Array.from(h, (b) => b.toString(16).padStart(2, "0")).join("");
  return `${x.slice(0, 8)}-${x.slice(8, 12)}-${x.slice(12, 16)}-${x.slice(16, 20)}-${x.slice(20)}`;
}

/**
 * @param {{packName?: string, publisher?: string, soundSha: string}} meta
 * @returns {Promise<Uint8Array>}
 */
export async function buildExif({ packName = "", publisher = "", soundSha }) {
  const name = packName.trim().slice(0, 128);
  const author = publisher.trim().slice(0, 128);
  const meta = { "sticker-pack-id": await packId(name, author) };
  if (name) meta["sticker-pack-name"] = name;
  if (author) meta["sticker-pack-publisher"] = author;
  meta.emojis = ["🔊"];
  meta["sound-sha256"] = soundSha;

  const json = new TextEncoder().encode(JSON.stringify(meta));
  const out = new Uint8Array(26 + json.length);
  const v = new DataView(out.buffer);
  out.set([0x4d, 0x4d, 0x00, 0x2a], 0); // TIFF big-endian
  v.setUint32(4, 8);
  v.setUint16(8, 1);          // una entrada
  v.setUint16(10, 0x5741);    // etiqueta de WhatsApp
  v.setUint16(12, 7);         // UNDEFINED
  v.setUint32(14, json.length);
  v.setUint32(18, 26);        // offset de los datos
  v.setUint32(22, 0);
  out.set(json, 26);
  return out;
}
