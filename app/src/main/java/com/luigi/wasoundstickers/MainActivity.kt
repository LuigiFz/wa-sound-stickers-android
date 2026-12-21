package com.luigi.wasoundstickers

import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Movie
import android.graphics.drawable.AnimatedImageDrawable
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.content.Context
import android.os.Bundle
import androidx.core.view.doOnNextLayout
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import android.util.TypedValue
import android.transition.TransitionManager
import android.transition.AutoTransition
import android.provider.DocumentsContract
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.PathInterpolator
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.content.ClipboardManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONTokener
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.luigi.wasoundstickers.databinding.ActivityMainBinding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding

    private var mediaUri: Uri? = null
    private var mediaKind = StickerEngine.Kind.VIDEO
    private var mediaDurationMs = 0L
    private var mediaWidth = 0
    private var mediaHeight = 0
    private var mediaRotation = 0

    private var audioUri: Uri? = null
    private var audioDurationMs = 0L

    /** «Sin sonido» elegido en Audio (aunque el vídeo tenga sonido). */
    private var muteAudio = false
    private var mediaHasOwnAudio = false
    private var syncMs = 0L
    private lateinit var voiceRecorder: VoiceRecorder
    private var packName = ""
    private var publisher = ""
    private var quickGroup = ""
    private lateinit var tiltController: TiltController
    private lateinit var editor: EditorController

    // Tramo elegido en la línea de tiempo (segundos). trimTotalSec = largo de la línea de tiempo.
    private var trimStartSec = 0f
    private var trimDurSec = 0f
    private var trimTotalSec = 0f
    private var inResult = false
    private var keyboardOpen = false
    private var resultPlayer: MediaPlayer? = null

    private var result: StickerEngine.Result? = null
    private var pending: PendingSticker? = null
    private var pendingConfig: JSONObject? = null

    private var waLoaded = false
    private var waReady = false
    private var sending = false
    private var skeletonShownAt = 0L
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var tabIndex = 0

    private val easing = PathInterpolator(0.2f, 0f, 0f, 1f)

    private val pickMedia =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) onMediaPicked(uri)
        }

    /** Selector que abre directamente la carpeta de stickers de WhatsApp (si el sistema lo permite). */
    private val pickSticker =
        registerForActivityResult(object : ActivityResultContracts.OpenDocument() {
            override fun createIntent(context: Context, input: Array<String>): Intent =
                super.createIntent(context, input).putExtra(
                    DocumentsContract.EXTRA_INITIAL_URI,
                    DocumentsContract.buildDocumentUri(
                        "com.android.externalstorage.documents",
                        "primary:Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers"
                    )
                )
        }) { uri ->
            if (uri != null) onMediaPicked(uri, "image/webp")
        }

    private val pickAudio =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            // Si se cancela, «Otro audio» no se queda marcado.
            if (uri != null) onAudioPicked(uri) else updateAudioRow()
        }

    private val askMicrophone =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            when {
                granted -> snack(getString(R.string.mic_ready), false)
                shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) ->
                    snack(getString(R.string.mic_denied), true)
                else -> snack(getString(R.string.mic_settings), true, getString(R.string.settings)) {
                    startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                    )
                }
            }
        }

    private val fileChooser =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { activityResult ->
            val callback = filePathCallback
            filePathCallback = null
            if (callback == null) return@registerForActivityResult
            if (activityResult.resultCode == Activity.RESULT_OK) {
                val data = activityResult.data
                val uris: Array<Uri> = when {
                    data?.clipData != null -> {
                        val clip = data.clipData!!
                        Array(clip.itemCount) { clip.getItemAt(it).uri }
                    }
                    data?.data != null -> arrayOf(data.data!!)
                    else -> emptyArray()
                }
                callback.onReceiveValue(uris)
            } else {
                callback.onReceiveValue(null)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugLog.init(this)
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            DebugLog.e("CRASH en ${thread.name}", error)
            previousHandler?.uncaughtException(thread, error)
        }
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        // targetSdk 35+: edge-to-edge obligatorio y adjustResize ya no actúa solo.
        // Barras del sistema + teclado como padding, para que el teclado no tape WhatsApp Web.
        ViewCompat.setOnApplyWindowInsetsListener(b.contentColumn) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, max(bars.bottom, ime.bottom))
            val imeOpen = insets.isVisible(WindowInsetsCompat.Type.ime())
            if (imeOpen != keyboardOpen) {
                keyboardOpen = imeOpen
                applyKeyboardLayout()
            }
            WindowInsetsCompat.CONSUMED
        }

        tiltController = TiltController(this, b.tiltLayer, b.glare)
        editor = EditorController(
            this, lifecycleScope, b.editorTexture, b.cropPreview, b.filmstrip,
            b.tvAspectInfo, b.btnPlayPause, b.tvEditorTime, b.textOverlay
        )
        b.filmstrip.onTrimDrag = { drag, start, end -> onTrimDrag(drag, start, end) }
        b.filmstrip.onDragFinished = { editor.play() }

        setupWebView()
        waZoom = getSharedPreferences("wss", MODE_PRIVATE).getFloat("wa_zoom", 1f)
        setupWaPinchZoom()
        setupTabs()
        setupListeners()
        setupTools()
        setupTextTool()
        onFormatChanged()
        showEditor()

        selectTab(0, animate = false)
        updateAudioRow()
        quickGroup = getSharedPreferences("wss", MODE_PRIVATE)
            .getString("quick_group", "") ?: ""
        updateQuickGroupButton()
        setupScrollAnimations()
        if (savedInstanceState == null) handleShareIntent(intent)
        handleDebugIntent(intent)
        if (OnboardingController.shouldShow(this) && intent?.action != Intent.ACTION_SEND) {
            onboarding().show()
        } else {
            checkForUpdate()
        }
    }

    private val installedVersion: String by lazy {
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "0"
    }

    /** Al abrir la app consulta (en segundo plano) si hay una Release más nueva y avisa. */
    private fun checkForUpdate() {
        lifecycleScope.launch {
            val update = withContext(Dispatchers.IO) { UpdateChecker.check(this@MainActivity, installedVersion) }
                ?: return@launch
            if (isFinishing) return@launch
            showUpdateSheet(update)
        }
    }

    private fun showUpdateSheet(update: UpdateChecker.Update) {
        val sheet = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_update, null)
        sheet.setContentView(view)
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true

        view.findViewById<TextView>(R.id.tvUpdateNew).text = "v${update.version}"
        view.findViewById<TextView>(R.id.tvUpdateCurrent).text = getString(R.string.update_current, installedVersion)

        val list = view.findViewById<LinearLayout>(R.id.updateHighlights)
        view.findViewById<View>(R.id.updateHighlightsBox).isVisible = update.highlights.isNotEmpty()
        val iconSize = (18 * resources.displayMetrics.density).roundToInt()
        for (item in update.highlights) {
            val check = getDrawable(R.drawable.ic_check)?.mutate()?.apply {
                setTint(getColor(R.color.green_bright))
                setBounds(0, 0, iconSize, iconSize)
            }
            list.addView(TextView(this).apply {
                text = item
                setTextColor(getColor(R.color.text))
                textSize = 14f
                setCompoundDrawables(check, null, null, null)
                compoundDrawablePadding = iconSize / 2
                setPadding(0, iconSize / 3, 0, iconSize / 3)
            })
        }

        view.findViewById<View>(R.id.btnUpdateDownload).setOnClickListener {
            sheet.dismiss()
            openUrl(update.apkUrl)
        }
        view.findViewById<View>(R.id.btnUpdateNotes).setOnClickListener { openUrl(update.pageUrl) }
        view.findViewById<View>(R.id.btnUpdateLater).setOnClickListener {
            UpdateChecker.dismiss(this, update.version)
            sheet.dismiss()
        }
        sheet.show()
    }

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { snack(getString(R.string.browser_failed), true) }
    }

    private fun onboarding() = OnboardingController(
        activity = this,
        webView = b.waWebView,
        isWaReady = { waReady },
        ensureWhatsAppLoaded = { ensureWhatsAppLoaded() },
        showSendTab = { selectTab(1, animate = false) },
        showCreateTab = { selectTab(0, animate = false) },
        openWhatsApp = { openWhatsApp() },
        pickMedia = { pickMedia.launch(arrayOf("video/*", "image/*")) },
        resetWhatsApp = { onDone -> clearWhatsAppWeb(onDone) }
    )

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
        handleDebugIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        // Al reabrir desde Recientes Android repite el último «compartir»: ya se cargó, no repetirlo.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        val extra: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        val uri = extra ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        if (uri == null) return
        DebugLog.d("share intent: $uri tipo=${intent.type}")
        selectTab(0, animate = false)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val name = runCatching { displayName(uri) }.getOrNull()
                val local = copySharedToCache(uri, intent.type)
                local to name
            }
            val (local, name) = result
            if (local != null) {
                onMediaPicked(local, intent.type, name)
            } else {
                onMediaPicked(uri, intent.type, name)
                snack(getString(R.string.shared_read_failed), true)
            }
        }
        snack(getString(R.string.shared_loaded), false)
    }

    private fun copySharedToCache(uri: Uri, mime: String?): Uri? {
        return try {
            val extension = when {
                mime?.contains("mp4") == true -> "mp4"
                mime?.contains("webm") == true -> "webm"
                mime?.contains("quicktime") == true -> "mov"
                mime == "image/gif" -> "gif"
                mime == "image/webp" -> "webp"
                mime?.startsWith("image/") == true -> "img"
                else -> "bin"
            }
            val dir = File(cacheDir, "shared").apply { mkdirs() }
            val file = File(dir, "entrada_${System.currentTimeMillis()}.$extension")
            contentResolver.openInputStream(uri)?.use { input ->
                file.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        } catch (e: Exception) {
            DebugLog.e("copySharedToCache falló", e)
            null
        }
    }

    private fun updateQuickGroupButton() {
        val label = if (quickGroup.isEmpty()) getString(R.string.a_group) else quickGroup
        b.btnSendQuickGroup.text = getString(R.string.send_to, label)
        b.btnCreateSend.text = getString(R.string.create_send_to, label)
    }

    private fun setupScrollAnimations() {
        val easing = PathInterpolator(0.2f, 0f, 0f, 1f)
        val density = resources.displayMetrics.density
        val lift = 10f * density

        b.headerBlock.pivotX = 0f
        b.headerBlock.pivotY = 0f
        b.aurora.scaleX = 1.12f
        b.aurora.scaleY = 1.12f

        if (!ValueAnimator.areAnimatorsEnabled()) return

        listOf(
            b.headerEyebrow to 40L,
            b.headerSubtitle to 140L,
            b.segTrack to 210L
        ).forEach { (view, delay) ->
            view.alpha = 0f
            view.translationY = lift
            view.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(delay)
                .setDuration(430)
                .setInterpolator(easing)
                .start()
        }

        b.headerTitle.alpha = 0f
        b.headerTitle.translationY = lift
        b.headerTitle.reveal = 0f
        b.headerTitle.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(90L)
            .setDuration(430)
            .setInterpolator(easing)
            .start()
        ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = 90L
            duration = 820L
            interpolator = easing
            addUpdateListener { b.headerTitle.reveal = it.animatedValue as Float }
            start()
        }

        val content = b.creatorPane.getChildAt(0) as? android.view.ViewGroup ?: return
        val cards = ArrayList<MaterialCardView>()
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child is MaterialCardView && child.visibility == View.VISIBLE) cards.add(child)
        }
        if (cards.isEmpty()) return

        cards.forEach {
            it.alpha = 0f
            it.translationY = 26f * density
            it.scaleX = 0.985f
            it.scaleY = 0.985f
        }

        val seen = HashSet<View>()
        val reveal = {
            val viewport = b.creatorPane.height
            val scroll = b.creatorPane.scrollY
            var order = 0
            for (card in cards) {
                if (seen.contains(card)) continue
                val top = card.top - scroll
                val bottom = top + card.height
                if (bottom > 0 && top < viewport) {
                    seen.add(card)
                    card.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .setStartDelay(order * 55L)
                        .setDuration(480)
                        .setInterpolator(easing)
                        .start()
                    order++
                }
            }
        }

        b.creatorPane.viewTreeObserver.addOnScrollChangedListener {
            reveal()
            if (tabIndex == 0) applyHeaderParallax(b.creatorPane.scrollY)
        }
        b.creatorPane.post { b.creatorPane.post { reveal() } }
    }

    private fun applyHeaderParallax(scrollY: Int) {
        val density = resources.displayMetrics.density
        val range = 180f * density
        val progress = (scrollY / range).coerceIn(0f, 1f)
        val maxShift = 16f * density
        b.headerBlock.translationY = (-scrollY * 0.08f).coerceIn(-maxShift, 0f)
        b.headerBlock.alpha = 1f - progress * 0.18f
        val scale = 1f - progress * 0.015f
        b.headerBlock.scaleX = scale
        b.headerBlock.scaleY = scale
        b.segTrack.translationY = (-scrollY * 0.02f).coerceIn(-6f * density, 0f)
        b.aurora.translationY = (-scrollY * 0.04f).coerceIn(-60f, 0f)
    }

    private fun resetHeaderParallax() {
        b.headerBlock.translationY = 0f
        b.headerBlock.alpha = 1f
        b.headerBlock.scaleX = 1f
        b.headerBlock.scaleY = 1f
        b.segTrack.translationY = 0f
        b.aurora.translationY = 0f
    }

    private fun showSkeleton() {
        b.waSkeleton.removeCallbacks(hideSkeletonRunnable)
        skeletonShownAt = SystemClock.elapsedRealtime()
        b.waSkeleton.animate().cancel()
        b.waSkeleton.alpha = 1f
        b.waSkeleton.visibility = View.VISIBLE
    }

    private val hideSkeletonRunnable = Runnable {
        b.waSkeleton.animate()
            .alpha(0f)
            .setDuration(240)
            .withEndAction { b.waSkeleton.visibility = View.GONE }
            .start()
    }

    private fun hideSkeleton() {
        b.waSkeleton.removeCallbacks(hideSkeletonRunnable)
        val elapsed = SystemClock.elapsedRealtime() - skeletonShownAt
        val delay = (450L - elapsed).coerceAtLeast(0L)
        b.waSkeleton.postDelayed(hideSkeletonRunnable, delay)
    }

    private fun handleDebugIntent(intent: Intent?) {
        val debuggable = (applicationInfo.flags and
            android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable) return
        val direct = intent?.getStringExtra("js")
        val encoded = intent?.getStringExtra("js_b64")
        val js = direct ?: encoded?.let {
            String(Base64.decode(it, Base64.NO_WRAP), Charsets.UTF_8)
        } ?: return
        DebugLog.d("jsHook solicitado")
        if (!waLoaded) ensureWhatsAppLoaded()
        b.waWebView.postDelayed({
            b.waWebView.evaluateJavascript(js) { result ->
                DebugLog.d("jsHook resultado: $result")
            }
        }, 2500)
    }

    // ------------------------------------------------------------------ tabs

    private fun setupTabs() {
        b.tabCreate.setOnClickListener { selectTab(0) }
        b.tabSend.setOnClickListener { selectTab(1) }
        b.segTrack.post { positionIndicator(false) }
    }

    private fun selectTab(index: Int, animate: Boolean = true) {
        if (tabIndex == index && animate) return
        if (animate) b.root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (index == 1) {
            if (::editor.isInitialized) editor.pause()
            stopResultAudio()
        } else if (inResult) {
            refreshSendTarget() // al volver de elegir chat en WhatsApp
        }

        val previous = tabIndex
        tabIndex = index
        leaveWhatsAppOnBack.isEnabled = index == 1
        val oldPane = if (previous == 0) b.creatorRoot else b.senderPane
        val newPane = if (index == 0) b.creatorRoot else b.senderPane

        b.creatorRoot.animate().cancel()
        b.senderPane.animate().cancel()
        b.bottomBarCreate.animate().cancel()
        b.topFade.animate().cancel()

        b.tabCreate.isSelected = index == 0
        b.tabSend.isSelected = index == 1
        // En WhatsApp manda la web: cabecera compacta. En Crear, compacta solo si ya hay algo cargado.
        setHeaderCompact(index == 1 || mediaUri != null || inResult)
        if (index == 1) ensureWhatsAppLoaded()

        val density = resources.displayMetrics.density
        val shift = 26f * density
        val direction = if (index == 1) 1f else -1f

        if (!animate) {
            oldPane.visibility = View.GONE
            oldPane.alpha = 1f
            oldPane.translationX = 0f
            newPane.visibility = View.VISIBLE
            newPane.alpha = 1f
            newPane.translationX = 0f
            b.bottomBarCreate.visibility = if (index == 0) View.VISIBLE else View.GONE
            b.bottomBarCreate.alpha = 1f
            b.bottomBarCreate.translationY = 0f
            b.topFade.visibility = if (index == 0) View.VISIBLE else View.GONE
            b.topFade.alpha = 1f
        } else {
            newPane.visibility = View.VISIBLE
            newPane.alpha = 0f
            newPane.translationX = direction * shift
            newPane.animate()
                .alpha(1f)
                .translationX(0f)
                .setDuration(290)
                .setInterpolator(easing)
                .start()

            if (oldPane.visibility == View.VISIBLE) {
                oldPane.animate()
                    .alpha(0f)
                    .translationX(-direction * shift)
                    .setDuration(200)
                    .setInterpolator(easing)
                    .withEndAction {
                        oldPane.visibility = View.GONE
                        oldPane.alpha = 1f
                        oldPane.translationX = 0f
                    }
                    .start()
            }

            if (index == 0) {
                b.bottomBarCreate.visibility = View.VISIBLE
                b.bottomBarCreate.alpha = 0f
                b.bottomBarCreate.translationY = 34f
                b.bottomBarCreate.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setStartDelay(70)
                    .setDuration(280)
                    .setInterpolator(easing)
                    .start()
                b.topFade.visibility = View.VISIBLE
                b.topFade.alpha = 0f
                b.topFade.animate().alpha(1f).setDuration(280).start()
            } else {
                b.bottomBarCreate.animate()
                    .alpha(0f)
                    .translationY(34f)
                    .setDuration(180)
                    .withEndAction {
                        b.bottomBarCreate.visibility = View.GONE
                        b.bottomBarCreate.alpha = 1f
                        b.bottomBarCreate.translationY = 0f
                    }
                    .start()
                b.topFade.animate()
                    .alpha(0f)
                    .setDuration(160)
                    .withEndAction {
                        b.topFade.visibility = View.GONE
                        b.topFade.alpha = 1f
                    }
                    .start()
            }
        }

        applyKeyboardLayout()
        if (index == 0) {
            b.creatorPane.post { applyHeaderParallax(b.creatorPane.scrollY) }
            if (result != null) tiltController.start() else tiltController.stop()
        } else {
            resetHeaderParallax()
            tiltController.stop()
        }

        b.segTrack.post { positionIndicator(animate) }
    }

    private fun positionIndicator(animate: Boolean) {
        b.segTrack.select(if (tabIndex == 0) b.tabCreate else b.tabSend, animate)
    }

    // ------------------------------------------------------------------ tramo (línea de tiempo)

    private val minTrimSec = 0.5f

    /** Aplica el tramo con los mismos límites que tenían los sliders y lo pasa al editor. */
    private fun setTrim(startSec: Float, durSec: Float, scrubToSec: Float? = null) {
        val maxStart =
(trimTotalSec - minTrimSec).coerceAtLeast(0f)
        val start = startSec.coerceIn(0f, maxStart)
        val dur = durSec.coerceIn(minTrimSec, max(minTrimSec, allowedDurationSec(start)))
        trimStartSec = start
        trimDurSec = dur
        b.tvEditorLength.text = formatSeconds(dur)
        if (mediaUri != null) {
            editor.setTrim((start * 1000).toLong(), ((start + dur) * 1000).toLong(), scrubToSec?.let { (it * 1000).toLong() })
        }
    }

    private fun onTrimDrag(drag: FilmstripView.Drag, startFrac: Float, endFrac: Float) {
        val total = trimTotalSec
        var start = startFrac * total
        val end = endFrac * total
        when (drag) {
            FilmstripView.Drag.START -> {
                start = min(start, end - minTrimSec)
                setTrim(start, end - start, scrubToSec = start)
            }
            FilmstripView.Drag.END -> setTrim(trimStartSec, end - trimStartSec, scrubToSec = end)
            FilmstripView.Drag.MOVE -> {
                start = start.coerceIn(0f, (total - trimDurSec).coerceAtLeast(0f))
                setTrim(start, trimDurSec, scrubToSec = start)
            }
        }
    }

    private fun allowedDurationSec(start: Float): Float {
        val maxSec = StickerEngine.MAX_ANIMATION_MS / 1000f
        val visualRemaining =
            if (mediaKind.audioTimeline) maxSec
            else (mediaDurationMs / 1000f - start)
        // Imagen/sticker: el tramo es del audio, así que lo que queda de audio cuenta desde el inicio.
        val audioLimit =
            if (audioUri != null) audioDurationMs / 1000f - (if (mediaKind.audioTimeline) start else 0f)
            else maxSec
        return min(visualRemaining, audioLimit).coerceIn(0.5f, maxSec)
    }

    /** Largo de la línea de tiempo: el vídeo/GIF, o el audio si es una imagen. Reinicia el tramo a 0–10 s. */
    private fun timelineMs(): Long =
        if (mediaKind.audioTimeline) {
            if (audioUri != null) audioDurationMs else 10_000L
        } else {
            mediaDurationMs
        }

    private fun resetTrim() {
        trimTotalSec = (timelineMs() / 1000f).coerceAtLeast(1f)
        setTrim(0f, min(trimTotalSec, 10f))
    }

    /** (Re)carga el editor con el archivo y el audio actuales, y arranca la reproducción. */
    private fun loadEditor() {
        val uri = mediaUri ?: return
        editor.load(uri, mediaKind, mediaWidth, mediaHeight, mediaRotation, timelineMs(), audioUri)
        editor.cropArea = editor.presetCrop(b.chipFit.isChecked)
        mediaHasOwnAudio = mediaKind == StickerEngine.Kind.VIDEO && hasAudioTrack(uri)
        editor.muted = muteAudio
        updateOrientTools()
        updateAudioRow()
        resetTrim()
        editor.play()
    }

    // ------------------------------------------------------------------ pickers

    private fun onMediaPicked(uri: Uri, mimeHint: String? = null, nameHint: String? = null) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) { /* no siempre es persistible */ }

        // Algunos orígenes (archivos, gestores) dan un tipo genérico: entonces vale el del intent.
        val mime = contentResolver.getType(uri)?.takeIf { it != "application/octet-stream" } ?: mimeHint ?: ""
        DebugLog.d("onMediaPicked mime=$mime uri=$uri")
        val kind = when {
            mime.startsWith("video/") -> StickerEngine.Kind.VIDEO
            mime == "image/gif" -> StickerEngine.Kind.GIF
            isAnimatedWebp(uri) -> StickerEngine.Kind.STICKER
            mime.startsWith("image/") -> StickerEngine.Kind.IMAGE
            else -> {
                snack(getString(R.string.format_unsupported, mime), true)
                return
            }
        }

        mediaUri = uri
        // El sticker anterior ya no corresponde a lo que se edita: no debe poder enviarse por error.
        if (result != null) DebugLog.d("sticker anterior descartado al cargar otro archivo")
        result = null
        stopResultAudio()
        mediaKind = kind
        mediaDurationMs = 0L
        mediaWidth = 0
        mediaHeight = 0
        mediaRotation = 0

        val preview = when (kind) {
            StickerEngine.Kind.VIDEO -> probeVideo(uri)
            StickerEngine.Kind.GIF -> probeGif(uri)
            StickerEngine.Kind.IMAGE, StickerEngine.Kind.STICKER -> probeImage(uri)
        }

        b.ivSource.setImageBitmap(preview)
        b.ivSource.visibility = if (preview != null) View.VISIBLE else View.GONE
        b.ivPickIcon.visibility = View.GONE
        b.tvPickTitle.text = nameHint ?: displayName(uri)
        b.tvPickHint.text = mime.ifBlank { getString(R.string.file) }
        b.tvSourceMeta.visibility = View.VISIBLE
        b.tvSourceMeta.text = buildString {
            when (kind) {
                StickerEngine.Kind.VIDEO -> {
                    append(formatSeconds(mediaDurationMs / 1000f))
                    if (mediaWidth > 0) append(" · ${mediaWidth}×${mediaHeight}")
                }
                StickerEngine.Kind.GIF -> {
                    append(formatSeconds(mediaDurationMs / 1000f))
                    append(" · ${getString(R.string.meta_gif)}")
                }
                StickerEngine.Kind.STICKER -> append(getString(R.string.meta_sticker))
                StickerEngine.Kind.IMAGE -> {
                    append(getString(R.string.meta_image))
                    if (mediaWidth > 0) append(" · ${mediaWidth}×${mediaHeight}")
                }
            }
        }

        b.tvEditorTitle.text = b.tvPickTitle.text
        // Un sticker importado no se recodifica: tamaño y fps no aplican.
        val imported = kind == StickerEngine.Kind.STICKER
        b.toolFormat.visibility = if (imported) View.GONE else View.VISIBLE
        b.toolText.visibility = if (imported) View.GONE else View.VISIBLE
        if (imported) openTool(b.toolAudio) else closeTool()
        updateStickerText()
        updateAudioRow()
        showEditor()
        loadEditor()
    }

    private fun applyCropPreset(full: Boolean) {
        b.chipGroupFit.check(if (full) R.id.chipFit else R.id.chipFill)
        editor.cropArea = editor.cropArea.withFrameOf(editor.presetCrop(full))
        refreshToolDots()
    }

    /** WebP animado (los stickers de WhatsApp): se le añade audio sin recodificar sus cuadros. */
    private fun isAnimatedWebp(uri: Uri): Boolean = runCatching {
        val head = ByteArray(21)
        // readFully lanza si el archivo es más corto: runCatching lo trata como «no».
        contentResolver.openInputStream(uri)?.use { java.io.DataInputStream(it).readFully(head) } ?: return false
        // RIFF....WEBPVP8X + flags: el bit 0x02 es «animado».
        String(head, 0, 4) == "RIFF" && String(head, 8, 8) == "WEBPVP8X" &&
            (head[20].toInt() and 0x02) != 0
    }.getOrDefault(false)

    private fun onAudioPicked(uri: Uri) {
        muteAudio = false
        editor.muted = false
        audioUri = uri
        audioDurationMs = probeAudioDuration(uri)
        if (audioDurationMs <= 0) {
            audioUri = null
            audioDurationMs = 0
            snack(getString(R.string.audio_read_failed), true)
            return
        }
        updateAudioRow()
        onAudioChanged()
        snack(getString(R.string.audio_picked, audioName(uri), formatSeconds(audioDurationMs / 1000f)), false)
    }

    /** Con imagen, el audio define la línea de tiempo: se recarga; con vídeo/GIF basta cambiar el audio. */
    private fun onAudioChanged() {
        if (mediaUri == null) return
        if (mediaKind.audioTimeline) {
            val keptCrop = editor.cropArea
            loadEditor()
            editor.cropArea = keptCrop
        } else {
            editor.setAudio(audioUri)
            setTrim(trimStartSec, trimDurSec)
        }
    }

    private fun probeVideo(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            mediaDurationMs =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            mediaWidth =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            mediaHeight =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            mediaRotation =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            scaleDown(frame, 720)
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    private fun probeGif(uri: Uri): Bitmap? {
        return try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            val movie = Movie.decodeByteArray(bytes, 0, bytes.size) ?: return null
            mediaDurationMs = movie.duration().toLong()
            mediaWidth = movie.width()
            mediaHeight = movie.height()
            val bitmap = Bitmap.createBitmap(
                mediaWidth.coerceAtLeast(1),
                mediaHeight.coerceAtLeast(1),
                Bitmap.Config.ARGB_8888
            )
            movie.setTime(0)
            movie.draw(Canvas(bitmap), 0f, 0f)
            scaleDown(bitmap, 720)
        } catch (e: Exception) {
            null
        }
    }

    private fun probeImage(uri: Uri): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            mediaWidth = bounds.outWidth
            mediaHeight = bounds.outHeight
            mediaDurationMs = 0L
            var sample = 1
            val maxDimension = max(bounds.outWidth, bounds.outHeight)
            while (maxDimension / sample > 1440) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        } catch (e: Exception) {
            null
        }
    }

    private fun probeAudioDuration(uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            retriever.release()
        }
    }

    private fun scaleDown(source: Bitmap?, maxDimension: Int): Bitmap? {
        if (source == null) return null
        var safe = source
        if (safe.config == Bitmap.Config.HARDWARE) {
            safe = safe.copy(Bitmap.Config.ARGB_8888, false) ?: return null
            source.recycle()
        }
        val largest = max(safe.width, safe.height)
        if (largest <= maxDimension) return safe
        val scale = maxDimension.toFloat() / largest
        val width = max(1, (safe.width * scale).roundToInt())
        val height = max(1, (safe.height * scale).roundToInt())
        val scaled = Bitmap.createScaledBitmap(safe, width, height, true)
        if (scaled !== safe) safe.recycle()
        return scaled
    }

    /** Herramienta Audio: de dónde sale el sonido (del vídeo, otro audio o ninguno). */
    private fun updateAudioRow() {
        val own = mediaHasOwnAudio
        b.chipAudioOwn.isVisible = own
        val source = when {
            audioUri != null -> b.chipAudioOther
            muteAudio || !own -> b.chipAudioNone
            else -> b.chipAudioOwn
        }
        b.chipGroupAudioSource.check(source.id)
        b.tvAudioInfo.text = when {
            source === b.chipAudioOther ->
                "${audioUri?.let(::audioName).orEmpty()} · ${formatSeconds(audioDurationMs / 1000f)}"
            source === b.chipAudioOwn -> getString(R.string.audio_info_own)
            mediaKind == StickerEngine.Kind.STICKER -> getString(R.string.audio_info_sticker)
            else -> getString(R.string.audio_info_none)
        }
        b.rowSync.isVisible = source !== b.chipAudioNone
        b.rowVoiceFx.isVisible = source !== b.chipAudioNone
        refreshToolDots()
    }

    private fun audioName(uri: Uri): String = if (VoiceRecorder.isVoice(uri)) getString(R.string.your_voice) else displayName(uri)

    private fun selectedVoiceFx(): VoiceFx = when (b.chipGroupVoiceFx.checkedChipId) {
        R.id.chipFxSquirrel -> VoiceFx.SQUIRREL
        R.id.chipFxDeep -> VoiceFx.DEEP
        R.id.chipFxRobot -> VoiceFx.ROBOT
        R.id.chipFxEcho -> VoiceFx.ECHO
        else -> VoiceFx.NONE
    }

    private fun setAudioSource(mute: Boolean) {
        muteAudio = mute
        editor.muted = mute
        if (audioUri != null) {
            audioUri = null
            audioDurationMs = 0L
            onAudioChanged()
        }
        updateAudioRow()
    }

    private fun setSync(ms: Long) {
        syncMs = ms.coerceIn(-SYNC_MAX_MS, SYNC_MAX_MS)
        b.tvSyncValue.text = "${if (syncMs > 0) "+" else ""}$syncMs ms"
        editor.setSync(syncMs)
        refreshToolDots()
    }

    private fun selectedSide(): Int = when {
        b.chip384.isChecked -> 384
        b.chip256.isChecked -> 256
        else -> 512
    }

    private fun selectedFps(): Int = when {
        b.chip60.isChecked -> 60
        b.chip30.isChecked -> 30
        b.chip20.isChecked -> 20
        b.chip8.isChecked -> 8
        else -> 12
    }

    private fun onFormatChanged() {
        b.tvFormatHint.text =
            getString(R.string.format_hint, selectedSide(), selectedFps())
        refreshToolDots()
    }

    private fun showCreateMenu(anchor: View) {
        val label = if (quickGroup.isEmpty()) getString(R.string.a_group) else quickGroup
        android.widget.PopupMenu(this, anchor).apply {
            menu.add(getString(R.string.create_send_to, label))
            setOnMenuItemClickListener {
                createSticker(autoSend = true)
                true
            }
            show()
        }
    }

    // ------------------------------------------------------------------ create

    private fun setupListeners() {
        b.boxPick.setOnClickListener { pickMedia.launch(arrayOf("video/*", "image/*")) }
        b.chipAudioOwn.setOnClickListener { setAudioSource(mute = false) }
        b.chipAudioNone.setOnClickListener { setAudioSource(mute = true) }
        b.chipAudioOther.setOnClickListener { pickAudio.launch(arrayOf("audio/*", "video/*")) }
        b.chipGroupVoiceFx.setOnCheckedStateChangeListener { _, _ ->
            editor.voiceFx = selectedVoiceFx()
            if (mediaUri != null) editor.play()
            refreshToolDots()
        }
        voiceRecorder = VoiceRecorder(
            this, b.btnRecordVoice,
            askPermission = { askMicrophone.launch(Manifest.permission.RECORD_AUDIO) },
            onStart = { editor.pause() },
            onRecorded = { uri ->
                onAudioPicked(uri)
                editor.play()
            },
            onProblem = { snack(it, true) }
        )
        b.btnSyncMinus.setOnClickListener { setSync(syncMs - SYNC_STEP_MS) }
        b.btnSyncPlus.setOnClickListener { setSync(syncMs + SYNC_STEP_MS) }
        b.btnSyncMinus.setOnLongClickListener { setSync(syncMs - SYNC_BIG_STEP_MS); true }
        b.btnSyncPlus.setOnLongClickListener { setSync(syncMs + SYNC_BIG_STEP_MS); true }
        b.tvSyncValue.setOnClickListener { setSync(0) }
        b.etPackName.setText(packName)
        b.etPackAuthor.setText(publisher)
        b.etPackName.doAfterTextChanged {
            packName = it?.toString()?.trim().orEmpty()
            refreshToolDots()
        }
        b.etPackAuthor.doAfterTextChanged {
            publisher = it?.toString()?.trim().orEmpty()
            refreshToolDots()
        }
        b.chipGroupSide.setOnCheckedStateChangeListener { _, _ -> onFormatChanged() }
        b.chipGroupFps.setOnCheckedStateChangeListener { _, _ -> onFormatChanged() }
        b.chipResetCrop.setOnClickListener {
            b.chipGroupFit.check(R.id.chipFill)
            editor.cropArea = editor.presetCrop(false)
            refreshToolDots()
        }
        b.btnImportSticker.setOnClickListener {
            snack(getString(R.string.pick_sticker_hint), false)
            pickSticker.launch(arrayOf("image/webp"))
        }
        b.btnChangeMedia.setOnClickListener { pickMedia.launch(arrayOf("video/*", "image/*")) }
        b.btnEditAgain.setOnClickListener { showEditor() }
        b.btnHelp.setOnClickListener { showHelpSheet() }
        b.btnRecents.setOnClickListener { showRecentsSheet() }
        // Cuadrado / Completo son atajos; al tocar el recorte a mano ninguno queda marcado.
        b.chipFill.setOnClickListener { applyCropPreset(full = false) }
        b.chipFit.setOnClickListener { applyCropPreset(full = true) }
        editor.onUserCrop = {
            b.chipGroupFit.clearCheck()
            refreshToolDots()
        }
        b.btnRotate.setOnClickListener {
            editor.cropArea = editor.cropArea.rotatedRight()
            refreshToolDots()
        }
        b.btnFlip.setOnClickListener {
            editor.cropArea = editor.cropArea.flipped()
            refreshToolDots()
        }
        b.btnDoctor.setOnClickListener { showDoctorSheet() }
        b.btnCreate.setOnClickListener { if (inResult) showEditor() else createSticker() }
        b.btnCreateSend.setOnClickListener { createSticker(autoSend = true) }
        b.btnEditorCreate.setOnClickListener { createSticker() }
        b.btnEditorCreate.setOnLongClickListener {
            b.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            showCreateMenu(it)
            true
        }
        b.btnCancelCreate.setOnClickListener {
            b.btnCancelCreate.isEnabled = false
            b.tvBusy.text = getString(R.string.canceling)
            createJob?.cancel()
        }
        b.btnSendResult.setOnClickListener { sendTo("abierto") }
        b.tvSendTarget.setOnClickListener { selectTab(1) }
        b.btnSaveResult.setOnClickListener { saveResult() }
        b.btnPlayResult.setOnClickListener { playResult() }
        b.btnOpenWhatsApp.setOnClickListener { openWhatsApp() }
        b.btnShareWebp.setOnClickListener { shareWebp() }
        b.btnSendOpen.setOnClickListener { sendTo("abierto") }
        b.btnSendSelf.setOnClickListener { sendTo("propio") }
        b.btnSendGroup.setOnClickListener { askGroupAndSend() }
        b.btnSendQuickGroup.setOnClickListener {
            if (quickGroup.isEmpty()) askGroupAndSend() else sendTo("grupo", quickGroup)
        }
        b.btnPhoneLogin.setOnClickListener { startPhoneLogin() }
    }

    private fun createSticker(autoSend: Boolean = false) {
        val uri = mediaUri ?: return snack(getString(R.string.pick_media_first), true)
        if (mediaKind == StickerEngine.Kind.VIDEO && mediaDurationMs <= 0) {
            return snack(getString(R.string.duration_failed), true)
        }
        // Sin audio aparte ni pista propia se crea igual, como sticker normal.
        val withSound = !muteAudio && (audioUri != null || (!mediaKind.audioTimeline && hasAudioTrack(uri)))

        var durationMs = (trimDurSec * 1000).roundToInt().toLong()
        if (!mediaKind.audioTimeline) {
            durationMs = min(durationMs, mediaDurationMs - (trimStartSec * 1000).toLong())
        }
        durationMs = min(durationMs, StickerEngine.MAX_ANIMATION_MS)
        if (durationMs < 300) {
            return snack(getString(R.string.clip_too_short), true)
        }

        val startMs = (trimStartSec * 1000).toLong()
        editor.pause()
        val side = selectedSide()
        val fps = selectedFps()
        val crop = editor.cropArea
        val text = stickerText()
        val voiceFx = selectedVoiceFx()

        setBusy(true, getString(R.string.processing))
        updateProgress(0.01f, getString(R.string.starting))
        DebugLog.d(
            "createSticker uri=$uri kind=$mediaKind start=${startMs}ms dur=${durationMs}ms " +
                "audio=$audioUri side=$side fps=$fps"
        )

        createJob = lifecycleScope.launch {
            try {
                val created = withContext(Dispatchers.Default) {
                    val job = coroutineContext[Job]
                    StickerEngine.create(
                        context = this@MainActivity,
                        visualUri = uri,
                        kind = mediaKind,
                        startMs = startMs,
                        durationMs = durationMs,
                        audioUri = audioUri,
                        side = side,
                        fps = fps,
                        packName = packName,
                        publisher = publisher,
                        visualWidth = mediaWidth,
                        visualHeight = mediaHeight,
                        visualRotation = mediaRotation,
                        syncMs = syncMs,
                        crop = crop,
                        withSound = withSound,
                        voiceFx = voiceFx,
                        text = text
                    ) { fraction, label ->
                        // El motor no es suspendible: cada aviso de progreso es el punto donde se para al cancelar.
                        job?.ensureActive()
                        runOnUiThread { if (job?.isActive != false) updateProgress(fraction, label) }
                    }
                }
                setBusy(false, "")
                renderResult(created)
                snack(getString(if (created.hasSound) R.string.created_sound else R.string.created_silent, kb(created.webp.size)), false)
                if (autoSend) {
                    if (quickGroup.isEmpty()) askGroupAndSend() else sendTo("grupo", quickGroup)
                }
            } catch (e: CancellationException) {
                DebugLog.d("createSticker cancelado")
                setBusy(false, "")
                snack(getString(R.string.create_canceled), false)
                throw e
            } catch (e: Exception) {
                DebugLog.e("createSticker falló", e)
                setBusy(false, "")
                showError(e.message ?: getString(R.string.create_failed))
            }
        }
    }

    private var beam: BorderBeamDrawable? = null
    private var createJob: Job? = null

    private fun setBusy(busy: Boolean, label: String) {
        // Sigue verde (no «deshabilitado» gris): no se puede pulsar y una luz recorre su borde.
        b.btnCreate.isClickable = !busy
        b.btnEditorCreate.isClickable = !busy
        if (busy) {
            val d = resources.displayMetrics.density
            beam = BorderBeamDrawable(16f * d, 2.5f * d, getColor(R.color.green_bright)).also {
                b.btnCreate.foreground = it
                it.start()
            }
        } else {
            beam?.stop()
            beam = null
            b.btnCreate.foreground = null
            if (!inResult) b.btnCreate.text = getString(R.string.create_sticker)
        }
        b.tvBusy.text = label
        b.btnCancelCreate.isEnabled = busy
        b.busyOverlay.animate().cancel()
        if (busy) {
            b.busyOverlay.visibility = View.VISIBLE
            b.busyOverlay.alpha = 0f
            b.busyOverlay.animate().alpha(1f).setDuration(180).start()
        } else {
            b.busyOverlay.animate().alpha(0f).setDuration(180).withEndAction {
                b.busyOverlay.visibility = View.GONE
                b.progressRow.visibility = View.GONE
            }.start()
        }
    }

    private fun updateProgress(fraction: Float, label: String) {
        // Mientras crea, el progreso va en el propio botón (con la luz en el borde): la barra solo para errores.
        b.progressRow.visibility = if (beam != null) View.GONE else View.VISIBLE
        b.tvStatus.setTextColor(getColor(R.color.text_muted))
        b.progress.setProgressCompat((fraction * 100).roundToInt(), true)
        b.tvStatus.text = label
        if (beam != null) b.btnCreate.text = getString(R.string.creating_pct, (fraction * 100).roundToInt())
        b.tvBusy.text = label
    }

    private fun showError(message: String) {
        b.progressRow.visibility = View.VISIBLE
        b.tvStatus.setTextColor(getColor(R.color.danger))
        b.tvStatus.text = getString(R.string.error_msg, message)
        b.progress.setProgressCompat(0, false)
        snack(message, true)
    }

    private fun renderResult(created: StickerEngine.Result, persist: Boolean = true) {
        result = created
        showResultMode()
        if (persist) {
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { RecentsStore.save(this@MainActivity, created) }
                    .onFailure { DebugLog.e("guardar reciente falló", it) }
            }
        }
        b.cardResult.visibility = View.VISIBLE
        b.cardResult.alpha = 0f
        b.cardResult.translationY = 28f
        b.cardResult.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(320)
            .setInterpolator(easing)
            .start()

        b.tvResultMeta.text =
            getString(
                R.string.result_meta, created.side, created.fps, created.frames, formatSeconds(created.durationMs / 1000f)
            ) + reductionNote(created)
        b.tvResultSizes.text = if (created.hasSound) {
            "WebP ${kb(created.webp.size)} · ${created.audioContainer.uppercase()} ${kb(created.audio.size)} · " +
                "${created.audioBitrate / 1000} kbps"
        } else {
            getString(R.string.result_silent, kb(created.webp.size))
        }

        showAnimatedPreview(created.webp)

        tiltController.recenter()
        tiltController.start()

        b.root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)

        b.creatorPane.post { b.creatorPane.smoothScrollTo(0, 0) }
        // Escucharlo nada más crearlo: animación + audio, como en WhatsApp.
        b.cardResult.postDelayed({ if (inResult && result === created) playResult() }, 450)

        try {
            val dir = getExternalFilesDir(null)
            if (dir != null) {
                java.io.File(dir, "last.webp").writeBytes(created.webp)
                if (!created.hasSound) return
                val extension = if (created.audioMime.contains("mp4")) "m4a" else "ogg"
                java.io.File(dir, "last.$extension").writeBytes(created.audio)
            }
        } catch (e: Exception) {
            DebugLog.e("export debug falló", e)
        }
    }

    /** Explica qué bajó el motor para que el sticker quepa en 1 MB (antes pasaba en silencio). */
    private fun reductionNote(created: StickerEngine.Result): String {
        val notes = StringBuilder()
        val source = created.sourceFps
        if (source != null && created.requestedFps > source) {
            notes.append("\n").append(getString(R.string.note_source_fps, source))
        }
        if (created.reduced) {
            val parts = buildList {
                if (created.fps < created.reachableFps) add("${created.reachableFps} → ${created.fps} fps")
                if (created.side < created.requestedSide) add("${created.requestedSide} → ${created.side} px")
            }
            notes.append("\n").append(getString(R.string.note_reduced, parts.joinToString(" · ")))
        }
        return notes.toString()
    }

    private fun showAnimatedPreview(bytes: ByteArray) {
        try {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
            val drawable = ImageDecoder.decodeDrawable(source)
            b.ivResult.setImageDrawable(drawable)
            if (drawable is AnimatedImageDrawable) {
                drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                drawable.start()
            }
        } catch (e: Exception) {
            b.ivResult.setImageResource(R.drawable.ic_pack)
        }
    }

    /** Reinicia la animación y reproduce el audio del sticker a la vez (vista previa de cómo sonará). */
    private fun playResult() {
        val created = result ?: return
        val drawable = b.ivResult.drawable
        if (drawable is AnimatedImageDrawable) {
            drawable.stop()
            drawable.start()
        } else {
            showAnimatedPreview(created.webp)
        }
        stopResultAudio()
        if (!created.hasSound) return
        try {
            val extension = if (created.audioMime.contains("mp4")) "m4a" else "ogg"
            val file = File(cacheDir, "preview_result.$extension").apply { writeBytes(created.audio) }
            resultPlayer = MediaPlayer().apply {
                setDataSource(file.path)
                setOnCompletionListener { stopResultAudio() }
                prepare()
                start()
            }
        } catch (e: Exception) {
            DebugLog.e("vista previa de audio falló", e)
            snack(getString(R.string.play_failed), true)
        }
    }

    private fun stopResultAudio() {
        runCatching { resultPlayer?.release() }
        resultPlayer = null
    }

    // ------------------------------------------------------------------ modos de la pantalla Crear

    /** Sin archivo: tarjeta para elegir. Con archivo: editor. */
    /** Al editar o ver el resultado la cabecera se encoge: el contenido manda (sticky/minimal header). */
    private fun setHeaderCompact(compact: Boolean) {
        if (b.headerSubtitle.isVisible != compact) return
        TransitionManager.beginDelayedTransition(b.headerBlock, AutoTransition().setDuration(220))
        b.headerEyebrow.isVisible = !compact
        b.headerSubtitle.isVisible = !compact
        b.headerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (compact) 20f else 28f)
        val d = resources.displayMetrics.density
        b.headerBlock.updatePadding(top = ((if (compact) 10 else 18) * d).toInt(), bottom = ((if (compact) 8 else 14) * d).toInt())
    }

    private fun showEditor() {
        setHeaderCompact(mediaUri != null)
        inResult = false
        stopResultAudio()
        val hasMedia = mediaUri != null
        b.cardSource.visibility = if (hasMedia) View.GONE else View.VISIBLE
        b.cardResult.visibility = View.GONE
        if (::tiltController.isInitialized) tiltController.stop()
        b.btnCreate.text = getString(R.string.create_sticker)
        showEditorChrome(hasMedia)
        b.creatorPane.post { b.creatorPane.smoothScrollTo(0, 0) }
    }

    /**
     * Editor a pantalla completa (estilo editor de vídeo): la página se oculta, «Crear» sube a la barra
     * del editor y abajo quedan el panel de la herramienta y la barra.
     */
    private fun showEditorChrome(editing: Boolean) {
        b.creatorPane.isVisible = !editing
        b.editorBox.isVisible = editing
        b.editorDock.isVisible = editing
        b.btnCreate.isVisible = !editing
        b.btnCreateSend.isVisible = !editing
        if (!editing) closeTool()
        applyKeyboardLayout()
        val d = resources.displayMetrics.density
        b.bottomBarCreate.updatePadding(
            top = ((if (editing) 6 else 12) * d).toInt(),
            bottom = ((if (editing) 10 else 16) * d).toInt()
        )
    }

    private fun showResultMode() {
        setHeaderCompact(true)
        inResult = true
        editor.pause()
        b.cardSource.visibility = View.GONE
        showEditorChrome(false)
        b.btnCreate.text = getString(R.string.back_to_edit)
        b.btnCreateSend.visibility = View.GONE
        refreshSendTarget()
    }

    /**
     * Con el teclado abierto en la pestaña WhatsApp, solo queda WhatsApp Web: la cabecera, el aviso y los
     * botones no caben y dejaban la web sin altura (se escribía en el buscador sin ver nada).
     */
    private fun applyKeyboardLayout() {
        // Editor a pantalla completa: sin la cabecera grande. Escribiendo, además sin pestañas ni línea
        // de tiempo: con el teclado abierto la vista previa necesita todo el alto que quede.
        val editing = tabIndex == 0 && b.editorBox.isVisible
        val focus = keyboardOpen && (tabIndex == 1 || editing)
        b.headerBlock.isVisible = !focus && !editing
        b.segTrack.isVisible = !focus
        b.filmstrip.isVisible = !(focus && editing)
        for (child in b.senderPane.children) {
            if (child.findViewById<View>(R.id.waWebView) == null) {
                child.isVisible = !focus && !(child === b.cardSenderHint && waLoggedIn)
            }
        }
    }

    // ------------------------------------------------------------------ zoom de WhatsApp Web

    /** Factor del usuario sobre el ajuste automático (1 = ~820 px de ancho). Se cambia pellizcando. */
    private var waZoom = 1f
    private var waZoomAppliedAt = 0L

    /**
     * Pellizcar ajusta el zoom y WhatsApp Web se reorganiza al nuevo ancho (viewport), así siempre encaja
     * sin desplazarse a los lados. Sustituye al zoom nativo del WebView, que agrandaba sin reajustar.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupWaPinchZoom() {
        // Cargada en segundo plano (Doctor, envío) la web se mide con ancho 0: al cambiar el ancho se recalcula.
        b.waWebView.addOnLayoutChangeListener { v, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol && r - l > 0 && waReady) applyWaZoom()
        }
        val detector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                // La página ya recibió el primer dedo: se cancela para que no lo tome como toque o arrastre.
                val cancel = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                b.waWebView.onTouchEvent(cancel)
                cancel.recycle()
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                waZoom = (waZoom * detector.scaleFactor).coerceIn(WA_ZOOM_MIN, WA_ZOOM_MAX)
                val now = SystemClock.uptimeMillis()
                if (now - waZoomAppliedAt > WA_ZOOM_THROTTLE_MS) {
                    waZoomAppliedAt = now
                    applyWaZoom()
                }
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                applyWaZoom()
                getSharedPreferences("wss", MODE_PRIVATE).edit().putFloat("wa_zoom", waZoom).apply()
            }
        })
        // Todo el gesto de dos dedos es nuestro hasta que se levanta el último: si el último «UP»
        // llegaba suelto a la página, dos pellizcos seguidos contaban como doble toque y la ampliaban.
        var multiTouch = false
        b.waWebView.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) multiTouch = true
            val consumed = multiTouch || detector.isInProgress
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                multiTouch = false
            }
            consumed
        }
    }

    /** 1 = WhatsApp Web maquetado a ~820 px de ancho (las dos columnas caben y se leen). */
    /** Escala nativa con la que WhatsApp Web cabe entero; el tamaño lo controla el zoom CSS. */
    private var waFitScale = 0f

    private var waLatestScale = 0f
    private val waRefit = Runnable {
        val view = b.waWebView
        val scale = waLatestScale
        if (waFitScale <= 0f || scale <= waFitScale * WA_SCALE_TOLERANCE) return@Runnable
        DebugLog.d("WhatsApp Web ampliado solo ($scale); se reencaja a $waFitScale")
        // zoomBy no hace nada con el zoom desactivado: se habilita solo para esta corrección.
        view.settings.setSupportZoom(true)
        view.zoomBy(waFitScale / scale)
        view.settings.setSupportZoom(false)
    }

    /**
     * Si el WebView se amplía solo (doble toque, foco en un campo…), vuelve a encajarlo. Se espera a que
     * la animación de zoom termine: corregir en cada paso peleaba con ella y hacía parpadear el chat.
     */
    private fun keepWaFitted(view: WebView, newScale: Float) {
        if (waFitScale <= 0f || newScale < waFitScale) {
            waFitScale = newScale
            return
        }
        waLatestScale = newScale
        view.removeCallbacks(waRefit)
        if (newScale > waFitScale * WA_SCALE_TOLERANCE) view.postDelayed(waRefit, WA_REFIT_DELAY_MS)
    }

    /**
     * WhatsApp Web se maqueta a ~820 px / zoom con <meta viewport> y el WebView lo encaja a lo ancho.
     * Antes se ampliaba la página con CSS zoom (×3): la lista virtualizada del chat medía mal las
     * posiciones y montaba y desmontaba mensajes sin parar (el chat parpadeaba).
     */
    private fun applyWaZoom() {
        if (!waReady) return
        waFitScale = 0f // cambia el ancho: el encaje se vuelve a medir
        val width = (WA_TARGET_CSS_WIDTH / waZoom).roundToInt()
        b.waWebView.evaluateJavascript(
            "(function(w){var m=document.querySelector('meta[name=viewport]');" +
                "if(!m){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m);}" +
                "var c='width='+w;if(m.content!==c)m.content=c;" +
                "document.documentElement.style.zoom='';})($width)",
            null
        )
    }

    /** Muestra a qué chat irá el sticker: el abierto en WhatsApp Web (destino «abierto»). */
    private fun refreshSendTarget() {
        val label = b.tvSendTarget
        if (!waReady) {
            label.text = getString(R.string.choose_chat)
            return
        }
        b.waWebView.evaluateJavascript(ACTIVE_CHAT_JS) { raw ->
            val name = runCatching { JSONObject(JSONTokener(raw).nextValue() as String).optString("chat") }
                .getOrDefault("")
            label.text = if (name.isNotBlank()) getString(R.string.send_target, name) else getString(R.string.no_chat_open)
        }
    }

    // ------------------------------------------------------------------ texto

    /** Estilo del texto (todo menos las palabras, que van en el campo). */
    private var textStyle = StickerText(text = "")

    /** Estado del panel Texto; null si el sticker es importado (no se recodifica). */
    private fun stickerText(): StickerText? {
        if (mediaKind == StickerEngine.Kind.STICKER) return null
        return textStyle.copy(text = b.etStickerText.text?.toString().orEmpty())
    }

    private fun updateStickerText() {
        editor.stickerText = stickerText()
        refreshToolDots()
    }

    private fun setupTextTool() {
        StickerText.Font.entries.forEach { font ->
            addChoiceChip(b.chipGroupFont, getString(font.label), font == textStyle.font) {
                textStyle = textStyle.copy(font = font)
                updateStickerText()
            }.typeface = font.typeface
        }
        StickerText.Style.entries.forEach { style ->
            addChoiceChip(b.chipGroupTextStyle, getString(style.label), style == textStyle.style) {
                textStyle = textStyle.copy(style = style)
                updateStickerText()
            }
        }
        setupTextColors()

        val pages = listOf(b.textPageEdit, b.textPageFont, b.textPageColor, b.textPageStyle)
        b.textTabs.addOnTabSelectedListener(object : com.google.android.material.tabs.TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                pages.forEachIndexed { i, page -> page.isVisible = i == tab.position }
                if (tab.position == 0) focusTextField() else hideKeyboard()
            }
            override fun onTabUnselected(tab: com.google.android.material.tabs.TabLayout.Tab) = Unit
            override fun onTabReselected(tab: com.google.android.material.tabs.TabLayout.Tab) {
                if (tab.position == 0) focusTextField()
            }
        })
        b.etStickerText.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = updateStickerText()
        })
        b.etStickerText.setOnEditorActionListener { _, _, _ ->
            hideKeyboard()
            true
        }

        // El texto se coloca con el dedo sobre la vista previa; tocarlo abre la herramienta.
        b.textOverlay.onChange = { moved ->
            textStyle = textStyle.copy(centerX = moved.centerX, centerY = moved.centerY, size = moved.size)
            b.sliderTextSize.value = moved.size.coerceIn(b.sliderTextSize.valueFrom, b.sliderTextSize.valueTo)
        }
        b.sliderTextSize.value = textStyle.size
        b.sliderTextSize.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                textStyle = textStyle.copy(size = value)
                updateStickerText()
            }
        }
        b.textOverlay.onTap = {
            if (openPanel != b.panelText) openTool(b.toolText) else selectTextTab(0)
        }
    }

    /** Chip de elección única creado desde código (letras, estilos). */
    private fun addChoiceChip(group: com.google.android.material.chip.ChipGroup, label: String, checked: Boolean, onPick: () -> Unit): Chip {
        val chip = layoutInflater.inflate(R.layout.item_font_chip, group, false) as Chip
        chip.id = View.generateViewId()
        chip.text = label
        chip.isChecked = checked
        chip.setOnCheckedChangeListener { _, on -> if (on) onPick() }
        group.addView(chip)
        return chip
    }

    private fun setupTextColors() {
        val names = listOf(
            R.string.color_white, R.string.color_black, R.string.color_yellow, R.string.color_green,
            R.string.color_red, R.string.color_blue, R.string.color_purple
        )
        val density = resources.displayMetrics.density
        val size = (34 * density).roundToInt()
        val gap = (12 * density).roundToInt()
        val swatches = StickerText.COLORS.mapIndexed { i, color ->
            View(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = gap }
                contentDescription = getString(R.string.color_cd, getString(names[i]))
                isClickable = true
                isFocusable = true
                tag = color
            }.also { b.rowTextColors.addView(it) }
        }
        fun paint() = swatches.forEach { view ->
            val color = view.tag as Int
            val selected = color == textStyle.color
            view.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(color)
                setStroke(((if (selected) 3 else 1) * density).roundToInt(), getColor(if (selected) R.color.green_bright else R.color.stroke))
            }
            view.isSelected = selected
        }
        swatches.forEach { view ->
            view.setOnClickListener {
                b.root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                textStyle = textStyle.copy(color = view.tag as Int)
                paint()
                updateStickerText()
            }
        }
        paint()
    }

    private fun selectTextTab(index: Int) {
        val tab = b.textTabs.getTabAt(index) ?: return
        if (tab.isSelected) b.textTabs.selectTab(null)
        b.textTabs.selectTab(tab)
    }

    private fun focusTextField() {
        b.etStickerText.requestFocus()
        b.etStickerText.setSelection(b.etStickerText.length())
        androidx.core.view.WindowCompat.getInsetsController(window, b.etStickerText)
            .show(androidx.core.view.WindowInsetsCompat.Type.ime())
    }

    private fun hideKeyboard() {
        b.etStickerText.clearFocus()
        androidx.core.view.WindowCompat.getInsetsController(window, b.etStickerText)
            .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
    }

    // ------------------------------------------------------------------ herramientas (estilo VSCO / CapCut)

    private lateinit var tools: List<Pair<MaterialButton, View>>
    /** Panel de la herramienta abierta; null con la barra de herramientas a la vista. */
    private var openPanel: View? = null

    private val closeToolOnBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeTool()
    }

    /** En la pestaña WhatsApp: atrás en la web y, si no hay más, a Crear (en vez de salir de la app). */
    private val leaveWhatsAppOnBack = object : androidx.activity.OnBackPressedCallback(false) {
        override fun handleOnBackPressed() =
            if (b.waWebView.canGoBack()) b.waWebView.goBack() else selectTab(0)
    }

    private fun setupTools() {
        tools = listOf(
            b.toolFrame to b.panelFrame,
            b.toolAudio to b.panelAudio,
            b.toolText to b.panelText,
            b.toolFormat to b.panelFormat,
            b.toolPack to b.panelPack
        )
        tools.forEach { (button, _) ->
            button.setOnClickListener {
                b.root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                openTool(button)
            }
        }
        onBackPressedDispatcher.addCallback(this, closeToolOnBack)
        // Después: con las dos activas manda la última añadida.
        onBackPressedDispatcher.addCallback(this, leaveWhatsAppOnBack)
        styleToolStrip(null)
    }

    /**
     * Opciones de la herramienta encima de la barra, que sigue a la vista (como CapCut): la activa se
     * convierte en una cápsula con su nombre; tocarla otra vez la cierra.
     */
    private fun openTool(button: MaterialButton) {
        val panel = tools.firstOrNull { it.first === button }?.second ?: return
        if (openPanel === panel) return closeTool()
        TransitionManager.beginDelayedTransition(b.editorDock, AutoTransition().setDuration(200))
        tools.forEach { (_, p) -> p.isVisible = p === panel }
        styleToolStrip(button)
        b.dockDetail.isVisible = true
        b.dockPanelScroll.scrollTo(0, 0)
        openPanel = panel
        closeToolOnBack.isEnabled = true

        val texting = panel === b.panelText
        b.textOverlay.editing = texting
        updateOrientTools()
        if (texting) selectTextTab(if (b.etStickerText.text.isNullOrBlank()) 0 else b.textTabs.selectedTabPosition.coerceAtLeast(0))
    }

    private fun closeTool() {
        if (openPanel == null) return
        if (openPanel === b.panelText) hideKeyboard()
        TransitionManager.beginDelayedTransition(b.editorDock, AutoTransition().setDuration(200))
        b.dockDetail.isVisible = false
        styleToolStrip(null)
        openPanel = null
        closeToolOnBack.isEnabled = false
        b.textOverlay.editing = false
        updateOrientTools()
    }

    /**
     * Barra en reposo: todas con icono y nombre debajo. Con una abierta: esa crece en cápsula (icono y
     * nombre en línea, con la lupa de cristal) y las demás quedan solo en icono.
     */
    private fun styleToolStrip(active: MaterialButton?) {
        val density = resources.displayMetrics.density
        val idle = android.content.res.ColorStateList.valueOf(getColor(R.color.text_muted))
        val lit = android.content.res.ColorStateList.valueOf(
            getColor(if (b.toolBarGlass.tintsSelection) R.color.text else R.color.green_bright)
        )
        tools.forEach { (button, _) ->
            val label = button.tag as? String ?: button.text.toString().also { button.tag = it }
            val params = button.layoutParams as LinearLayout.LayoutParams
            when {
                active == null -> {
                    button.text = label
                    button.iconGravity = MaterialButton.ICON_GRAVITY_TOP
                    button.iconPadding = (2 * density).roundToInt()
                    button.textSize = 11f
                    params.weight = 1f
                }
                button === active -> {
                    button.text = label
                    button.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                    button.iconPadding = (6 * density).roundToInt()
                    button.textSize = 13f
                    params.weight = ACTIVE_TOOL_WEIGHT
                }
                else -> {
                    button.text = ""
                    button.iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
                    button.iconPadding = 0
                    params.weight = 1f
                }
            }
            button.layoutParams = params
            val tint = if (button === active) lit else idle
            button.setTextColor(tint)
            button.iconTint = tint
        }
        if (active == null) {
            b.toolBarGlass.clearSelection()
        } else {
            // En cuanto la fila se maqueta con los nuevos anchos, la lupa se desliza hasta la cápsula.
            b.toolBar.doOnNextLayout { b.toolBarGlass.select(active, animate = true) }
        }
        b.toolBar.post { refreshToolDots() }
    }

    /** Girar y voltear flotan sobre el vídeo solo con Encuadre abierto (y nunca en un sticker importado). */
    private fun updateOrientTools() {
        b.orientTools.isVisible = openPanel === b.panelFrame && mediaKind != StickerEngine.Kind.STICKER
    }

    /** Punto verde en las herramientas con cambios respecto a lo de serie. */
    private fun refreshToolDots() {
        if (!::tools.isInitialized || mediaUri == null) return
        setToolDot(b.toolFrame, editor.cropArea != editor.presetCrop(false))
        setToolDot(b.toolAudio, audioUri != null || muteAudio || syncMs != 0L || selectedVoiceFx() != VoiceFx.NONE)
        setToolDot(b.toolText, !b.etStickerText.text.isNullOrBlank())
        setToolDot(b.toolFormat, !b.chip512.isChecked || !b.chip12.isChecked)
        setToolDot(b.toolPack, packName.isNotBlank() || publisher.isNotBlank())
    }

    private fun setToolDot(button: MaterialButton, on: Boolean) {
        button.overlay.clear()
        // La cápsula de la herramienta abierta ya destaca: sin punto.
        if (!on || button.iconGravity == MaterialButton.ICON_GRAVITY_TEXT_START && button.text.isNotEmpty()) return
        if (button.width == 0) {
            button.post { setToolDot(button, on) }
            return
        }
        val density = resources.displayMetrics.density
        val size = (6 * density).roundToInt()
        val left = button.width / 2 + (10 * density).roundToInt()
        // Icono arriba (en reposo) o centrado (solo icono, con otra herramienta abierta).
        val top = if (button.iconGravity == MaterialButton.ICON_GRAVITY_TOP) (10 * density).roundToInt()
        else button.height / 2 - (14 * density).roundToInt()
        button.overlay.add(android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(getColor(R.color.green_bright))
            setBounds(left, top, left + size, top + size)
        })
    }

    // ------------------------------------------------------------------ save

    private fun saveResult() {
        val created = result ?: return snack(getString(R.string.create_first_error), true)
        try {
            val folder = "${Environment.DIRECTORY_DOWNLOADS}/Sound Stickers"
            val base = "sticker_${System.currentTimeMillis()}"
            writeDownload("$base.webp", "image/webp", created.webp, folder)
            if (created.hasSound) {
                val extension = if (created.audioMime.contains("mp4")) "m4a" else "ogg"
                writeDownload("$base.$extension", created.audioMime, created.audio, folder)
            }
            snack(getString(R.string.saved), false)
        } catch (e: Exception) {
            snack(getString(R.string.save_failed, e.message.orEmpty()), true)
        }
    }

    private fun writeDownload(name: String, mime: String, bytes: ByteArray, relativePath: String) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException(getString(R.string.no_downloads))
        resolver.openOutputStream(uri)?.use { it.write(bytes) }
            ?: throw IllegalStateException(getString(R.string.write_failed))
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }

    // ------------------------------------------------------------------ share / nativo

    private fun openWhatsApp() {
        for (pkg in listOf("com.whatsapp", "com.whatsapp.w4b")) {
            val intent = packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                try {
                    startActivity(intent)
                    return
                } catch (e: Exception) { /* siguiente paquete */ }
            }
        }
        snack(getString(R.string.wa_missing), true)
    }

    private fun shareWebp() {
        val created = result ?: return snack(getString(R.string.create_first_error), true)
        try {
            val dir = File(cacheDir, "shared").apply { mkdirs() }
            val file = File(dir, "sticker_${System.currentTimeMillis()}.webp")
            file.writeBytes(created.webp)
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "image/webp"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("sticker", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.share_title)))
        } catch (e: Exception) {
            DebugLog.e("shareWebp falló", e)
            snack(getString(R.string.share_failed, e.message.orEmpty()), true)
        }
    }

    // ------------------------------------------------------------------ send

    private fun sendTo(destination: String, groupName: String? = null) {
        DebugLog.d("sendTo destino=$destination hayResultado=${result != null}")
        val created = result ?: return snack(
            if (mediaUri != null) getString(R.string.tap_create_first) else getString(R.string.create_first_error),
            true
        )
        // Recientes de antes del límite: WhatsApp los dejaría colgados en el chat.
        if (created.durationMs > StickerEngine.MAX_ANIMATION_MS) {
            return snack(getString(R.string.sticker_too_long), true)
        }
        val config = JSONObject().apply {
            put("destino", destination)
            put("lang", getString(R.string.lang_code))
            put("forward", b.swForward.isChecked)
            put("side", created.side)
            put("animated", created.animated)
            put("seconds", created.seconds)
            put("audioMime", created.audioMime)
            if (groupName != null) put("grupo", groupName)
        }
        pending = PendingSticker(
            webp = created.webp,
            audio = created.audio,
            audioMime = created.audioMime,
            seconds = created.seconds,
            side = created.side,
            animated = created.animated,
            frames = created.frames
        )
        pendingConfig = config
        selectTab(1)
        ensureWhatsAppLoaded()
        if (waReady) {
            injectNow()
        } else {
            setSenderStatus(getString(R.string.loading_wa), false)
        }
    }

    private fun injectNow() {
        if (sending) return
        val sticker = pending ?: return
        val config = pendingConfig ?: return
        if (!waReady) return
        sending = true
        pending = null
        pendingConfig = null
        setSenderStatus(getString(R.string.sending), false)
        b.btnSendOpen.isEnabled = false
        b.btnSendSelf.isEnabled = false
        b.btnSendGroup.isEnabled = false
        SenderInjector.send(b.waWebView, assets, sticker, config.toString())
        b.waWebView.postDelayed({
            if (sending) {
                sending = false
                setSenderStatus(getString(R.string.no_answer), true)
                b.btnSendOpen.isEnabled = true
                b.btnSendSelf.isEnabled = true
                b.btnSendGroup.isEnabled = true
            }
        }, 90000)
    }

    private fun startPhoneLogin() {
        if (!waReady) return snack(getString(R.string.wait_wa), true)
        val js = """
            (function(){
              var nodes = document.querySelectorAll('a,button,span,div');
              var best = null;
              var bestLength = 999999;
              for (var i = 0; i < nodes.length; i++) {
                var text = (nodes[i].textContent || '').toLowerCase();
                if (/n[uú]mero de tel[eé]fon[oe]|phone number|n[uú]mero de telem[oó]vel|num[eé]ro de t[eé]l[eé]phone|numero di telefono|telefonnummer/.test(text)) {
                  if (text.length < bestLength) {
                    best = nodes[i];
                    bestLength = text.length;
                  }
                }
              }
              if (best) {
                best.click();
                return 'ok:' + best.tagName + ':' + bestLength;
              }
              return 'not-found';
            })()
        """.trimIndent()
        b.waWebView.evaluateJavascript(js) { result ->
            DebugLog.d("phoneLogin: $result")
            val ok = result.contains("ok")
            setSenderStatus(
                if (ok) getString(R.string.code_where)
                else getString(R.string.phone_link_missing),
                !ok
            )
            if (ok) {
                b.waWebView.postDelayed({
                    b.waWebView.evaluateJavascript(
                        "(function(){var i=document.querySelector('input');if(i){i.focus();return 'focused';}return 'no-input';})()",
                        null
                    )
                }, 1800)
            }
        }
    }

    private fun askGroupAndSend() {
        if (result == null) return snack(getString(R.string.create_first_error), true)
        val input = EditText(this).apply {
            hint = getString(R.string.group_name_hint)
            setText(quickGroup)
            setSelectAllOnFocus(true)
            setPadding(48, 32, 48, 16)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.send_group))
            .setMessage(getString(R.string.group_dialog_body))
            .setView(input)
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.send)) { _, _ ->
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    snack(getString(R.string.group_name_missing), true)
                } else {
                    quickGroup = name
                    getSharedPreferences("wss", MODE_PRIVATE)
                        .edit()
                        .putString("quick_group", name)
                        .apply()
                    updateQuickGroupButton()
                    sendTo("grupo", name)
                }
            }
            .show()
    }

    /** Con sesión iniciada sobra el aviso de «Usar código de teléfono»: WhatsApp Web gana ese alto. */
    private var waLoggedIn = false

    private fun watchWaSession(view: WebView, attempt: Int) {
        view.evaluateJavascript("!!document.querySelector('#pane-side')") { raw ->
            val loggedIn = raw == "true"
            if (loggedIn != waLoggedIn) {
                waLoggedIn = loggedIn
                b.cardSenderHint.isVisible = !loggedIn && !(keyboardOpen && tabIndex == 1)
            }
            // Sin pisar los mensajes de un envío en curso.
            if (!sending) when {
                loggedIn -> showSenderStatus(getString(R.string.wa_linked_ready), R.color.green_bright)
                // La sesión puede tardar ~10 s en aparecer al abrir: no avisar antes de tiempo.
                attempt >= 8 -> showSenderStatus(getString(R.string.wa_not_linked), R.color.amber)
            }
            if (!loggedIn && attempt < WA_SESSION_CHECKS) view.postDelayed({ watchWaSession(view, attempt + 1) }, 2000)
        }
    }

    private fun setSenderStatus(text: String, isError: Boolean) =
        showSenderStatus(text, if (isError) R.color.danger else R.color.text_muted)

    private fun showSenderStatus(text: String, colorRes: Int) {
        val color = getColor(colorRes)
        b.tvSenderStatus.text = text
        b.tvSenderStatus.setTextColor(color)
        androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(
            b.tvSenderStatus, android.content.res.ColorStateList.valueOf(color)
        )
    }

    inner class WssBridge {
        @JavascriptInterface
        fun post(payload: String) {
            runOnUiThread {
                try {
                    val json = JSONObject(payload)
                    val level = json.optString("level")
                    val message = json.optString("msg")
                    // Al log, sin nombres de chats ni grupos.
                    DebugLog.d("sender $level: ${message.replace(QUOTED_NAME, "«…»").take(120)}")
                    if (message.isNotEmpty()) setSenderStatus(message, level == "error")
                    when (level) {
                        "done" -> {
                            sending = false
                            b.btnSendOpen.isEnabled = true
                            b.btnSendSelf.isEnabled = true
                            b.btnSendGroup.isEnabled = true
                            snack(getString(R.string.sent), false, getString(R.string.open)) { openWhatsApp() }
                            maybeAskSupport()
                        }
                        "error" -> {
                            sending = false
                            b.btnSendOpen.isEnabled = true
                            b.btnSendSelf.isEnabled = true
                            b.btnSendGroup.isEnabled = true
                            snack(message, true)
                        }
                        "ok" -> snack(message, false)
                    }
                } catch (e: Exception) { /* mensaje no JSON */ }
            }
        }
    }

    // ------------------------------------------------------------------ webview

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val web = b.waWebView
        with(web.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            userAgentString = DESKTOP_UA
            // Ancho de maquetación por <meta viewport> (ver applyWaZoom) y la vista encaja ese ancho.
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false // el pellizco lo gestiona setupWaPinchZoom (reajusta en vez de agrandar)
            displayZoomControls = false
            setSupportZoom(false)
            setSupportMultipleWindows(false)
            allowFileAccess = false
            allowContentAccess = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        // Que el renderer no baje de prioridad al pasar a segundo plano (vinculación, envíos).
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)

        web.addJavascriptInterface(WssBridge(), "WssBridge")

        web.webViewClient = object : WebViewClient() {
            override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) {
                keepWaFitted(view, newScale)
            }

            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                showSkeleton()
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (!url.startsWith("https://web.whatsapp.com")) return // p. ej. about:blank al limpiar
                @Suppress("DEPRECATION")
                if (waFitScale <= 0f) waFitScale = view.scale
                waReady = true
                applyWaZoom()
                hideSkeleton()
                setSenderStatus(getString(R.string.checking_session), false)
                watchWaSession(view, 0)
                if (pending != null && pendingConfig != null) {
                    view.postDelayed({ injectNow() }, 1800)
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean {
                return !request.url.toString().startsWith("https://web.whatsapp.com")
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = params.acceptTypes?.firstOrNull { it.isNotBlank() } ?: "*/*"
                    putExtra(
                        Intent.EXTRA_ALLOW_MULTIPLE,
                        params.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                    )
                }
                return try {
                    fileChooser.launch(intent)
                    true
                } catch (e: Exception) {
                    filePathCallback = null
                    false
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                // El micrófono de la app es solo para grabar tu voz: la página nunca lo recibe.
                val allowed = request.resources.filter { it != PermissionRequest.RESOURCE_AUDIO_CAPTURE }
                if (allowed.isEmpty()) request.deny() else request.grant(allowed.toTypedArray())
            }
        }
    }

    private fun ensureWhatsAppLoaded() {
        if (waLoaded) return
        waLoaded = true
        showSkeleton()
        b.waWebView.loadUrl("https://web.whatsapp.com/")
    }

    /** Borra cookies y almacenamiento de WhatsApp Web (incluida la sesión) y lo vuelve a cargar limpio. */
    private fun clearWhatsAppWeb(onDone: () -> Unit) {
        waReady = false
        waLoggedIn = false
        b.cardSenderHint.isVisible = true
        b.waWebView.loadUrl("about:blank")
        WebStorage.getInstance().deleteAllData()
        b.waWebView.clearCache(true)
        CookieManager.getInstance().removeAllCookies {
            CookieManager.getInstance().flush()
            waLoaded = false
            ensureWhatsAppLoaded()
            DebugLog.d("WhatsApp Web: datos borrados y recargado")
            onDone()
        }
    }

    private fun confirmUnlink() {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.unlink_wa))
            .setMessage(
                getString(R.string.unlink_body)
            )
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.unlink)) { _, _ -> unlinkWhatsApp() }
            .show()
    }

    /**
     * Intenta cerrar sesión desde WhatsApp Web (así desaparece de «Dispositivos vinculados» del móvil)
     * y, lo consiga o no, borra la sesión guardada en la app.
     */
    private fun unlinkWhatsApp() {
        val loggedOutMessage = getString(R.string.unlinked)
        val fallbackMessage =
            getString(R.string.unlinked_local)
        if (!waReady) {
            clearWhatsAppWeb { snack(fallbackMessage, false) }
            return
        }
        snack(getString(R.string.unlinking), false)
        b.waWebView.evaluateJavascript(LOGOUT_JS) { DebugLog.d("desvincular: $it") }
        var checks = 0
        val check = object : Runnable {
            override fun run() {
                b.waWebView.evaluateJavascript(LOGGED_OUT_JS) { raw ->
                    checks++
                    val loggedOut = raw == "true"
                    if (loggedOut || checks >= UNLINK_CHECKS) {
                        DebugLog.d("desvincular: sesión cerrada en WhatsApp Web=$loggedOut")
                        clearWhatsAppWeb { snack(if (loggedOut) loggedOutMessage else fallbackMessage, !loggedOut) }
                    } else {
                        b.waWebView.postDelayed(this, 500)
                    }
                }
            }
        }
        b.waWebView.postDelayed(check, 800)
    }

    // ------------------------------------------------------------------ sheets

    private fun showHelpSheet() {
        val sheet = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_help, null)
        sheet.setContentView(view)
        view.findViewById<View>(R.id.btnCloseHelp).setOnClickListener { sheet.dismiss() }
        view.findViewById<View>(R.id.btnReplayIntro).setOnClickListener {
            sheet.dismiss()
            onboarding().show(startAtLink = true)
        }
        view.findViewById<View>(R.id.btnUnlinkHelp).setOnClickListener {
            sheet.dismiss()
            confirmUnlink()
        }
        bindSupportRows(view) { sheet.dismiss() }
        val updates = view.findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.swUpdates)
        updates.isChecked = UpdateChecker.isEnabled(this)
        updates.setOnCheckedChangeListener { _, on -> UpdateChecker.setEnabled(this, on) }
        val tech = view.findViewById<View>(R.id.tvTech)
        val techRow = view.findViewById<TextView>(R.id.rowTech)
        techRow.setOnClickListener {
            tech.visibility = if (tech.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        val versionLabel = view.findViewById<TextView>(R.id.tvVersion)
        versionLabel.text = getString(R.string.version, installedVersion)
        val checkButton = view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnCheckUpdates)
        checkButton.setOnClickListener {
            checkButton.isEnabled = false
            checkButton.text = getString(R.string.searching)
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) { UpdateChecker.checkNow(this@MainActivity, installedVersion) }
                checkButton.isEnabled = true
                checkButton.text = getString(R.string.check_updates)
                when (result) {
                    is UpdateChecker.CheckResult.Available -> {
                        sheet.dismiss()
                        showUpdateSheet(result.update)
                    }
                    // La respuesta va en la propia hoja: un snackbar quedaría detrás de ella.
                    is UpdateChecker.CheckResult.UpToDate -> versionLabel.apply {
                        text = getString(R.string.up_to_date, installedVersion)
                        setTextColor(getColor(R.color.green_bright))
                    }
                    UpdateChecker.CheckResult.Failed -> versionLabel.apply {
                        text = getString(R.string.github_failed)
                        setTextColor(getColor(R.color.danger))
                    }
                }
            }
        }
        sheet.show()
    }

    private fun bindSupportRows(root: View, onOpen: () -> Unit) {
        root.findViewById<View>(R.id.btnTiktok).setOnClickListener { onOpen(); openUrl(TIKTOK_URL) }
        root.findViewById<View>(R.id.btnStar).setOnClickListener { onOpen(); openUrl(GITHUB_URL) }
    }

    /** Tras el tercer envío correcto, una sola vez, pide seguir en TikTok o dar estrella. */
    private fun maybeAskSupport() {
        val prefs = getSharedPreferences("wss", MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SUPPORT_ASKED, false)) return
        val sent = prefs.getInt(KEY_SENT_OK, 0) + 1
        val ask = sent >= SUPPORT_ASK_AFTER_SENDS
        prefs.edit().putInt(KEY_SENT_OK, sent).putBoolean(KEY_SUPPORT_ASKED, ask).apply()
        if (!ask) return
        // Tras el aviso de «Sticker enviado», para no taparlo.
        b.root.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            val sheet = BottomSheetDialog(this)
            val view = layoutInflater.inflate(R.layout.sheet_support, null)
            sheet.setContentView(view)
            bindSupportRows(view) { sheet.dismiss() }
            view.findViewById<View>(R.id.btnSupportLater).setOnClickListener { sheet.dismiss() }
            sheet.show()
        }, SUPPORT_ASK_DELAY_MS)
    }

    private fun showRecentsSheet() {
        val sheet = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_recents, null)
        sheet.setContentView(view)
        val container = view.findViewById<LinearLayout>(R.id.recentsContainer)
        val empty = view.findViewById<TextView>(R.id.tvRecentsEmpty)
        view.findViewById<View>(R.id.btnCloseRecents).setOnClickListener { sheet.dismiss() }

        fun populate() {
            container.removeAllViews()
            val entries = RecentsStore.list(this)
            empty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
            for (entry in entries) {
                val row = layoutInflater.inflate(R.layout.item_recent, container, false)
                val thumb = row.findViewById<ImageView>(R.id.ivRecentThumb)
                try {
                    val source = ImageDecoder.createSource(ByteBuffer.wrap(entry.webp.readBytes()))
                    thumb.setImageDrawable(ImageDecoder.decodeDrawable(source))
                } catch (e: Exception) {
                    thumb.setImageResource(R.drawable.ic_pack)
                }
                row.findViewById<TextView>(R.id.tvRecentMeta).text =
                    "${entry.side}×${entry.side} · ${formatSeconds(entry.durationMs / 1000f)}" +
                        " · " + if (entry.animated) getString(R.string.frames_suffix, entry.frames) else getString(R.string.still)
                row.findViewById<TextView>(R.id.tvRecentSub).text =
                    if (entry.hasSound) "${entry.audioContainer.uppercase()} · ${entry.seconds}s" else getString(R.string.no_sound)
                row.findViewById<MaterialButton>(R.id.btnReenviar).setOnClickListener {
                    renderResult(RecentsStore.toResult(entry), persist = false)
                    selectTab(0)
                    sheet.dismiss()
                    snack(getString(R.string.ready_resend), false)
                }
                row.findViewById<MaterialButton>(R.id.btnBorrar).setOnClickListener {
                    val isCurrent = runCatching { result?.webp?.contentEquals(entry.webp.readBytes()) == true }
                        .getOrDefault(false)
                    RecentsStore.delete(this, entry.id)
                    if (isCurrent) {
                        result = null
                        stopResultAudio()
                        if (inResult) showEditor()
                    }
                    populate()
                }
                container.addView(row)
            }
        }

        populate()
        sheet.show()
    }

    private val doctorJs = """
        (function(){
          function has(name){ try { return !!(window.require && window.require(name)); } catch(e){ return false; } }
          function prop(name){ try { return window.require("WAWebABProps").getABPropConfigValue(name) === true; } catch(e){ return false; } }
          var loggedIn = false;
          try {
            var U = window.require("WAWebUserPrefsMeUser");
            var me = (U.getMaybeMeUser && U.getMaybeMeUser()) || (U.getMe && U.getMe()) || null;
            loggedIn = !!me;
          } catch(e){}
          if (!loggedIn) { try { loggedIn = !!document.querySelector('#pane-side, [data-icon="chat"], [aria-label="Lista de chats"]'); } catch(e){} }
          var mods = ["WAWebABProps","WAWebSoundStickerUtils","WAWebMediaPrep","WAWebUploadManagerMainThread","WAWebChatCollection","WAWebMediaOpaqueData","WAWebAck"];
          var m = {}; for (var i=0;i<mods.length;i++) m[mods[i]] = has(mods[i]);
          var props = ["sound_stickers_consumption_enabled","sound_stickers_creation_enabled","sound_stickers_audio_playing_enabled"];
          var p = {}; for (var j=0;j<props.length;j++) p[props[j]] = prop(props[j]);
          return JSON.stringify({
            url: location.href,
            requireReady: typeof window.require === "function",
            loggedIn: loggedIn,
            modules: m,
            abProps: p
          });
        })();
    """.trimIndent()

    private fun showDoctorSheet() {
        val sheet = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_doctor, null)
        sheet.setContentView(view)
        val title = view.findViewById<TextView>(R.id.tvDoctorTitle)
        val summary = view.findViewById<TextView>(R.id.tvDoctorSummary)
        val icon = view.findViewById<ImageView>(R.id.ivDoctorIcon)
        val container = view.findViewById<LinearLayout>(R.id.doctorContainer)
        val details = view.findViewById<View>(R.id.doctorDetails)
        view.findViewById<View>(R.id.rowDoctorDetails).setOnClickListener {
            details.visibility = if (details.isVisible) View.GONE else View.VISIBLE
        }

        /** El veredicto, en grande y en lenguaje normal. */
        fun verdict(iconRes: Int, colorRes: Int, heading: String, text: String) {
            icon.setImageResource(iconRes)
            icon.imageTintList = android.content.res.ColorStateList.valueOf(getColor(colorRes))
            title.text = heading
            summary.text = text
        }

        /** ✓ listo · ○ aún sin cargar (normal: el envío lo resuelve) · ✗ problema real. */
        fun row(label: String, ok: Boolean, detail: String = "", blocking: Boolean = false) {
            val tv = TextView(this)
            val mark = when { ok -> "✓"; blocking -> "✗"; else -> "○" }
            tv.text = "$mark  $label" + if (detail.isNotEmpty()) "  ·  $detail" else ""
            tv.setTextColor(getColor(when { ok -> R.color.green_bright; blocking -> R.color.danger; else -> R.color.text_muted }))
            tv.textSize = 13f
            tv.setPadding(0, 8, 0, 8)
            container.addView(tv)
        }

        // Al abrir en frío WhatsApp Web aún está cargando: reintentar solos antes de dar veredicto.
        val retryMs = 2000L
        val maxLoadAttempts = 15   // ~30 s esperando window.require
        // Al reabrir la app la sesión tarda ~10 s en aparecer: antes de eso no se puede decir «falta vincular».
        val maxSessionAttempts = 10 // ~20 s extra
        var generation = 0
        sheet.setOnDismissListener { generation++ }

        fun run(attempt: Int = 0, myGeneration: Int = ++generation) {
            if (myGeneration != generation || !sheet.isShowing && attempt > 0) return
            if (attempt == 0) {
                verdict(R.drawable.ic_info, R.color.text_muted, getString(R.string.checking), getString(R.string.doctor_checking_body))
                container.removeAllViews()
            }
            ensureWhatsAppLoaded()
            b.waWebView.evaluateJavascript(doctorJs) { raw ->
                if (myGeneration != generation) return@evaluateJavascript
                val json = try {
                    JSONObject(JSONTokener(raw).nextValue() as? String ?: "{}")
                } catch (e: Exception) {
                    JSONObject()
                }
                val requireReady = json.optBoolean("requireReady", false)
                val loggedIn = json.optBoolean("loggedIn", false)
                val stillLoading = !requireReady && attempt < maxLoadAttempts
                val sessionPending = requireReady && !loggedIn && attempt < maxSessionAttempts
                if (stillLoading || sessionPending) {
                    summary.text = (if (stillLoading) getString(R.string.loading_wa) else getString(R.string.checking_session)) +
                        " (${(attempt + 1) * retryMs / 1000} s)"
                    b.waWebView.postDelayed({ run(attempt + 1, myGeneration) }, retryMs)
                    return@evaluateJavascript
                }
                container.removeAllViews()
                if (!requireReady) {
                    verdict(R.drawable.ic_close, R.color.danger, getString(R.string.wa_not_loading),
                        getString(R.string.check_internet))
                    row(getString(R.string.row_wa_loaded), false, getString(R.string.no_require), blocking = true)
                    return@evaluateJavascript
                }
                row(getString(R.string.row_session), loggedIn, if (loggedIn) "" else getString(R.string.link_wa_web), blocking = true)
                row(getString(R.string.row_modules), true)

                val modules = json.optJSONObject("modules") ?: JSONObject()
                for (name in modules.keys()) row(name, modules.optBoolean(name), if (modules.optBoolean(name)) "" else getString(R.string.loads_on_send))

                val props = json.optJSONObject("abProps") ?: JSONObject()
                for (name in props.keys()) {
                    row(name, props.optBoolean(name), if (props.optBoolean(name)) getString(R.string.prop_on) else getString(R.string.enables_on_send))
                }

                if (loggedIn) {
                    verdict(R.drawable.ic_check, R.color.green_bright, getString(R.string.all_ready),
                        getString(R.string.all_ready_body))
                } else {
                    verdict(R.drawable.ic_link, R.color.amber, getString(R.string.need_link),
                        getString(R.string.need_link_body))
                }
            }
        }

        view.findViewById<View>(R.id.btnRetryDoctor).setOnClickListener { run() }
        view.findViewById<View>(R.id.btnCloseDoctor).setOnClickListener { sheet.dismiss() }
        view.findViewById<View>(R.id.btnUnlinkDoctor).setOnClickListener {
            sheet.dismiss()
            confirmUnlink()
        }
        view.findViewById<View>(R.id.btnCopyLog).setOnClickListener {
            try {
                val dir = getExternalFilesDir(null) ?: filesDir
                val log = java.io.File(dir, "debug.log")
                val text = if (log.exists()) log.readText() else getString(R.string.log_empty)
                val clip = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                clip.setPrimaryClip(ClipData.newPlainText("Sound Stickers log", text))
                snack(getString(R.string.log_copied), false)
            } catch (e: Exception) {
                snack(getString(R.string.log_copy_failed), true)
            }
        }

        sheet.show()
        run()
    }

    // ------------------------------------------------------------------ utils

    private fun hasAudioTrack(uri: Uri): Boolean {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(this, uri, null)
            (0 until extractor.trackCount).any { index ->
                extractor.getTrackFormat(index)
                    .getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            }
        } catch (e: Exception) {
            false
        } finally {
            extractor.release()
        }
    }

    private fun displayName(uri: Uri): String {
        var name: String? = null
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) name = cursor.getString(0)
                }
        } catch (e: Exception) { /* usar fallback */ }
        return name ?: uri.lastPathSegment?.substringAfterLast('/') ?: getString(R.string.file)
    }

    private fun kb(bytes: Int): String =
        if (bytes >= 1024 * 1024) String.format(Locale.getDefault(), "%.2f MB", bytes / 1048576f)
        else "${max(1, bytes / 1024)} KB"

    private fun formatSeconds(value: Float): String =
        String.format(Locale.getDefault(), "%.1f s", value)

    private fun formatClock(value: Float): String {
        val total = value.roundToInt()
        return String.format(Locale.getDefault(), "%d:%02d", total / 60, total % 60)
    }

    private fun snack(message: String, error: Boolean, actionLabel: String? = null, action: (() -> Unit)? = null) {
        val bar = Snackbar.make(b.root, message, Snackbar.LENGTH_LONG)
        // Toast en píldora de cristal, flotando sobre la barra inferior.
        val d = resources.displayMetrics.density
        bar.view.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 22f * d
            setColor(getColor(if (error) R.color.danger else R.color.surface_3))
            setStroke((1 * d).toInt(), getColor(R.color.glass_stroke))
        }
        // Material 3 tiñe el fondo con su color claro «inverse surface» y tapaba la píldora oscura.
        bar.view.backgroundTintList = null
        bar.setTextColor(getColor(if (error) R.color.on_green else R.color.text))
        if (actionLabel != null && action != null) {
            bar.setAction(actionLabel) { action() }
            bar.setActionTextColor(getColor(if (error) R.color.on_green else R.color.green_bright))
        }
        bar.setTextMaxLines(3)
        (bar.view.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let {
            it.leftMargin = (20 * d).toInt(); it.rightMargin = (20 * d).toInt()
            bar.view.layoutParams = it
        }
        if (tabIndex == 0 && b.bottomBarCreate.isVisible) bar.anchorView = b.bottomBarCreate
        bar.show()
    }

    override fun onResume() {
        super.onResume()
        if (::tiltController.isInitialized && inResult && tabIndex == 0) {
            tiltController.start()
        }
    }

    override fun onPause() {
        if (::tiltController.isInitialized) tiltController.stop()
        if (::voiceRecorder.isInitialized) voiceRecorder.stop()
        if (::editor.isInitialized) editor.pause()
        stopResultAudio()
        super.onPause()
    }

    override fun onDestroy() {
        if (::tiltController.isInitialized) tiltController.stop()
        if (::editor.isInitialized) editor.release()
        stopResultAudio()
        try {
            b.waWebView.removeJavascriptInterface("WssBridge")
            b.waWebView.destroy()
        } catch (e: Exception) { /* ya destruido */ }
        super.onDestroy()
    }

    companion object {
        private const val ACTIVE_TOOL_WEIGHT = 2.2f
        private const val SYNC_STEP_MS = 10L
        private const val SYNC_BIG_STEP_MS = 50L
        private const val SYNC_MAX_MS = 200L
        private const val TIKTOK_URL = "https://www.tiktok.com/@codexenmarcha"
        private const val GITHUB_URL = "https://github.com/LuigiFz/wa-sound-stickers-android"
        /** Lo que sender.js pone entre comillas es el nombre de un grupo: no va al log. */
        private val QUOTED_NAME = Regex("[«“].*[»”]")
        private const val KEY_SENT_OK = "sent_ok"
        private const val KEY_SUPPORT_ASKED = "support_asked"
        private const val SUPPORT_ASK_AFTER_SENDS = 3
        private const val SUPPORT_ASK_DELAY_MS = 2500L
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private const val UNLINK_CHECKS = 16 // ~8 s esperando a que WhatsApp Web cierre sesión
        /** Ancho (px CSS) al que se maqueta WhatsApp Web con zoom 1: medido en el dispositivo. */
        private const val WA_TARGET_CSS_WIDTH = 820
        private const val WA_ZOOM_MIN = 0.6f
        private const val WA_ZOOM_MAX = 1.8f
        private const val WA_ZOOM_THROTTLE_MS = 80L
        /** Margen antes de considerar que el WebView se amplió por su cuenta. */
        private const val WA_REFIT_DELAY_MS = 250L
        private const val WA_SCALE_TOLERANCE = 1.05f
        /** Cada 2 s durante ~2 min mientras no haya sesión (p. ej. vinculando). */
        private const val WA_SESSION_CHECKS = 60

        /**
         * Cierra sesión como lo haría el usuario: «Cerrar sesión» del menú o de Ajustes, y la confirmación.
         * Por texto/aria-label, igual que la vinculación (los selectores internos cambian a menudo).
         */
        private const val LOGOUT_JS = """
            (function(){
              var LOGOUT = /^\s*(cerrar sesi[oó]n|log ?out|desconectar|sair)\s*$/i;
              function sleep(ms){ return new Promise(function(r){ setTimeout(r, ms); }); }
              function find(re, root){
                var n = (root || document).querySelectorAll('[role=button],button,[role=menuitem],li,div[tabindex],span[data-icon]');
                for (var i = 0; i < n.length; i++) {
                  var t = (n[i].getAttribute('aria-label') || n[i].textContent || '').trim();
                  if (re.test(t)) return n[i];
                }
                return null;
              }
              (async function(){
                try {
                  var item = find(LOGOUT);
                  if (!item) { var menu = find(/^(men[uú]|m[aá]s opciones|mais op[cç][oõ]es|more options)$/i); if (menu) { menu.click(); await sleep(700); item = find(LOGOUT); } }
                  if (!item) { var settings = find(/^(ajustes|configuraci[oó]n|configura[cç][oõ]es|settings)$/i); if (settings) { settings.click(); await sleep(900); item = find(LOGOUT); } }
                  if (!item) { window.__wssLogout = 'sin-opcion'; return; }
                  item.click();
                  await sleep(900);
                  var dialog = document.querySelector('[role=dialog]') || document;
                  var confirm = find(LOGOUT, dialog);
                  if (confirm && confirm !== item) confirm.click();
                  window.__wssLogout = 'pulsado';
                } catch (e) { window.__wssLogout = 'error: ' + e.message; }
              })();
              return 'iniciado';
            })()
        """

        /** true cuando WhatsApp Web vuelve a la pantalla de vincular (sin lista de chats). */
        private const val LOGGED_OUT_JS = """
            (function(){
              if (document.querySelector('#pane-side')) return false;
              return /n[uú]mero de tel[eé]fon[oe]|phone number|n[uú]mero de telem[oó]vel|c[oó]digo QR|QR code/i.test(document.body.innerText || '');
            })()
        """

        /** Nombre del chat abierto en WhatsApp Web (el mismo que usa sender.js con destino «abierto»). */
        private const val ACTIVE_CHAT_JS = """
            (function(){
              try {
                var c = window.require('WAWebChatCollection').ChatCollection.getActive();
                if (!c) return JSON.stringify({chat: ''});
                var name = c.formattedTitle || c.name || (c.contact && (c.contact.name || c.contact.pushname)) || '';
                return JSON.stringify({chat: String(name)});
              } catch (e) { return JSON.stringify({chat: ''}); }
            })()
        """
    }
}
