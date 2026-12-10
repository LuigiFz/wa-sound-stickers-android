package com.luigi.wasoundstickers

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import androidx.core.widget.NestedScrollView

/**
 * Panel de herramienta pegado abajo (estilo editor de vídeo): crece con su contenido hasta
 * una fracción de la pantalla y a partir de ahí se desplaza, para que la vista previa siga a la vista.
 */
class DockPanelScroll @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    NestedScrollView(context, attrs) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cap = (resources.displayMetrics.heightPixels * MAX_SCREEN_FRACTION).toInt()
        val size = View.MeasureSpec.getSize(heightMeasureSpec)
        val limit = if (View.MeasureSpec.getMode(heightMeasureSpec) == View.MeasureSpec.UNSPECIFIED) cap else minOf(cap, size)
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(limit, View.MeasureSpec.AT_MOST))
    }

    /** La barra de cristal pide al padre no recortar (su lupa sobresale): este panel se recorta solo. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        clipBounds = Rect(0, 0, w, h)
    }

    private companion object {
        const val MAX_SCREEN_FRACTION = 0.3f
    }
}
