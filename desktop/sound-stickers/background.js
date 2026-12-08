// Service worker: abre el creador y entrega el sticker a la pestaña de WhatsApp Web.
const WA_URL = "https://web.whatsapp.com/";

chrome.action.onClicked.addListener(() => {
  chrome.tabs.create({ url: chrome.runtime.getURL("creator.html") });
});

async function whatsappTab() {
  const [tab] = await chrome.tabs.query({ url: WA_URL + "*" });
  if (tab) return tab;
  // Al frente: si no hay sesión iniciada, el usuario tiene que ver el QR para vincular.
  const created = await chrome.tabs.create({ url: WA_URL, active: true });
  await new Promise((resolve) => {
    const listener = (id, info) => {
      if (id === created.id && info.status === "complete") { chrome.tabs.onUpdated.removeListener(listener); resolve(); }
    };
    chrome.tabs.onUpdated.addListener(listener);
  });
  return created;
}

// Se ejecuta en el mundo principal de WhatsApp Web: deja el sticker donde lo espera sender.js
// y un puente de avisos que bridge.js reenvía al creador.
function stage(webp, audio, cfg) {
  window.__WSS = { webpChunks: [webp], audioChunks: [audio], cfg };
  window.WssBridge = { post: (json) => window.postMessage({ __wssReport: json }, location.origin) };
}

async function send({ webp, audio, cfg }) {
  const tab = await whatsappTab();
  const target = { tabId: tab.id };
  await chrome.scripting.executeScript({ target, world: "MAIN", func: stage, args: [webp, audio, cfg] });
  await chrome.scripting.executeScript({ target, world: "MAIN", files: ["sender.js"] });
  return { tabId: tab.id };
}

chrome.runtime.onMessage.addListener((message, sender, reply) => {
  // Solo el creador de la propia extensión puede pedir un envío.
  if (message?.type !== "wss-send" || sender.id !== chrome.runtime.id || !sender.url?.startsWith(chrome.runtime.getURL(""))) return false;
  send(message).then(
    (result) => reply({ ok: true, ...result }),
    (error) => reply({ ok: false, error: String(error?.message || error) })
  );
  return true; // respuesta asíncrona
});
