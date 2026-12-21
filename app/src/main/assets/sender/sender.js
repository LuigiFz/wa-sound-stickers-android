// Enviador limpio para WhatsApp Web. Se inyecta en el mundo principal de la página.
// No depende de la extensión original: usa los módulos internos de WhatsApp Web.
(function () {
  "use strict";

  var S = window.__WSS || {};
  var CFG = S.cfg || {};

  /** Textos que ve el usuario. La clave es el español; sin CFG.lang (la extensión) se queda en español. */
  var TEXTS = {
    en: {
      "WhatsApp no respondió al {0}": "WhatsApp didn't respond while {0}",
      "subir el audio": "uploading the audio",
      "enviar el sticker": "sending the sticker",
      "Tiempo agotado esperando {0}": "Timed out waiting for {0}",
      "la lista de chats": "the chat list",
      "WhatsApp Web todavía no está listo": "WhatsApp Web isn't ready yet",
      "No se pudo cargar {0}": "Couldn't load {0}",
      "Tiempo agotado cargando {0}": "Timed out loading {0}",
      "Escribe el nombre del grupo": "Type the group name",
      "No encontré el grupo «{0}»": "Couldn't find the group “{0}”",
      "Grupo encontrado: «{0}»": "Group found: “{0}”",
      "Abre un chat en WhatsApp Web antes de enviar": "Open a chat in WhatsApp Web before sending",
      "No se pudo obtener tu propio número": "Couldn't get your own number",
      "WhatsApp rechazó el audio ({0})": "WhatsApp rejected the audio ({0})",
      "WhatsApp no pudo enviar el sticker ({0})": "WhatsApp couldn't send the sticker ({0})",
      "Se quitó del chat el sticker que no se pudo enviar": "Removed the sticker that couldn't be sent from the chat",
      "No se pudo quitar el sticker atascado: {0}": "Couldn't remove the stuck sticker: {0}",
      "El mensaje entró en error ({0})": "The message failed ({0})",
      "Sin confirmación del servidor de WhatsApp": "No confirmation from the WhatsApp server",
      "Reenvío completado ({0})": "Forwarded ({0})",
      "Leyendo sticker…": "Reading sticker…",
      "No se recibieron los archivos del sticker": "The sticker files weren't received",
      "sin sonido": "no sound",
      "No se pudieron activar los stickers con sonido": "Couldn't enable stickers with sound",
      "No puedes enviar mensajes en este chat": "You can't send messages in this chat",
      "Subiendo audio…": "Uploading audio…",
      "Enviando sticker…": "Sending sticker…",
      "Sticker enviado": "Sticker sent",
      "Esperando confirmación…": "Waiting for confirmation…",
      "Abriendo Reenviar…": "Opening Forward…",
      "Listo": "Done",
      "AB props no disponibles: {0}": "AB props not available: {0}",
      "Gating no disponible: {0}": "Gating not available: {0}",
      "Subida principal falló, probando alternativa: {0}": "Main upload failed, trying the alternative: {0}",
      "Audio validado: {0}": "Audio validated: {0}"
    },
    pt: {
      "WhatsApp no respondió al {0}": "O WhatsApp não respondeu ao {0}",
      "subir el audio": "enviar o áudio",
      "enviar el sticker": "enviar a figurinha",
      "Tiempo agotado esperando {0}": "Tempo esgotado esperando {0}",
      "la lista de chats": "a lista de conversas",
      "WhatsApp Web todavía no está listo": "O WhatsApp Web ainda não está pronto",
      "No se pudo cargar {0}": "Não foi possível carregar {0}",
      "Tiempo agotado cargando {0}": "Tempo esgotado carregando {0}",
      "Escribe el nombre del grupo": "Digite o nome do grupo",
      "No encontré el grupo «{0}»": "Não encontrei o grupo “{0}”",
      "Grupo encontrado: «{0}»": "Grupo encontrado: “{0}”",
      "Abre un chat en WhatsApp Web antes de enviar": "Abra uma conversa no WhatsApp Web antes de enviar",
      "No se pudo obtener tu propio número": "Não foi possível obter seu próprio número",
      "WhatsApp rechazó el audio ({0})": "O WhatsApp recusou o áudio ({0})",
      "WhatsApp no pudo enviar el sticker ({0})": "O WhatsApp não conseguiu enviar a figurinha ({0})",
      "Se quitó del chat el sticker que no se pudo enviar": "A figurinha que não pôde ser enviada foi removida da conversa",
      "No se pudo quitar el sticker atascado: {0}": "Não foi possível remover a figurinha travada: {0}",
      "El mensaje entró en error ({0})": "A mensagem deu erro ({0})",
      "Sin confirmación del servidor de WhatsApp": "Sem confirmação do servidor do WhatsApp",
      "Reenvío completado ({0})": "Encaminhamento concluído ({0})",
      "Leyendo sticker…": "Lendo a figurinha…",
      "No se recibieron los archivos del sticker": "Os arquivos da figurinha não foram recebidos",
      "sin sonido": "sem som",
      "No se pudieron activar los stickers con sonido": "Não foi possível ativar as figurinhas com som",
      "No puedes enviar mensajes en este chat": "Você não pode enviar mensagens nesta conversa",
      "Subiendo audio…": "Enviando o áudio…",
      "Enviando sticker…": "Enviando a figurinha…",
      "Sticker enviado": "Figurinha enviada",
      "Esperando confirmación…": "Esperando confirmação…",
      "Abriendo Reenviar…": "Abrindo Encaminhar…",
      "Listo": "Pronto",
      "AB props no disponibles: {0}": "AB props indisponíveis: {0}",
      "Gating no disponible: {0}": "Gating indisponível: {0}",
      "Subida principal falló, probando alternativa: {0}": "O envio principal falhou, tentando a alternativa: {0}",
      "Audio validado: {0}": "Áudio validado: {0}"
    }
  };

  function t(text, value) {
    var words = TEXTS[CFG.lang] || {};
    return (words[text] || text).replace("{0}", function () { return String(value); });
  }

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
        setTimeout(function () { reject(new Error(t("WhatsApp no respondió al {0}", t(label)))); }, ms);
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
    throw new Error(t("Tiempo agotado esperando {0}", t(label)));
  }

  function ns(name) {
    if (typeof window.importNamespace === "function") {
      try {
        var imported = window.importNamespace(name);
        if (imported) return imported;
      } catch (e) { /* probar require */ }
    }
    if (typeof window.require !== "function") {
      throw new Error(t("WhatsApp Web todavía no está listo"));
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
      return Promise.reject(new Error(t("No se pudo cargar {0}", name)));
    }
    return new Promise(function (resolve, reject) {
      var timer = setTimeout(function () {
        reject(new Error(t("Tiempo agotado cargando {0}", name)));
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
      report("warn", t("AB props no disponibles: {0}", e.message));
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
      report("warn", t("Gating no disponible: {0}", e.message));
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
      if (!wanted) throw new Error(t("Escribe el nombre del grupo"));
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
      if (!target) throw new Error(t("No encontré el grupo «{0}»", CFG.grupo));
      report("info", t("Grupo encontrado: «{0}»", titleOf(target)));
      return target;
    }
    if (mode === "abierto") {
      var active = collection.getActive();
      if (!active) throw new Error(t("Abre un chat en WhatsApp Web antes de enviar"));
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
    if (!wid) throw new Error(t("No se pudo obtener tu propio número"));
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
      report("warn", t("Subida principal falló, probando alternativa: {0}", e.message));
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
    report(complete === true ? "info" : "warn", t("Audio validado: {0}", complete));
    if (complete !== true) {
      throw new Error(t("WhatsApp rechazó el audio ({0})", "isCompleteStickerAudio=" + complete));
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
      throw new Error(t("WhatsApp no pudo enviar el sticker ({0})", result && result.messageSendResult));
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
      report("info", t("Se quitó del chat el sticker que no se pudo enviar"));
    } catch (e) {
      report("warn", t("No se pudo quitar el sticker atascado: {0}", e.message));
    }
  }

  async function waitForAck(message) {
    var ACK = ns("WAWebAck").ACK;
    var start = Date.now();
    while (Date.now() - start < 30000) {
      var ack = message.ack;
      if (ack >= ACK.SENT) return ack;
      if (ack < 0) throw new Error(t("El mensaje entró en error ({0})", "ack " + ack));
      await sleep(300);
    }
    throw new Error(t("Sin confirmación del servidor de WhatsApp"));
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
          report("info", t("Reenvío completado ({0})", messages ? messages.length : 0));
        }
      }),
      { transition: "modal-flow" }
    );
  }

  (async function () {
    report("info", t("Leyendo sticker…"));
    if (!S.webpChunks || !S.audioChunks) {
      throw new Error(t("No se recibieron los archivos del sticker"));
    }
    var webpBytes = base64ToBytes(S.webpChunks.join(""));
    var audioBytes = base64ToBytes(S.audioChunks.join(""));
    var webpBlob = new Blob([webpBytes], { type: "image/webp" });
    var audioBlob = new Blob([audioBytes], { type: CFG.audioMime || "audio/ogg; codecs=opus" });
    var hasSound = audioBytes.length > 0;
    report("info", "WebP " + Math.round(webpBytes.length / 1024) + " KB · " + (hasSound ? "audio " + Math.round(audioBytes.length / 1024) + " KB" : t("sin sonido")));

    await waitFor(function () { return typeof window.require === "function"; }, 30000, "WhatsApp Web");
    await waitFor(function () {
      var collection = ns("WAWebChatCollection");
      return collection && collection.ChatCollection;
    }, 30000, "la lista de chats");
    await sleep(2500);

    if (!enableSoundStickers()) {
      report("warn", t("No se pudieron activar los stickers con sonido"));
    }

    var chat = await resolveChat(CFG.destino || "abierto");
    if (chat.isReadOnly || chat.canSend === false) {
      throw new Error(t("No puedes enviar mensajes en este chat"));
    }

    // Sin audio: sticker normal, sin subir nada aparte.
    var stickerAudio = null;
    if (hasSound) {
      report("progress", t("Subiendo audio…"));
      stickerAudio = await uploadAudio(audioBlob, chat, audioBytes);
    }

    report("progress", t("Enviando sticker…"));
    var sendStartSec = Math.floor(Date.now() / 1000) - 2;
    var message;
    try {
      message = await sendSticker(chat, webpBlob, stickerAudio);
    } catch (e) {
      await removeStuckSticker(chat, webpBlob.size, sendStartSec);
      throw e;
    }
    report("ok", t("Sticker enviado"));

    if (CFG.forward) {
      report("progress", t("Esperando confirmación…"));
      await waitForAck(message);
      report("progress", t("Abriendo Reenviar…"));
      await openForward(message);
    }
    report("done", t("Listo"));
  })().catch(function (error) {
    report("error", (error && error.message) || String(error));
  });
})();
