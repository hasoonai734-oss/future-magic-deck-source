package com.droiddeck.launcher.hud

import android.content.Context
import android.graphics.Canvas
import com.droiddeck.launcher.ui.BrandLogo

/** The HUD's brand mark: Future Magic Deck's dragon logo, a square as tall as the header line. */
internal object DroidDeckMark {
    fun widthFor(height: Float): Float = height

    fun inkLeftFor(height: Float): Float = 0f
    fun inkRightFor(height: Float): Float = height

    fun draw(context: Context, canvas: Canvas, left: Float, top: Float, height: Float, alpha: Int = 255) {
        BrandLogo.draw(context, canvas, left, top, height, alpha)
    }
}
