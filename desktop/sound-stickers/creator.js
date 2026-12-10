// Interfaz del creador: elegir archivo, ajustar, crear y enviar con WhatsApp Web.
import { detectKind, createSticker, MAX_ANIMATION_MS } from "./lib/engine.js";

const $ = (id) => document.getElementById(id);
const radio = (name) => document.querySelector(`input[name="${name}"]:checked`).value;
const fmt = (s) => `${s.toFixed(1).replace(".", ",")} s`;
// Tramo máximo: el límite de WhatsApp para stickers animados.
const MAX_CLIP = MAX_ANIMATION_MS / 1000;

const state = { file: null, kind: null, audioFile: null, mediaDuration: 0, result: null, urls: [] };

function setStatus(el, text, type = "") {
  el.textContent = text;
  el.className = `status ${type}`;
}

function toBase64(bytes) {
  let text = "";
  for (let i = 0; i < bytes.length; i += 0x8000) text += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(text);
}

function objectUrl(blob) {
  const url = URL.createObjectURL(blob);
  state.urls.push(url);
  return url;
}

function mediaDuration(el) {
  return new Promise((ok) => {
    if (el.readyState >= 1) return ok(el.duration);
    el.onloadedmetadata = () => ok(el.duration);
    el.onerror = () => ok(0);
  });
}

function syncRanges() {
  const start = $("start"), dur = $("duration");
  const total = Number.isFinite(state.mediaDuration) && state.mediaDuration > 0 ? state.mediaDuration : MAX_CLIP;
  start.max = Math.max(0, total - 0.5).toFixed(1);
  if (+start.value > +start.max) start.value = start.max;
  dur.max = Math.min(MAX_CLIP, Math.max(0.5, total - +start.value)).toFixed(1);
  if (+dur.value > +dur.max) dur.value = dur.max;
  $("startOut").value = fmt(+start.value);
  $("durOut").value = fmt(+dur.value);
  $("syncOut").value = `${$("sync").value} ms`;
}

/** La línea de tiempo es la del vídeo/GIF, o la del audio aparte en imagen y sticker. */
async function refreshTimeline() {
  const timelineFromAudio = state.kind === "image" || state.kind === "sticker";
  let duration = MAX_CLIP;
  if (timelineFromAudio && state.audioFile) {
    const probe = new Audio(objectUrl(state.audioFile));
    duration = await mediaDuration(probe);
  } else if (state.kind === "video") {
    duration = await mediaDuration($("preview").querySelector("video"));
  } else if (state.kind === "gif") {
    duration = 10;
  }
  state.mediaDuration = duration;
  if (+$("duration").value > duration) $("duration").value = Math.min(3, duration).toFixed(1);
  syncRanges();
}

async function loadFile(file) {
  if (!file) return;
  try {
    const kind = await detectKind(file);
    state.file = file;
    state.kind = kind;
    document.body.classList.add("has-file");
    $("dropTitle").textContent = file.name;
    const preview = $("preview");
    preview.replaceChildren();
    const media = document.createElement(kind === "video" ? "video" : "img");
    media.src = objectUrl(file);
    if (kind === "video") { media.controls = true; media.muted = false; media.preload = "metadata"; }
    else media.alt = "Vista previa";
    preview.append(media);
    // Un sticker importado se usa tal cual: no hay encuadre, tamaño ni fps que elegir.
    $("formatRow").hidden = kind === "sticker";
    $("audioName").textContent = state.audioFile ? state.audioFile.name : (kind === "video" ? "Audio del propio vídeo" : "Elige un audio para el sticker");
    $("editor").hidden = false;
    setStatus($("createStatus"), "");
    await refreshTimeline();
  } catch (error) {
    setStatus($("createStatus"), error.message, "error");
  }
}

function showResult(result) {
  state.result = result;
  const webpUrl = objectUrl(new Blob([result.webp], { type: "image/webp" }));
  const audioUrl = objectUrl(new Blob([result.audio], { type: "audio/ogg" }));
  const img = document.createElement("img");
  img.alt = "Vista previa del sticker";
  img.src = webpUrl;
  $("stickerStage").replaceChildren(img);
  $("stickerAudio").src = audioUrl;
  $("dlWebp").href = webpUrl;
  $("dlAudio").href = audioUrl;
  $("info").textContent = `${result.side}×${result.side} px · ${result.fps} fps · ${result.frames} cuadros · ` +
    `WebP ${Math.round(result.webp.length / 1024)} KB · Opus ${Math.round(result.audio.length / 1024)} KB · ${Math.round(result.bitrate / 1000)} kbps`;
  $("result").hidden = false;
  setStatus($("sendStatus"), "");
  $("result").scrollIntoView({ behavior: "smooth", block: "nearest" });
}

async function create() {
  const button = $("create");
  button.disabled = true;
  $("progress").hidden = false;
  try {
    const result = await createSticker({
      file: state.file, kind: state.kind, audioFile: state.audioFile,
      start: +$("start").value, duration: +$("duration").value,
      side: +radio("side"), fps: +radio("fps"), mode: radio("mode"), syncMs: +$("sync").value,
      packName: $("pack").value || "Sound Stickers", publisher: $("author").value,
    }, (p, label) => { $("bar").style.width = `${Math.round(p * 100)}%`; setStatus($("createStatus"), label); });
    setStatus($("createStatus"), "Sticker listo", "ok");
    showResult(result);
  } catch (error) {
    setStatus($("createStatus"), error.message || String(error), "error");
  } finally {
    button.disabled = false;
    $("progress").hidden = true;
  }
}

async function send() {
  const r = state.result;
  if (!r) return;
  const dest = radio("dest");
  const grupo = $("group").value.trim();
  if (dest === "grupo" && !grupo) return setStatus($("sendStatus"), "Escribe el nombre del grupo", "error");
  if (!globalThis.chrome?.runtime?.id) return setStatus($("sendStatus"), "Abre esta página desde la extensión Sound Stickers para enviar", "error");
  $("send").disabled = true;
  setStatus($("sendStatus"), "Pasando el sticker a WhatsApp Web…");
  const reply = await chrome.runtime.sendMessage({
    type: "wss-send",
    webp: toBase64(r.webp),
    audio: toBase64(r.audio),
    cfg: { destino: dest, grupo, audioMime: r.audioMime, seconds: r.seconds, side: r.side, animated: r.animated, forward: false },
  }).catch((e) => ({ ok: false, error: e.message }));
  if (!reply?.ok) {
    $("send").disabled = false;
    setStatus($("sendStatus"), reply?.error || "No se pudo abrir WhatsApp Web", "error");
  }
}

// Avisos de sender.js desde la pestaña de WhatsApp Web (vía bridge.js).
globalThis.chrome?.runtime?.onMessage?.addListener((message) => {
  if (message?.type !== "wss-report") return;
  const done = message.level === "done" || message.level === "ok";
  const failed = message.level === "error";
  setStatus($("sendStatus"), failed ? `Error: ${message.msg}` : message.msg, failed ? "error" : done ? "ok" : "");
  if (message.level === "done" || failed) $("send").disabled = false;
});

// ---------------------------------------------------------------- eventos
$("file").addEventListener("change", (e) => loadFile(e.target.files[0]));
const drop = $("drop");
["dragenter", "dragover"].forEach((t) => drop.addEventListener(t, (e) => { e.preventDefault(); drop.classList.add("over"); }));
["dragleave", "drop"].forEach((t) => drop.addEventListener(t, (e) => { e.preventDefault(); drop.classList.remove("over"); }));
drop.addEventListener("drop", (e) => loadFile(e.dataTransfer.files[0]));

$("audioFile").addEventListener("change", async (e) => {
  state.audioFile = e.target.files[0] || null;
  $("audioName").textContent = state.audioFile ? state.audioFile.name : "Audio del propio vídeo";
  $("audioClear").hidden = !state.audioFile;
  await refreshTimeline();
});
$("audioClear").addEventListener("click", async () => {
  state.audioFile = null;
  $("audioFile").value = "";
  $("audioClear").hidden = true;
  $("audioName").textContent = state.kind === "video" ? "Audio del propio vídeo" : "Elige un audio para el sticker";
  await refreshTimeline();
});

["start", "duration", "sync"].forEach((id) => $(id).addEventListener("input", syncRanges));
$("start").addEventListener("input", () => {
  const video = $("preview").querySelector("video");
  if (video && (state.kind === "video")) video.currentTime = +$("start").value;
});
document.querySelectorAll('input[name="dest"]').forEach((el) => el.addEventListener("change", () => { $("groupField").hidden = radio("dest") !== "grupo"; }));
$("create").addEventListener("click", create);
$("send").addEventListener("click", send);
