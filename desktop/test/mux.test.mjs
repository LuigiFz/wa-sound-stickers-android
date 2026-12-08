// node --test desktop/test/*.test.mjs  (los WebP generados se validan también con Pillow si está instalado)
import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, writeFileSync, mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { execFileSync } from "node:child_process";
import { build, animationInfo, replaceExif, topChunks } from "../sound-stickers/lib/webp.js";
import { buildOpus, crc } from "../sound-stickers/lib/ogg.js";
import { buildExif, sha256Base64 } from "../sound-stickers/lib/exif.js";

const fixture = (name) => new Uint8Array(readFileSync(new URL(`./fixtures/${name}`, import.meta.url)));
const fourccs = (webp) => topChunks(webp).map(([f]) => f);

function pillowInfo(webp) {
  const dir = mkdtempSync(join(tmpdir(), "wss-"));
  const file = join(dir, "s.webp");
  writeFileSync(file, webp);
  try {
    const out = execFileSync("python", ["-I", "-c",
      "import sys,json;from PIL import Image;im=Image.open(sys.argv[1]);d=[];\n" +
      "for i in range(im.n_frames):\n im.seek(i);im.load();d.append(im.info.get('duration'))\n" +
      "print(json.dumps({'size':im.size,'frames':im.n_frames,'durations':d,'exif':bool(im.info.get('exif'))}))", file]);
    return JSON.parse(String(out));
  } catch {
    return null; // sin Python/Pillow: solo se validan los chunks
  }
}

test("EXIF de WhatsApp: cabecera TIFF, etiqueta 0x5741 y JSON con el hash del audio", async () => {
  const exif = await buildExif({ packName: " Mi pack ", publisher: "Yo", soundSha: "abc=" });
  const v = new DataView(exif.buffer);
  assert.deepEqual([...exif.slice(0, 4)], [0x4d, 0x4d, 0x00, 0x2a]);
  assert.equal(v.getUint16(10), 0x5741);
  const json = JSON.parse(new TextDecoder().decode(exif.slice(26)));
  assert.equal(v.getUint32(14), exif.length - 26);
  assert.equal(json["sticker-pack-name"], "Mi pack");
  assert.equal(json["sticker-pack-publisher"], "Yo");
  assert.equal(json["sound-sha256"], "abc=");
  assert.deepEqual(json.emojis, ["🔊"]);
  // Mismo nombre y autor → mismo pack.
  const again = JSON.parse(new TextDecoder().decode((await buildExif({ packName: "Mi pack", publisher: "Yo", soundSha: "x" })).slice(26)));
  assert.equal(again["sticker-pack-id"], json["sticker-pack-id"]);
});

test("WebP animado: VP8X+ANIM+ANMF…+EXIF, flags y duraciones", async () => {
  const exif = await buildExif({ soundSha: "s" });
  const frames = [
    { data: fixture("frame-lossy.webp"), durationMs: 100 },
    { data: fixture("frame-alpha.webp"), durationMs: 120 },
    { data: fixture("frame-lossless.webp"), durationMs: 80 },
  ];
  const webp = build(frames, 64, exif);
  assert.deepEqual(fourccs(webp), ["VP8X", "ANIM", "ANMF", "ANMF", "ANMF", "EXIF"]);
  assert.equal(new DataView(webp.buffer).getUint32(4, true), webp.length - 8);
  const vp8x = topChunks(webp)[0][1];
  assert.equal(vp8x[0], 0x02 | 0x08 | 0x10); // animación, EXIF y alfa (hay un cuadro con alfa)
  assert.deepEqual(animationInfo(webp), { width: 64, height: 64, frames: 3, loopMs: 300 });

  const pil = pillowInfo(webp);
  if (pil) {
    assert.deepEqual(pil.size, [64, 64]);
    assert.equal(pil.frames, 3);
    assert.deepEqual(pil.durations, [100, 120, 80]);
    assert.equal(pil.exif, true);
  }
});

test("replaceExif cambia el EXIF sin tocar los cuadros", async () => {
  const first = build([{ data: fixture("frame-lossy.webp"), durationMs: 50 }, { data: fixture("frame-alpha.webp"), durationMs: 50 }], 64, await buildExif({ soundSha: "a" }));
  const exif2 = await buildExif({ packName: "Otro", soundSha: "b" });
  const second = replaceExif(first, exif2);
  assert.deepEqual(fourccs(second), fourccs(first));
  const anmf = (w) => topChunks(w).filter(([f]) => f === "ANMF").map(([, d]) => [...d]);
  assert.deepEqual(anmf(second), anmf(first));
  assert.deepEqual([...topChunks(second).at(-1)[1]], [...exif2]);
  assert.equal(animationInfo(fixture("frame-lossy.webp")), null); // estático: no es sticker animado
});

test("CRC de Ogg igual al de un archivo de ffmpeg", () => {
  const ogg = fixture("tone.ogg");
  let o = 0, pages = 0;
  while (o < ogg.length) {
    const segs = ogg[o + 26];
    const size = 27 + segs + ogg.slice(o + 27, o + 27 + segs).reduce((n, s) => n + s, 0);
    const pageBytes = ogg.slice(o, o + size);
    const stored = new DataView(pageBytes.buffer).getUint32(22, true);
    pageBytes.fill(0, 22, 26);
    assert.equal(crc(pageBytes), stored);
    o += size; pages++;
  }
  assert.ok(pages >= 3);
});

test("Ogg/Opus: OpusHead, OpusTags, granule final y flag de fin", () => {
  const packets = Array.from({ length: 300 }, (_, i) => new Uint8Array(40 + (i % 7)).fill(i & 0xff));
  const total = 300 * 960 - 500;
  const ogg = buildOpus(packets, 312, total, 1234);
  const pages = [];
  let o = 0;
  while (o < ogg.length) {
    assert.equal(String.fromCharCode(...ogg.slice(o, o + 4)), "OggS");
    const segs = ogg[o + 26];
    const size = 27 + segs + ogg.slice(o + 27, o + 27 + segs).reduce((n, s) => n + s, 0);
    const v = new DataView(ogg.buffer, o, size);
    pages.push({ type: ogg[o + 5], granule: Number(v.getBigUint64(6, true)), seq: v.getUint32(18, true), body: ogg.slice(o + 27 + segs, o + size) });
    o += size;
  }
  assert.equal(String.fromCharCode(...pages[0].body.slice(0, 8)), "OpusHead");
  assert.equal(new DataView(pages[0].body.buffer).getUint16(10, true), 312);
  assert.equal(String.fromCharCode(...pages[1].body.slice(0, 8)), "OpusTags");
  assert.equal(pages[0].type, 0x02);
  assert.equal(pages.at(-1).type, 0x04);
  assert.equal(pages.at(-1).granule, 312 + total);
  pages.forEach((p, i) => assert.equal(p.seq, i));
});

test("la extensión usa el mismo sender.js que la app Android", () => {
  const app = readFileSync(new URL("../../app/src/main/assets/sender/sender.js", import.meta.url), "utf8");
  const ext = readFileSync(new URL("../sound-stickers/sender.js", import.meta.url), "utf8");
  assert.equal(ext, app, "ejecuta node desktop/build.mjs para copiarlo");
});

test("sha256Base64 coincide con el de Node", async () => {
  const data = new TextEncoder().encode("hola");
  const { createHash } = await import("node:crypto");
  assert.equal(await sha256Base64(data), createHash("sha256").update(data).digest("base64"));
});
