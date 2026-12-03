package com.luigi.wasoundstickers

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/**
 * TextView que se revela de izquierda a derecha recortando su propio dibujo.
 */
class RevealTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle
) : AppCompatTextView(context, attrs, defStyleAttr) {

    var reveal: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        if (reveal >= 0.999f) {
            super.onDraw(canvas)
            return
        }
        val save = canvas.save()
        canvas.clipRect(0f, 0f, width * reveal, height.toFloat())
        super.onDraw(canvas)
        canvas.restoreToCount(save)
    }
}
