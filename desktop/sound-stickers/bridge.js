// Content script en WhatsApp Web (mundo aislado): pasa los avisos de sender.js al creador.
window.addEventListener("message", (event) => {
  if (event.source !== window || event.origin !== location.origin) return;
  const json = event.data && event.data.__wssReport;
  if (typeof json !== "string") return;
  let report;
  try { report = JSON.parse(json); } catch { return; }
  chrome.runtime.sendMessage({ type: "wss-report", level: String(report.level || ""), msg: String(report.msg || "") }).catch(() => {});
});
