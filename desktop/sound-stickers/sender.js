// Enviador limpio para WhatsApp Web. Se inyecta en el mundo principal de la página.
// No depende de la extensión original: usa los módulos internos de WhatsApp Web.
(function () {
  "use strict";

  var S = window.__WSS || {};
  var CFG = S.cfg || {};

  function report(level, message, data) {
    try {
      if (window.WssBridge && window.WssBridge.post) {
        window.WssBridge.post(JSON.stringify({
          level: level,
          msg: String(message == null ? "" : message),
          data: data == null ? null : data
        }));
      }
    } catch (e) { /* sin puente */ }
    try { console.log("[WSS]", level, message, data || ""); } catch (e) { }
  }

  function base64ToBytes(base64) {
    var binary = atob(base64);
    var bytes = new Uint8Array(binary.length);
    for (var i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i);
    return bytes;
  }

  function sleep(ms) {
    return new Promise(function (resolve) { setTimeout(resolve, ms); });
  }

  /** Si WhatsApp no contesta, error claro en vez de esperar para siempre (la app corta a los 90 s). */
  function withTimeout(promise, ms, label) {
    return Promise.race([
      promise,
      new Promise(function (_, reject) {
        setTimeout(function () { reject(new Error("WhatsApp no respondió al " + label)); }, ms);
      })
    ]);
  }

  async function waitFor(check, timeoutMs, label) {
    var start = Date.now();
    while (Date.now() - start < timeoutMs) {
      try {
        var value = check();
        if (value) return value;
      } catch (e) { /* seguimos esperando */ }
      await sleep(500);
    }
    throw new Error("Tiempo agotado esperando " + label);
  }

  function ns(name) {
    if (typeof window.importNamespace === "function") {
      try {
        var imported = window.importNamespace(name);
        if (imported) return imported;
      } catch (e) { /* probar require */ }
    }
    if (typeof window.require !== "function") {
      throw new Error("WhatsApp Web todavía no está listo");
    }
    return window.require(name);
  }

  function def(name) {
    var module = ns(name);
    return module && module["default"] !== undefined ? module["default"] : module;
  }

  function loadLazy(name, timeoutMs) {
    try { return Promise.resolve(ns(name)); } catch (e) { /* diferido */ }
    if (typeof window.requireLazy !== "function") {
      return Promise.reject(new Error("No se pudo cargar " + name));
    }
    return new Promise(function (resolve, reject) {
      var timer = setTimeout(function () {
        reject(new Error("Tiempo agotado cargando " + name));
      }, timeoutMs || 15000);
      window.requireLazy([name], function () {
        clearTimeout(timer);
        try { resolve(ns(name)); } catch (err) { reject(err); }
      });
    });
  }

  var SOUND_PROPS = [
    "sound_stickers_consumption_enabled",
    "sound_stickers_creation_enabled",
    "sound_stickers_audio_playing_enabled"
  ];

  function enableSoundStickers() {
    var ok = false;
    try {
      var AB = ns("WAWebABProps");
      if (AB && !AB.__wssPatched) {
        var original = AB.getABPropConfigValue;
        var patched = function (name) {
          if (SOUND_PROPS.indexOf(name) !== -1) return true;
          return original.apply(this, arguments);
        };
        patched.__wss = true;
        AB.getABPropConfigValue = patched;
        AB.__wssPatched = true;
      }
      ok = true;
    } catch (e) {
      report("warn", "AB props no disponibles: " + e.message);
    }
    try {
      var gating = ns("WAWebSoundStickerGating");
      if (gating) {
        try { if (gating.isSoundStickerConsumptionEnabled() !== true) gating.isSoundStickerConsumptionEnabled = function () { return true; }; } catch (e1) { }
        try { if (gating.isSoundStickerCreationEnabled() !== true) gating.isSoundStickerCreationEnabled = function () { return true; }; } catch (e2) { }
        try { if (gating.isSoundStickerPlaybackEnabled() !== true) gating.isSoundStickerPlaybackEnabled = function () { return true; }; } catch (e3) { }
        ok = true;
      }
    } catch (e) {
      report("warn", "Gating no disponible: " + e.message);
    }
    return ok;
  }

  function toBase64(value) {
    if (value == null) return value;
    if (typeof value === "string") return value;
    var bytes;
    if (value instanceof ArrayBuffer) bytes = new Uint8Array(value);
    else if (ArrayBuffer.isView(value)) bytes = new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
    else if (value.buffer) bytes = new Uint8Array(value.buffer);
    else return value;
    var text = "";
    for (var i = 0; i < bytes.length; i++) text += String.fromCharCode(bytes[i]);
    return window.btoa(text);
  }

  async function sha256Base64(bytes) {
    var digest = await crypto.subtle.digest("SHA-256", bytes);
    return toBase64(new Uint8Array(digest));
  }

  async function resolveChat(mode) {
    var collection = ns("WAWebChatCollection").ChatCollection;
    if (mode === "grupo") {
      var wanted = String(CFG.grupo || "").trim().toLowerCase();
      if (!wanted) throw new Error("Escribe el nombre del grupo");
      var chats = [];
      try {
        chats = collection.getModelsArray();
      } catch (e) {
        chats = Object.keys(collection._models || {}).map(function (k) { return collection._models[k]; });
      }
      function titleOf(chat) {
        return String(
          chat.name ||
          chat.formattedTitle ||
          (chat.contact && (chat.contact.name || chat.contact.pushname)) ||
          ""
        ).trim();
      }
      var exact = null;
      var partial = null;
      for (var i = 0; i < chats.length; i++) {
        var chat = chats[i];
        var title = titleOf(chat).toLowerCase();
        if (!title) continue;
        if (title === wanted) { exact = chat; break; }
        if (!partial && title.indexOf(wanted) !== -1) partial = chat;
      }
      var target = exact || partial;
      if (!target) throw new Error("No encontré el grupo «" + CFG.grupo + "»");
      report("info", "Grupo encontrado: " + titleOf(target));
      return target;
    }
    if (mode === "abierto") {
      var active = collection.getActive();
      if (!active) throw new Error("Abre un chat en WhatsApp Web antes de enviar");
      return active;
    }
    var me = ns("WAWebUserPrefsMeUser");
    var getters = ["getMaybeMePnUser", "getMeUserOrThrow", "getMaybeMeLidUser"];
    var wid = null;
    for (var i = 0; i < getters.length; i++) {
      try {
        var candidate = me[getters[i]] && me[getters[i]]();
        if (!candidate) continue;
        wid = wid || candidate;
        var chat = collection.get(candidate) || collection.get(String(candidate._serialized || candidate));
        if (chat) return chat;
      } catch (e) { /* siguiente */ }
    }
    if (!wid) throw new Error("No se pudo obtener tu propio número");
    var result = await ns("WAWebFindChatAction").findOrCreateLatestChat(wid, "forwardSelectedModals");
    return result && (result.chat || result);
  }

  var noopQpl = new Proxy({}, { get: function () { return function () { return undefined; }; } });

  async function uploadAudio(audioBlob, chat, audioBytes) {
    var mediaTypes = ns("WAWebMmsMediaTypes").MEDIA_TYPES;
    var uploadOrigin = 1;
    try { uploadOrigin = def("WAWebMediaGetUploadOriginForChat")(chat); } catch (e) { }

    var params = {
      blob: audioBlob,
      type: mediaTypes.AUDIO,
      signal: new AbortController().signal,
      uploadQpl: noopQpl,
      uploadOrigin: uploadOrigin,
      fileOrigin: undefined,
      userUploadAttemptCount: 0,
      forwardedFromWeb: false,
      isViewOnce: false,
      isHdPhoto: false
    };

    var response;
    try {
      var metrics = def("WAWebCreateMediaUploadMetrics")(params);
      response = await withTimeout(def("WAWebUploadManagerMainThread").encryptAndUpload(params, metrics), 40000, "subir el audio");
    } catch (e) {
      report("warn", "Subida principal falló, probando alternativa: " + e.message);
      response = await withTimeout(def("WAWebUploadManager").encryptAndUpload(params), 25000, "subir el audio");
    }

    var filehash = await sha256Base64(audioBytes);
    var stickerAudio = {
      deprecatedMms3Url: response.url || undefined,
      directPath: response.directPath,
      mediaKey: toBase64(response.mediaKey),
      mediaKeyTimestamp: response.mediaKeyTimestamp,
      filehash: filehash,
      encFilehash: toBase64(response.encFilehash),
      size: audioBytes.length,
      mimetype: CFG.audioMime || "audio/ogg; codecs=opus",
      duration: CFG.seconds
    };

    var complete = null;
    try {
      complete = ns("WAWebSoundStickerUtils").isCompleteStickerAudio(stickerAudio);
    } catch (e) {
      complete = "error: " + e.message;
    }
    report(complete === true ? "info" : "warn", "Audio validado: " + complete);
    if (complete !== true) {
      throw new Error("WhatsApp rechazó el audio (isCompleteStickerAudio=" + complete + ")");
    }
    return stickerAudio;
  }

  async function sendSticker(chat, webpBlob, stickerAudio) {
    var Opaque = def("WAWebMediaOpaqueData");
    var opaque = await Opaque.createFromData(webpBlob, "image/webp");
    var data = {
      type: "sticker",
      mediaBlob: opaque,
      mimetype: "image/webp",
      size: webpBlob.size,
      fullWidth: CFG.side || 512,
      fullHeight: CFG.side || 512,
      isAnimated: CFG.animated !== false,
      emojis: stickerAudio ? ["🔊"] : []
    };
    var MediaPrep = def("WAWebMediaPrep");
    var prepared = new MediaPrep("sticker", Promise.resolve(data));
    var result = await withTimeout(prepared.sendToChat({
      chat: chat,
      options: stickerAudio ? { stickerAudio: stickerAudio } : {}
    }), 40000, "enviar el sticker");
    var OK = ns("WAWebSendMsgResultAction").SendMsgResult.OK;
    if (!result || result.messageSendResult !== OK) {
      throw new Error("WhatsApp no pudo enviar el sticker (" + (result && result.messageSendResult) + ")");
    }
    return result.msg;
  }

  /**
   * Si el envío falla, WhatsApp deja el sticker «preparando» para siempre y parpadea en el chat.
   * Se quita solo para ti: únicamente stickers tuyos sin enviar, de este tamaño y de este intento.
   */
  async function removeStuckSticker(chat, size, sinceSec) {
    try {
      var stuck = chat.msgs.getModelsArray().filter(function (m) {
        return m.type === "sticker" && m.id && m.id.fromMe && m.ack <= 0 && m.size === size && m.t >= sinceSec;
      });
      if (!stuck.length) return;
      await ns("WAWebChatSendDeleteMsgsBridge").sendDeleteMsgs(stuck, false, chat.id);
      try { chat.msgs.remove(stuck); } catch (e) { /* ya no estaba en la vista */ }
      report("info", "Se quitó del chat el sticker que no se pudo enviar");
    } catch (e) {
      report("warn", "No se pudo quitar el sticker atascado: " + e.message);
    }
  }

  async function waitForAck(message) {
    var ACK = ns("WAWebAck").ACK;
    var start = Date.now();
    while (Date.now() - start < 30000) {
      var ack = message.ack;
      if (ack >= ACK.SENT) return ack;
      if (ack < 0) throw new Error("El mensaje entró en error (ack " + ack + ")");
      await sleep(300);
    }
    throw new Error("Sin confirmación del servidor de WhatsApp");
  }

  async function openForward(message) {
    var ReactModule = ns("react");
    var React = ReactModule["default"] || ReactModule;
    var modalManager = ns("WAWebModalManager");
    var flow = await loadLazy("WAWebForwardMessageFlowLoadable");
    var stateUtils = ns("WAWebStateUtils");

    var model = message;
    try {
      var collection = ns("WAWebMsgCollection").MsgCollection;
      model = collection.get(message.id) || message;
    } catch (e) { /* usar el mensaje original */ }

    var close = modalManager.closeModalManager || function () { modalManager.ModalManager.close(); };
    modalManager.ModalManager.open(
      React.createElement(flow.ForwardMessageFlowLoadable, {
        msgs: [stateUtils.unproxy(model)],
        onClose: close,
        onForward: function (messages) {
          report("info", "Reenvío completado (" + (messages ? messages.length : 0) + ")");
        }
      }),
      { transition: "modal-flow" }
    );
  }

  (async function () {
    report("info", "Leyendo sticker…");
    if (!S.webpChunks || !S.audioChunks) {
      throw new Error("No se recibieron los archivos del sticker");
    }
    var webpBytes = base64ToBytes(S.webpChunks.join(""));
    var audioBytes = base64ToBytes(S.audioChunks.join(""));
    var webpBlob = new Blob([webpBytes], { type: "image/webp" });
    var audioBlob = new Blob([audioBytes], { type: CFG.audioMime || "audio/ogg; codecs=opus" });
    var hasSound = audioBytes.length > 0;
    report("info", "WebP " + Math.round(webpBytes.length / 1024) + " KB · " + (hasSound ? "audio " + Math.round(audioBytes.length / 1024) + " KB" : "sin sonido"));

    await waitFor(function () { return typeof window.require === "function"; }, 30000, "WhatsApp Web");
    await waitFor(function () {
      var collection = ns("WAWebChatCollection");
      return collection && collection.ChatCollection;
    }, 30000, "la lista de chats");
    await sleep(2500);

    if (!enableSoundStickers()) {
      report("warn", "No se pudieron activar los stickers con sonido");
    }

    var chat = await resolveChat(CFG.destino || "abierto");
    if (chat.isReadOnly || chat.canSend === false) {
      throw new Error("No puedes enviar mensajes en este chat");
    }

    // Sin audio: sticker normal, sin subir nada aparte.
    var stickerAudio = null;
    if (hasSound) {
      report("progress", "Subiendo audio…");
      stickerAudio = await uploadAudio(audioBlob, chat, audioBytes);
    }

    report("progress", "Enviando sticker…");
    var sendStartSec = Math.floor(Date.now() / 1000) - 2;
    var message;
    try {
      message = await sendSticker(chat, webpBlob, stickerAudio);
    } catch (e) {
      await removeStuckSticker(chat, webpBlob.size, sendStartSec);
      throw e;
    }
    report("ok", "Sticker enviado");

    if (CFG.forward) {
      report("progress", "Esperando confirmación…");
      await waitForAck(message);
      report("progress", "Abriendo Reenviar…");
      await openForward(message);
    }
    report("done", "Listo");
  })().catch(function (error) {
    report("error", (error && error.message) || String(error));
  });
})();
