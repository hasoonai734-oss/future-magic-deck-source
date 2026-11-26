package com.droiddeck.launcher.hud

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface

/**
 * Future Magic Deck's wordmark: an accent dot and the product name set in bold sans. It replaces DroidDeck's vector
 * "DroidDeck" letters (the GPL attribution stays in Settings › About). Drawn with a plain Canvas so the launcher
 * (Compose) and the in-game HUD (a View) show the same mark.
 */
internal object WordmarkArt {
    const val NAME = "Future Magic Deck"
    private const val TEXT = 0.92f
    private const val BASELINE = 0.80f
    private const val DOT = 0.56f
    private const val GAP = 0.26f

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        letterSpacing = -0.01f
    }

    fun widthFor(height: Float): Float {
        paint.textSize = height * TEXT
        return height * (DOT + GAP) + paint.measureText(NAME)
    }

    fun draw(canvas: Canvas, left: Float, top: Float, height: Float, inkColor: Int, ballColor: Int) {
        paint.textSize = height * TEXT
        val dot = height * DOT
        val fm = paint.fontMetrics
        val baseline = top + height * BASELINE
        // Centre the dot on the lower-case x-height so it sits with the letters at any size.
        val xMid = baseline + (fm.ascent * 0.36f)
        paint.color = ballColor
        canvas.drawCircle(left + dot / 2f, xMid, dot / 2f, paint)
        paint.color = inkColor
        canvas.drawText(NAME, left + dot + height * GAP, baseline, paint)
    }
}
