package com.luigi.wasoundstickers

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.TelephonyManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.core.app.ActivityCompat
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.json.JSONObject
import org.json.JSONTokener
import java.util.Locale

/**
 * Onboarding de 3 pasos: bienvenida → vincular WhatsApp (asistente por número) → primer sticker.
 *
 * El asistente automatiza la web de WhatsApp: pulsa «Iniciar sesión con número de teléfono»,
 * escribe el número, pulsa Siguiente y lee el código de 8 caracteres para mostrarlo en nativo.
 * El JS corre asíncrono y deja su estado en window.__wssLink; aquí se sondea cada segundo.
 * Si algo de la web cambia, cae al flujo manual (pestaña WhatsApp).
 */
class OnboardingController(
    private val activity: Activity,
    private val webView: WebView,
    private val isWaReady: () -> Boolean,
    private val ensureWhatsAppLoaded: () -> Unit,
    private val showSendTab: () -> Unit,
    private val showCreateTab: () -> Unit,
    private val openWhatsApp: () -> Unit,
    private val pickMedia: () -> Unit,
    /** Borra la sesión (a medias) de WhatsApp Web y la recarga; llama a onDone al terminar. */
    private val resetWhatsApp: (onDone: () -> Unit) -> Unit
) {

    companion object {
        private const val PREFS = "wss"
        private const val KEY_DONE = "onboarded"
        private const val KEY_PHONE = "ob_phone"
        private const val KEY_COUNTRY = "ob_country"
        private const val KEY_NOTIF_ASKED = "ob_notif_asked"
        private const val KEY_RISK_OK = "risk_ok"
        private const val POLL_MS = 1000L
        /** Sin código tras pedirlo, o sin vincular tras mostrarlo: se avisa en vez de esperar para siempre. */
        private const val CODE_TIMEOUT_MS = 60_000L
        private const val LINK_TIMEOUT_MS = 3 * 60_000L
        private val PHONE_RE = Regex("^\\+\\d{8,15}$")

        /** Primera vez, o instalaciones previas que aún no aceptaron el aviso de riesgo. */
        fun shouldShow(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return !prefs.getBoolean(KEY_DONE, false) || !prefs.getBoolean(KEY_RISK_OK, false)
        }
    }

    private val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var dialog: ComponentDialog
    private lateinit var root: View

    private var step = 0
    private var pendingNumber: String? = null
    private var requestInFlight = false
    private var linked = false
    private var requestedAt = 0L
    private var codeShownAt = 0L
    /** Número que escribió el usuario, para avisar a qué WhatsApp va el código. */
    private var typedNumber = ""
    /** País elegido en el selector (ISO, p. ej. «BR»): pone el prefijo delante del número. */
    private var region = "ES"
    private val countries by lazy { CountryCodes.all() }

    private val poll = object : Runnable {
        override fun run() {
            if (!dialog.isShowing || step != 1) return
            tick()
            handler.postDelayed(this, POLL_MS)
        }
    }

    fun show(startAtLink: Boolean = false) {
        dialog = ComponentDialog(activity, R.style.Theme_WaSoundStickers)
        root = activity.layoutInflater.inflate(R.layout.onboarding, null)
        dialog.setContentView(root)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // Atrás retrocede un paso; solo sale desde la bienvenida (o si se abrió directo en vincular).
        dialog.onBackPressedDispatcher.addCallback(object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val first = if (startAtLink) 1 else 0
                if (step > first) goTo(step - 1) else {
                    finish()
                    showCreateTab()
                }
            }
        })

        val start = root.findViewById<View>(R.id.btnObStart)
        val risk = root.findViewById<com.google.android.material.checkbox.MaterialCheckBox>(R.id.cbObRisk)
        risk.isChecked = prefs.getBoolean(KEY_RISK_OK, false)
        start.isEnabled = risk.isChecked
        risk.setOnCheckedChangeListener { _, checked ->
            start.isEnabled = checked
            prefs.edit().putBoolean(KEY_RISK_OK, checked).apply()
        }
        start.setOnClickListener { goTo(1) }

        val phone = root.findViewById<TextInputEditText>(R.id.etObPhone)
        setupCountryPicker(phone)
        root.findViewById<View>(R.id.btnObGetCode).setOnClickListener { requestCode(phone.text?.toString().orEmpty()) }
        root.findViewById<View>(R.id.btnObCopyCode).setOnClickListener { copyCode() }
        root.findViewById<View>(R.id.btnObOpenWa).setOnClickListener { openWhatsApp() }
        root.findViewById<View>(R.id.btnObRestart).setOnClickListener { restart() }
        root.findViewById<View>(R.id.btnObLinkNext).setOnClickListener { goTo(2) }
        root.findViewById<View>(R.id.btnObLinkSkip).setOnClickListener { goTo(2) }
        root.findViewById<View>(R.id.btnObManual).setOnClickListener {
            finish()
            showSendTab()
        }

        root.findViewById<View>(R.id.btnObPick).setOnClickListener {
            finish()
            showCreateTab()
            pickMedia()
        }
        root.findViewById<View>(R.id.btnObLater).setOnClickListener {
            finish()
            showCreateTab()
        }

        goTo(if (startAtLink) 1 else 0)
        dialog.show()
    }

    private fun goTo(index: Int) {
        step = index
        root.findViewById<TextView>(R.id.tvObStep).text = "Paso ${index + 1} de 3"
        listOf(R.id.obBar1, R.id.obBar2, R.id.obBar3).forEachIndexed { i, id ->
            val color = activity.getColor(if (i <= index) R.color.green_bright else R.color.stroke)
            root.findViewById<View>(id).backgroundTintList = ColorStateList.valueOf(color)
        }
        root.findViewById<View>(R.id.obWelcome).visibility = if (index == 0) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.obLink).visibility = if (index == 1) View.VISIBLE else View.GONE
        root.findViewById<View>(R.id.obFirst).visibility = if (index == 2) View.VISIBLE else View.GONE
        if (index == 1) {
            // WhatsApp Web solo redibuja con el WebView visible: lo dejamos activo bajo el diálogo.
            showSendTab()
            ensureWhatsAppLoaded()
            status("Cargando WhatsApp Web…")
            handler.removeCallbacks(poll)
            handler.post(poll)
        } else {
            handler.removeCallbacks(poll)
        }
    }

    private fun finish() {
        handler.removeCallbacks(poll)
        LinkKeepAliveService.stop(activity)
        prefs.edit().putBoolean(KEY_DONE, true).apply()
        if (dialog.isShowing) dialog.dismiss()
    }

    private fun status(text: String, error: Boolean = false) {
        val tv = root.findViewById<TextView>(R.id.tvObLinkStatus)
        tv.text = text
        tv.setTextColor(activity.getColor(if (error) R.color.danger else R.color.text_muted))
    }

    /**
     * Selector de país con bandera y prefijo. Por defecto: el último usado, si no el país de la SIM
     * y si no el del idioma del móvil. Lo guardado antes como «+34 600…» se reparte en país + número.
     */
    private fun setupCountryPicker(phone: TextInputEditText) {
        val byLabel = countries.associateBy { it.label }
        val picker = root.findViewById<MaterialAutoCompleteTextView>(R.id.acObCountry)
        // Se puede escribir: «+55» o «55» elige el país por prefijo; «bra» filtra la lista por nombre.
        picker.setAdapter(ArrayAdapter(activity, android.R.layout.simple_list_item_1, countries.map { it.label }))
        picker.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) return@setOnFocusChangeListener
            // Al salir del cuadro se deja limpio «🇧🇷 +55»; si no se reconoce, vuelve al país que había.
            val found = typedCountry() ?: countries.firstOrNull { it.region == region }
            found?.let { selectCountry(it) }
        }
        // La lista, tan ancha como la fila país + número (el cuadro del país solo cabe «🇧🇷 +55»).
        val boxes = root.findViewById<View>(R.id.obPhoneBoxes)
        boxes.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> picker.dropDownWidth = v.width }
        picker.setOnItemClickListener { parent, _, position, _ ->
            byLabel[parent.getItemAtPosition(position) as String]?.let { selectCountry(it) }
        }

        val sim = (activity.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)
            ?.simCountryIso?.uppercase(Locale.ROOT)
        val guess = listOf(prefs.getString(KEY_COUNTRY, null), sim, Locale.getDefault().country, "ES")
            .firstOrNull { !it.isNullOrEmpty() && CountryCodes.dialCode(it) != null } ?: "ES"
        val saved = prefs.getString(KEY_PHONE, "").orEmpty()
        val split = CountryCodes.split(saved, guess)
        region = split?.first ?: guess
        phone.setText(split?.second ?: saved)
        countries.firstOrNull { it.region == region }?.let { selectCountry(it) }
    }

    /** Lo escrito en el cuadro del país («+55», «55», «brasil»…) o null si no es ninguno. */
    private fun typedCountry(): CountryCodes.Country? =
        CountryCodes.find(root.findViewById<MaterialAutoCompleteTextView>(R.id.acObCountry).text.toString(), countries, region)

    private fun selectCountry(country: CountryCodes.Country) {
        region = country.region
        // En el campo solo bandera y prefijo (cabe); la lista muestra el nombre completo.
        val picker = root.findViewById<MaterialAutoCompleteTextView>(R.id.acObCountry)
        picker.setText("${country.flag} +${country.dialCode}", false)
        // Sin esto, la flecha vuelve a abrir la lista filtrada por la última búsqueda («bra» → solo Brasil).
        (picker.adapter as? ArrayAdapter<*>)?.filter?.filter(null)
    }

    private fun requestCode(raw: String) {
        val tilCountry = root.findViewById<TextInputLayout>(R.id.tilObCountry)
        val country = typedCountry()
        if (country == null && !raw.trim().startsWith("+")) {
            tilCountry.error = "¿País?"
            return
        }
        tilCountry.error = null
        country?.let { selectCountry(it) }
        val number = CountryCodes.compose(region, raw)
        val til = root.findViewById<TextInputLayout>(R.id.tilObPhone)
        if (!PHONE_RE.matches(number)) {
            til.error = "Revisa el número: elige tu país y escribe el resto"
            return
        }
        til.error = null
        // Si escribió el número entero con «+», el selector se pone en ese país.
        CountryCodes.split(number, region)?.first?.let { found ->
            countries.firstOrNull { it.region == found }?.let { selectCountry(it) }
        }
        prefs.edit().putString(KEY_PHONE, number).putString(KEY_COUNTRY, region).apply()
        pendingNumber = number
        typedNumber = number
        requestedAt = System.currentTimeMillis()
        codeShownAt = 0L
        root.findViewById<View>(R.id.btnObGetCode).isEnabled = false
        root.findViewById<View>(R.id.btnObRestart).visibility = View.GONE
        root.findViewById<View>(R.id.obCodeBox).visibility = View.GONE
        status("Pidiendo el código a WhatsApp…")
        askNotificationPermissionOnce()
        LinkKeepAliveService.start(activity)
        tick()
    }

    /** Android 13+: sin permiso el servicio funciona igual, solo no se ve la notificación. */
    private fun askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (prefs.getBoolean(KEY_NOTIF_ASKED, false)) return
        prefs.edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
        ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
    }

    private fun tick() {
        if (!isWaReady()) return
        val number = pendingNumber
        if (number != null && !requestInFlight && !linked) {
            requestInFlight = true
            pendingNumber = null
            webView.evaluateJavascript(linkJs(number)) { DebugLog.d("onboarding link: $it") }
        }
        webView.evaluateJavascript(STATUS_JS) { raw -> onStatus(raw) }
    }

    private fun onStatus(raw: String?) {
        val json = try {
            JSONObject(JSONTokener(raw).nextValue() as? String ?: "{}")
        } catch (e: Exception) {
            JSONObject()
        }
        if (json.optBoolean("logged")) return onLinked()
        if (!requestInFlight) {
            status(if (pendingNumber == null) "WhatsApp Web listo. Escribe tu número." else "Pidiendo el código a WhatsApp…")
            return
        }
        val now = System.currentTimeMillis()
        when (json.optString("state")) {
            "code" -> {
                if (codeShownAt == 0L) codeShownAt = now
                if (now - codeShownAt > LINK_TIMEOUT_MS) {
                    fail(
                        "No se completó la vinculación. ¿Pusiste el código en el WhatsApp de $typedNumber? " +
                            "Si tienes dos WhatsApp, tiene que ser en el de ese número. Pulsa «Empezar de nuevo»."
                    )
                } else {
                    showCode(json.optString("code"))
                }
            }
            "error" -> {
                val reason = json.optString("error")
                DebugLog.d("onboarding error: $reason")
                fail(
                    if (reason == "invalid") "WhatsApp dice que el número no es válido. Revisa el prefijo."
                    else "WhatsApp Web no respondió como se esperaba ($reason). Pulsa «Empezar de nuevo»."
                )
            }
            else -> if (now - requestedAt > CODE_TIMEOUT_MS) {
                fail("WhatsApp no envió el código a tiempo. Pulsa «Empezar de nuevo» o «Prefiero hacerlo a mano».")
            } else {
                status("Pidiendo el código a WhatsApp…")
            }
        }
    }

    /** Deja de esperar, explica qué pasó y ofrece empezar de nuevo (antes se quedaba esperando sin avisar). */
    private fun fail(message: String) {
        requestInFlight = false
        LinkKeepAliveService.stop(activity)
        root.findViewById<View>(R.id.btnObGetCode).isEnabled = true
        root.findViewById<View>(R.id.btnObRestart).visibility = View.VISIBLE
        status(message, true)
    }

    /** Limpia la sesión a medias de WhatsApp Web y vuelve al campo del número, sin borrar los datos de la app. */
    private fun restart() {
        DebugLog.d("onboarding: empezar de nuevo")
        requestInFlight = false
        pendingNumber = null
        codeShownAt = 0L
        LinkKeepAliveService.stop(activity)
        root.findViewById<View>(R.id.obCodeBox).visibility = View.GONE
        root.findViewById<View>(R.id.btnObRestart).visibility = View.GONE
        root.findViewById<View>(R.id.btnObGetCode).isEnabled = false
        status("Reiniciando WhatsApp Web…")
        resetWhatsApp {
            root.findViewById<View>(R.id.btnObGetCode).isEnabled = true
            status("Listo. Pide un código nuevo.")
        }
    }

    private fun showCode(code: String) {
        val box = root.findViewById<View>(R.id.obCodeBox)
        val tv = root.findViewById<TextView>(R.id.tvObCode)
        val pretty = if (code.length == 8) code.substring(0, 4) + "-" + code.substring(4) else code
        if (tv.text.toString() != pretty) {
            tv.text = pretty
            showCodeCells(pretty)
        }
        box.visibility = View.VISIBLE
        root.findViewById<TextView>(R.id.tvObCodeTarget).text =
            "Introdúcelo en el WhatsApp del número $typedNumber. Si tienes dos WhatsApp, en ese, no en el otro."
        root.findViewById<View>(R.id.btnObRestart).visibility = View.VISIBLE
        status("Esperando a que lo introduzcas en WhatsApp…")
    }

    /** El código en casillas, como lo pide WhatsApp («A1B2-C3D4»); por peso, para que quepa en cualquier ancho. */
    private fun showCodeCells(pretty: String) {
        val cells = root.findViewById<LinearLayout>(R.id.obCodeCells)
        cells.removeAllViews()
        cells.contentDescription = "Código ${pretty.replace("-", " ")}"
        val density = activity.resources.displayMetrics.density
        for (ch in pretty) {
            val cell = TextView(activity).apply {
                text = ch.toString()
                gravity = Gravity.CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setTextColor(activity.getColor(if (ch == '-') R.color.text_muted else R.color.green_bright))
                textSize = 22f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                if (ch != '-') setBackgroundResource(R.drawable.bg_code_cell)
            }
            val params = if (ch == '-') {
                LinearLayout.LayoutParams((14 * density).toInt(), (48 * density).toInt())
            } else {
                LinearLayout.LayoutParams(0, (48 * density).toInt(), 1f).apply {
                    marginStart = (2 * density).toInt(); marginEnd = (2 * density).toInt()
                }
            }
            cells.addView(cell, params)
        }
    }

    private fun onLinked() {
        if (linked) return
        linked = true
        requestInFlight = false
        handler.removeCallbacks(poll)
        LinkKeepAliveService.stop(activity)
        root.findViewById<View>(R.id.obCodeBox).visibility = View.GONE
        root.findViewById<View>(R.id.obPhoneRow).visibility = View.GONE
        root.findViewById<View>(R.id.btnObGetCode).visibility = View.GONE
        root.findViewById<View>(R.id.btnObManual).visibility = View.GONE
        root.findViewById<View>(R.id.btnObLinkSkip).visibility = View.GONE
        root.findViewById<View>(R.id.btnObRestart).visibility = View.GONE
        root.findViewById<TextView>(R.id.tvObLinkIntro).text = "Tu WhatsApp está vinculado en esta app. No tendrás que repetirlo."
        status("✓ Vinculado")
        root.findViewById<TextView>(R.id.tvObLinkStatus).setTextColor(activity.getColor(R.color.green_bright))
        root.findViewById<View>(R.id.btnObLinkNext).visibility = View.VISIBLE
        showLinkedNumber()
    }

    /** Muestra con qué número quedó vinculada y avisa si no es el que se escribió (caso de tener dos WhatsApp). */
    private fun showLinkedNumber() {
        webView.evaluateJavascript(ME_JS) { raw ->
            val digits = runCatching { JSONTokener(raw).nextValue() as String }.getOrDefault("").filter { it.isDigit() }
            if (digits.isEmpty()) return@evaluateJavascript
            val typedDigits = typedNumber.filter { it.isDigit() }
            if (typedDigits.isNotEmpty() && typedDigits != digits) {
                status("⚠ Vinculado con +$digits, no con $typedNumber. Si no es el que querías, desvincula desde Ayuda.", true)
            } else {
                status("✓ Vinculado con +$digits")
                root.findViewById<TextView>(R.id.tvObLinkStatus).setTextColor(activity.getColor(R.color.green_bright))
            }
        }
    }

    private fun copyCode() {
        val code = root.findViewById<TextView>(R.id.tvObCode).text.toString().replace("-", "")
        val clip = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clip.setPrimaryClip(ClipData.newPlainText("Código WhatsApp", code))
        status("Código copiado")
    }

    private fun linkJs(number: String): String = LINK_JS.replace("__NUM__", JSONObject.quote(number))
}

/**
 * Número (solo dígitos, como texto) de la cuenta vinculada en WhatsApp Web, o "".
 * Fuente principal: localStorage «last-wid-md» ("número:dispositivo@c.us"); el módulo interno
 * WAWebUserPrefsMeUser ya no lo devuelve en la versión actual y queda solo de respaldo.
 */
private const val ME_JS = """
(function(){
  try {
    var wid = JSON.parse(localStorage.getItem('last-wid-md') || localStorage.getItem('last-wid') || '""');
    var digits = String(wid).split(/[:@]/)[0];
    if (digits) return digits;
  } catch (e) {}
  try {
    var U = window.require('WAWebUserPrefsMeUser');
    var me = (U.getMaybeMeUser && U.getMaybeMeUser()) || (U.getMe && U.getMe());
    return me ? String(me.user || '') : '';
  } catch (e) { return ''; }
})()
"""

private const val STATUS_JS = """
(function(){
  var L = window.__wssLink || {};
  var logged = !!document.querySelector('#pane-side, [aria-label="Lista de chats"], [aria-label="Chat list"]');
  return JSON.stringify({state: L.state || '', code: L.code || '', error: L.error || '', logged: logged});
})()
"""

private const val LINK_JS = """
(function(num){
  var L = window.__wssLink = {state: 'starting'};
  function sleep(ms){ return new Promise(function(r){ setTimeout(r, ms); }); }
  function btn(re, last){
    var n = document.querySelectorAll('[role=button],button'), hit = null;
    for (var i = 0; i < n.length; i++) { if (re.test(n[i].textContent || '')) { hit = n[i]; if (!last) break; } }
    return hit;
  }
  // WhatsApp Web sale en el idioma del móvil: textos en varios idiomas y, si no, la estructura.
  var PHONE_LINK = /phone|tel[eé]fon|telem[oó]vel|telefoon|telepon|телефон|điện thoại|טלפון|تلفن|فون|電話|电话|전화|هاتف|फ़ोन|फोन|โทรศัพท์/i;
  var NEXT = /^\s*(siguiente|next|avan[cç]ar|avanzar|suivant|weiter|avanti)\s*$/i;
  function phoneInput(){ return document.querySelector('[data-testid=phone-number-input]') || document.querySelector('input[type=text]'); }
  function nextButton(input){
    var b = btn(NEXT);
    if (b) return b;
    // El primer <button> después del campo es «Siguiente» (el selector de país va antes).
    var all = document.querySelectorAll('button');
    for (var i = 0; i < all.length; i++) {
      if (input.compareDocumentPosition(all[i]) & Node.DOCUMENT_POSITION_FOLLOWING) return all[i];
    }
    return null;
  }
  function findCode(){
    var a = document.querySelector('[data-link-code]');
    if (a) {
      var c = (a.getAttribute('data-link-code') || '').replace(/[^A-Za-z0-9]/g, '');
      if (c.length === 8) return c.toUpperCase();
    }
    var nodes = document.querySelectorAll('div,span');
    for (var i = 0; i < nodes.length; i++) {
      var t = (nodes[i].textContent || '').replace(/[\s\-]/g, '');
      if (t.length === 8 && /^[A-Z0-9]{8}$/.test(t) && /[A-Z]/.test(t)) return t;
    }
    return null;
  }
  (async function(){
    try {
      var box = document.querySelector('input[type=checkbox]');
      if (box && !box.checked) box.click();
      if (findCode()) {
        // Ya hay un código viejo en pantalla: «(editar)» vuelve al campo del número.
        var edits = document.querySelectorAll('a,span,div,[role=button],button');
        for (var e2 = 0; e2 < edits.length; e2++) {
          if (/^\s*\(?\s*(editar|edit)\s*\)?\s*$/i.test(edits[e2].textContent || '')) { edits[e2].click(); break; }
        }
        await sleep(1200);
      }
      var input = phoneInput();
      for (var k = 0; k < 60 && !input; k++) {
        // El último enlace con «teléfono» es el de abajo («Iniciar sesión con número…»), no el título.
        var link = btn(PHONE_LINK, true);
        if (link) { link.click(); await sleep(400); }
        else await sleep(250);
        input = phoneInput();
      }
      if (!input) throw new Error('no-input');
      var set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
      input.focus();
      set.call(input, num);
      input.dispatchEvent(new Event('input', {bubbles: true}));
      await sleep(600);
      var next = nextButton(input);
      if (!next) throw new Error('no-next');
      next.click();
      L.state = 'waiting';
      for (var j = 0; j < 60; j++) {
        await sleep(500);
        var code = findCode();
        if (code) { L.state = 'code'; L.code = code; return; }
        var body = (document.body.innerText || '').toLowerCase();
        if (/no es v[aá]lido|inv[aá]lido|not valid|invalid/.test(body)) { L.state = 'error'; L.error = 'invalid'; return; }
      }
      L.state = 'error'; L.error = 'timeout';
    } catch (e) { L.state = 'error'; L.error = String(e && e.message || e); }
  })();
  return 'started';
})(__NUM__)
"""
