// Muxer Ogg/Opus mínimo (RFC 3533 + RFC 7845), port de OggMuxer.kt de la app Android.

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let r = i << 24;
    for (let k = 0; k < 8; k++) r = r & 0x80000000 ? (r << 1) ^ 0x04c11db7 : r << 1;
    t[i] = r >>> 0;
  }
  return t;
})();

export function crc(bytes) {
  let c = 0;
  for (const b of bytes) c = ((c << 8) ^ CRC_TABLE[((c >>> 24) ^ b) & 0xff]) >>> 0;
  return c;
}

function page(headerType, granule, serial, sequence, packets) {
  const segments = [];
  for (const p of packets) {
    let remaining = p.length;
    while (remaining >= 255) { segments.push(255); remaining -= 255; }
    segments.push(remaining);
  }
  if (segments.length > 255) throw new Error("Demasiados segmentos en una página Ogg");
  const headerSize = 27 + segments.length;
  const out = new Uint8Array(headerSize + packets.reduce((n, p) => n + p.length, 0));
  const view = new DataView(out.buffer);
  out.set([0x4f, 0x67, 0x67, 0x53, 0, headerType], 0); // «OggS», versión 0
  view.setBigUint64(6, BigInt(granule), true);
  view.setUint32(14, serial, true);
  view.setUint32(18, sequence, true);
  out[26] = segments.length;
  out.set(segments, 27);
  let o = headerSize;
  for (const p of packets) { out.set(p, o); o += p.length; }
  view.setUint32(22, crc(out), true); // CRC con el propio campo a cero
  return out;
}

const segmentsFor = (packet) => Math.floor(packet.length / 255) + 1;

/**
 * @param {Uint8Array[]} packets paquetes Opus de 20 ms (960 muestras a 48 kHz), mono
 * @param {number} preSkip muestras a descartar al principio (OpusHead)
 * @param {number} totalSamples muestras de audio real (sin preSkip)
 */
export function buildOpus(packets, preSkip, totalSamples, serial = (Math.random() * 0xffffffff) >>> 0) {
  if (!packets.length) throw new Error("No hay paquetes Opus");
  const head = new Uint8Array(19);
  head.set(Array.from("OpusHead", (c) => c.charCodeAt(0)), 0);
  head[8] = 1; // versión
  head[9] = 1; // canales
  new DataView(head.buffer).setUint16(10, preSkip, true);
  new DataView(head.buffer).setUint32(12, 48000, true);

  const vendor = Array.from("WA Sound Stickers", (c) => c.charCodeAt(0));
  const tags = new Uint8Array(8 + 4 + vendor.length + 4);
  tags.set(Array.from("OpusTags", (c) => c.charCodeAt(0)), 0);
  new DataView(tags.buffer).setUint32(8, vendor.length, true);
  tags.set(vendor, 12);

  const pages = [page(0x02, 0, serial, 0, [head]), page(0x00, 0, serial, 1, [tags])];
  const finalGranule = preSkip + totalSamples;
  let sequence = 2, index = 0, cursor = 0;
  while (index < packets.length) {
    const group = [];
    let count = 0;
    while (index < packets.length) {
      const need = segmentsFor(packets[index]);
      if (group.length && count + need > 255) break;
      group.push(packets[index++]);
      count += need;
    }
    cursor += group.length * 960;
    const last = index >= packets.length;
    const granule = last ? finalGranule : Math.min(finalGranule, preSkip + cursor);
    pages.push(page(last ? 0x04 : 0x00, granule, serial, sequence++, group));
  }
  const out = new Uint8Array(pages.reduce((n, p) => n + p.length, 0));
  let o = 0;
  for (const p of pages) { out.set(p, o); o += p.length; }
  return out;
}
