package com.luigi.wasoundstickers

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Barra con una «lupa» de cristal líquido sobre la opción elegida.
 *
 * Contiene una fila (el primer hijo ViewGroup) cuyos hijos son las opciones. La lupa se desplaza
 * con un muelle (rebota un poco y se estira con la velocidad, como un líquido), amplía lo que
 * tiene debajo mientras se mueve y se puede arrastrar con el dedo de una opción a otra: al soltar,
 * se pulsa la opción que queda debajo (sus propios listeners hacen el resto).
 */
class LiquidGlassBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    private val density = resources.displayMetrics.density

    /** Margen entre la lupa en reposo y el borde de la opción. */
    var idleInset = 3f * density
    /** Color que tapa lo de debajo dentro de la lupa (para que no se vea doble al ampliar). */
    var backdropColor = Color.argb(235, 0x0B, 0x11, 0x17)

    /** Color del acento con el que se tiñe lo que queda bajo la lupa. */
    var accentColor = context.getColor(R.color.green_bright)
    /** Con shader (Android 13+) la lupa tiñe la opción de debajo: quien la use no debe colorear la elegida. */
    val tintsSelection: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    /** Cuánto se sale la lupa por arriba y por abajo al levantarse. */
    private val overflow = 9f * density
    // RenderNode/RuntimeShader solo existen en API 29+/33+: se guardan sin tipo para no romper en 10–12.
    private var contentNode: Any? = null
    private var glassNode: Any? = null
    private var glassShader: Any? = null

    private val row: ViewGroup? get() = (0 until childCount).map { getChildAt(it) }.filterIsInstance<ViewGroup>().firstOrNull()
    private var selected: View? = null

    // Muelle: centro y ancho de la lupa, con sus velocidades.
    private var x = 0f
    private var w = 0f
    private var vx = 0f
    private var vw = 0f
    private var targetX = 0f
    private var targetW = 0f
    private var lift = 0f
    private var placed = false
    private var lastFrameNs = 0L
    private var running = false

    // Arrastre.
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var hovered: View? = null

    private val capsule = Path()
    private val inner = Path()
    private val ring = Path()
    private val lens = RectF()
    private val tmp = RectF()
    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 0, 0, 0) }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(14, 255, 255, 255)
    }
    private val fringePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    init {
        setWillNotDraw(false)
        // La sombra de la lupa necesita dibujarse por software en algunos dispositivos.
        shadowPaint.setShadowLayer(10f * density, 0f, 3f * density, Color.argb(120, 0, 0, 0))
    }

    /** Sin opción elegida: barra de cristal sin lupa (p. ej. herramientas en reposo). */
    fun clearSelection() {
        selected = null
        invalidate()
    }

    /** Lleva la lupa a [item] (una opción de la fila). */
    fun select(item: View, animate: Boolean = true) {
        selected = item
        if (!animate || !placed || width == 0) {
            snap()
            return
        }
        targetFor(item)?.let { (cx, cw) -> targetX = cx; targetW = cw }
        start()
    }

    private fun items(): List<View> {
        val r = row ?: return emptyList()
        return (0 until r.childCount).map { r.getChildAt(it) }.filter { it.visibility == VISIBLE }
    }

    /** Centro y ancho (en coordenadas de esta vista) de la lupa en reposo sobre [item]. */
    private fun targetFor(item: View): Pair<Float, Float>? {
        val r = row ?: return null
        if (item.parent !== r || item.width == 0) return null
        val left = r.left + item.left + idleInset
        val right = r.left + item.right - idleInset
        return (left + right) / 2f to (right - left)
    }

    private fun snap() {
        val item = selected ?: return
        val (cx, cw) = targetFor(item) ?: return
        x = cx; w = cw; targetX = cx; targetW = cw
        vx = 0f; vw = 0f; lift = 0f
        placed = true
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // La lupa se sale de la barra al levantarse: que el padre no la recorte y que quede por encima.
        (parent as? ViewGroup)?.clipChildren = false
        clipChildren = false
        translationZ = 1f
        outlineProvider = null
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!running && !dragging) snap()
    }

    // ------------------------------------------------------------------ animación

    private fun start() {
        if (running) return
        running = true
        lastFrameNs = 0L
        postOnAnimation(frame)
    }

    private val frame = object : Runnable {
        override fun run() {
            val now = System.nanoTime()
            val dt = if (lastFrameNs == 0L) 1f / 60f else ((now - lastFrameNs) / 1e9f).coerceIn(0.001f, 0.032f)
            lastFrameNs = now

            // Muelle algo «blando»: llega con un pequeño rebote, como un líquido.
            val ax = STIFFNESS * (targetX - x) - DAMPING * vx
            vx += ax * dt
            x += vx * dt
            val aw = STIFFNESS * (targetW - w) - DAMPING * vw
            vw += aw * dt
            w += vw * dt

            val settled = abs(targetX - x) < 0.5f && abs(vx) < 8f && abs(targetW - w) < 0.5f && abs(vw) < 8f
            val liftTarget = if (dragging || !settled) 1f else 0f
            lift += (liftTarget - lift) * (1f - exp(-LIFT_RATE * dt))

            if (settled && !dragging) {
                x = targetX; w = targetW; vx = 0f; vw = 0f
            }
            invalidate()
            if (settled && !dragging && lift < 0.01f) {
                lift = 0f
                running = false
                return
            }
            postOnAnimation(this)
        }
    }

    // ------------------------------------------------------------------ dibujo

    override fun dispatchDraw(canvas: Canvas) {
        if (!placed || selected == null || w <= 0f) {
            super.dispatchDraw(canvas)
            return
        }
        val refract = tintsSelection && canvas.isHardwareAccelerated
        // Se estira en la dirección del movimiento y se aplana un poco: efecto líquido.
        val stretch = min(abs(vx) / 2600f, 0.3f)
        val baseH = height - 2f * idleInset
        val lw = w * (1f + stretch) + lift * LENS_GROW_X * density
        // Con refracción la lupa crece más que la barra (se sale por arriba y por abajo).
        val growY = if (refract) lift * 2f * overflow else lift * 6f * density
        val lh = (baseH * (1f - stretch * 0.25f) + growY).let { if (refract) it else it.coerceAtMost(height.toFloat()) }
        val cy = height / 2f
        lens.set(x - lw / 2f, cy - lh / 2f, x + lw / 2f, cy + lh / 2f)
        val radius = lh / 2f
        capsule.reset()
        capsule.addRoundRect(lens, radius, radius, Path.Direction.CW)

        if (refract && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            drawRefracted(canvas, lw, lh, cy)
        } else {
            super.dispatchDraw(canvas)
            drawClassic(canvas, cy, radius)
        }
    }

    /**
     * Android 13+: cristal real con un shader AGSL. Dentro de la lupa el contenido se amplía,
     * se curva hacia los bordes como una gota, se separa en colores en el canto y se tiñe del color
     * de acento (así la opción que queda debajo «se ilumina», como en KernelSU).
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun drawRefracted(canvas: Canvas, lw: Float, lh: Float, cy: Float) {
        val content = (contentNode as? RenderNode) ?: RenderNode("glass-content").also { contentNode = it }
        content.setPosition(0, 0, width, height)
        val rc = content.beginRecording()
        super.dispatchDraw(rc)
        content.endRecording()

        // 1) Lo normal, sin lo que tapa la lupa (si no, se vería doble).
        canvas.save()
        canvas.clipOutPath(capsule)
        canvas.drawRenderNode(content)
        canvas.restore()

        // 2) Sombra y cuerpo de cristal: en reposo es solo una píldora clara.
        if (lift > 0.02f) {
            // Solo la sombra de fuera: el relleno de la pintura oscurecería el cristal.
            shadowPaint.alpha = (lift * 70).toInt()
            canvas.save()
            canvas.clipOutPath(capsule)
            canvas.drawPath(capsule, shadowPaint)
            canvas.restore()
        }
        tintPaint.shader = null
        tintPaint.color = Color.argb((26 - 10 * lift).toInt(), 255, 255, 255)
        canvas.drawPath(capsule, tintPaint)

        // 3) El contenido refractado.
        val ov = overflow.toInt()
        val lensNode = (glassNode as? RenderNode) ?: RenderNode("glass-lens").also { glassNode = it }
        lensNode.setPosition(0, -ov, width, height + ov)
        val lc = lensNode.beginRecording()
        lc.translate(0f, ov.toFloat())
        lc.drawRenderNode(content)
        lensNode.endRecording()
        val shader = (glassShader as? RuntimeShader) ?: RuntimeShader(GLASS_AGSL).also { glassShader = it }
        shader.setFloatUniform("center", lens.centerX(), cy + ov)
        shader.setFloatUniform("halfSize", lw / 2f, lh / 2f)
        shader.setFloatUniform("radius", lh / 2f)
        shader.setFloatUniform("mag", 1f + 0.12f * lift)
        shader.setFloatUniform("edge", min(lw, lh) * 0.38f)
        shader.setFloatUniform("strength", (2f + 14f * lift) * density)
        shader.setFloatUniform("aberr", 0.28f * lift)
        val a = accentColor
        shader.setFloatUniform("accent", Color.red(a) / 255f, Color.green(a) / 255f, Color.blue(a) / 255f)
        lensNode.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        canvas.drawRenderNode(lensNode)

        // 4) Canto: casi invisible en reposo, luz especular al levantarse.
        val rimAlpha = 0.25f + 0.75f * lift
        rimPaint.strokeWidth = 1.1f * density
        rimPaint.shader = LinearGradient(
            lens.left, lens.top, lens.right, lens.bottom,
            intArrayOf(
                Color.argb((170 * rimAlpha).toInt(), 255, 255, 255),
                Color.argb((20 * rimAlpha).toInt(), 255, 255, 255),
                Color.argb((90 * rimAlpha).toInt(), 255, 255, 255)
            ),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawPath(capsule, rimPaint)
    }

    /** Android 10–12: lupa por escalado (sin shader). */
    private fun drawClassic(canvas: Canvas, cy: Float, radius: Float) {
        // Sombra al levantarse.
        if (lift > 0.02f) {
            shadowPaint.alpha = (lift * 90).toInt()
            canvas.drawPath(capsule, shadowPaint)
        }

        // Lo de debajo, ampliado (la «lupa»).
        val mag = 1f + 0.06f + 0.16f * lift
        canvas.save()
        canvas.clipPath(capsule)
        backdropPaint.color = backdropColor
        canvas.drawPath(capsule, backdropPaint)
        canvas.save()
        canvas.scale(mag, mag, lens.centerX(), cy)
        super.dispatchDraw(canvas)
        canvas.restore()

        // Borde con más refracción que el centro.
        if (lift > 0.05f) {
            val band = 5f * density
            tmp.set(lens.left + band, lens.top + band, lens.right - band, lens.bottom - band)
            inner.reset()
            inner.addRoundRect(tmp, (radius - band).coerceAtLeast(0f), (radius - band).coerceAtLeast(0f), Path.Direction.CW)
            ring.reset()
            ring.fillType = Path.FillType.EVEN_ODD
            ring.addPath(capsule)
            ring.addPath(inner)
            canvas.save()
            canvas.clipPath(ring)
            canvas.drawPath(capsule, backdropPaint)
            val edge = mag + 0.12f * lift
            canvas.scale(edge, edge, lens.centerX(), cy)
            super.dispatchDraw(canvas)
            canvas.restore()
        }

        // Tinte de cristal: más claro arriba.
        tintPaint.shader = LinearGradient(
            0f, lens.top, 0f, lens.bottom,
            Color.argb(46, 255, 255, 255), Color.argb(10, 255, 255, 255), Shader.TileMode.CLAMP
        )
        canvas.drawPath(capsule, tintPaint)
        canvas.restore()

        // Brillo interior suave.
        glowPaint.strokeWidth = 3f * density
        canvas.drawPath(capsule, glowPaint)

        // Dispersión de color en el borde mientras se mueve (como el cristal real).
        if (lift > 0.05f) {
            val o = 0.9f * density * lift
            fringePaint.strokeWidth = 1f * density
            fringePaint.color = Color.argb((60 * lift).toInt(), 80, 220, 255)
            canvas.save(); canvas.translate(-o, 0f); canvas.drawPath(capsule, fringePaint); canvas.restore()
            fringePaint.color = Color.argb((50 * lift).toInt(), 255, 90, 200)
            canvas.save(); canvas.translate(o, 0f); canvas.drawPath(capsule, fringePaint); canvas.restore()
        }

        // Borde especular: luz arriba a la izquierda, reflejo tenue abajo a la derecha.
        rimPaint.strokeWidth = 1.2f * density
        rimPaint.shader = LinearGradient(
            lens.left, lens.top, lens.right, lens.bottom,
            intArrayOf(Color.argb(170, 255, 255, 255), Color.argb(25, 255, 255, 255), Color.argb(90, 255, 255, 255)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawPath(capsule, rimPaint)
    }


    // ------------------------------------------------------------------ arrastre

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.x - downX)
                if (dx > touchSlop && dx > abs(ev.y - downY)) {
                    beginDrag()
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) beginDrag()
                follow(event.x)
            }
            MotionEvent.ACTION_UP -> {
                endDrag(commit = true)
            }
            MotionEvent.ACTION_CANCEL -> endDrag(commit = false)
        }
        return true
    }

    private fun beginDrag() {
        dragging = true
        parent?.requestDisallowInterceptTouchEvent(true)
        hovered = selected
        start()
    }

    /** La lupa sigue al dedo; el ancho se adapta a la opción que hay debajo. */
    private fun follow(fingerX: Float) {
        val list = items()
        if (list.isEmpty()) return
        val first = targetFor(list.first())?.first ?: return
        val last = targetFor(list.last())?.first ?: return
        targetX = fingerX.coerceIn(first, last)
        val under = nearest(targetX) ?: return
        targetFor(under)?.let { targetW = it.second }
        if (under !== hovered) {
            hovered = under
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun nearest(cx: Float): View? =
        items().minByOrNull { item -> targetFor(item)?.let { abs(it.first - cx) } ?: Float.MAX_VALUE }

    private fun endDrag(commit: Boolean) {
        if (!dragging) return
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        val target = if (commit) nearest(targetX) else selected
        hovered = null
        if (target == null) return
        if (commit && target !== selected) target.performClick()
        select(target)
    }

    private companion object {
        const val STIFFNESS = 320f
        /** 2·ζ·√k con ζ ≈ 0,62: rebote corto. */
        val DAMPING = 2f * 0.62f * sqrt(STIFFNESS)
        const val LIFT_RATE = 10f
        /** Lo que se ensancha la lupa al levantarse (dp). */
        const val LENS_GROW_X = 14f

        /** Lupa de cristal: aumento en el centro, curvatura y separación de colores en el borde. */
        const val GLASS_AGSL = """
            uniform shader content;
            uniform float2 center;
            uniform float2 halfSize;
            uniform float radius;
            uniform float mag;
            uniform float edge;
            uniform float strength;
            uniform float aberr;
            uniform float3 accent;

            float box(float2 p) {
                float2 q = abs(p) - halfSize + radius;
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;
            }

            half4 main(float2 coord) {
                float2 p = coord - center;
                float d = box(p);
                if (d > 0.0) return half4(0.0);
                // 0 en el canto, 1 hacia dentro: la curvatura se concentra en el borde.
                float t = clamp(-d / edge, 0.0, 1.0);
                float bend = (1.0 - t) * (1.0 - t);
                float2 g = float2(box(p + float2(1.0, 0.0)) - box(p - float2(1.0, 0.0)),
                                  box(p + float2(0.0, 1.0)) - box(p - float2(0.0, 1.0)));
                float2 n = g / max(length(g), 0.0001);
                float2 base = center + p / mag;
                // Como una gota: el canto muestra, comprimido, lo que hay más allá del borde.
                float2 off = n * bend * strength;
                half4 cr = content.eval(base + off * (1.0 + aberr));
                half4 cg = content.eval(base + off);
                half4 cb = content.eval(base + off * (1.0 - aberr));
                half4 c = half4(cr.r, cg.g, cb.b, max(max(cr.a, cg.a), cb.a));
                // Solo lo claro (iconos y texto) se pinta del acento; el fondo casi invisible de los
                // botones no, o la lupa entera saldría teñida.
                half lum = dot(c.rgb, half3(0.299, 0.587, 0.114)) / max(c.a, 0.001);
                half w = smoothstep(0.25, 0.5, lum) * c.a;
                half3 tinted = half3(accent) * half3(cr.a, cg.a, cb.a);
                c.rgb = mix(c.rgb, tinted, w);
                return c;
            }
        """
    }
}
