package com.droiddeck.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.Dp
import com.droiddeck.launcher.R

/**
 * Future Magic Deck's logo (the dragon holding a handheld), for views and canvases that draw it
 * themselves. The artwork is res/drawable-nodpi/logo.png, made by tools/branding/make_logo.py.
 */
internal object BrandLogo {
    @Volatile private var full: Bitmap? = null
    @Volatile private var small: Bitmap? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val clip = Path()

    fun bitmap(context: Context): Bitmap = full ?: synchronized(this) {
        full ?: BitmapFactory.decodeResource(context.applicationContext.resources, R.drawable.logo,
            BitmapFactory.Options().apply { inScaled = false })
            .also { it.setHasMipMap(true); full = it }
    }

    /** A 128 px copy, so small marks are downscaled once with filtering rather than on every frame. */
    private fun forSize(context: Context, px: Float): Bitmap {
        if (px > 96f) return bitmap(context)
        return small ?: synchronized(this) {
            small ?: Bitmap.createScaledBitmap(bitmap(context), 128, 128, true).also { small = it }
        }
    }

    /** Draws the logo in the [size] square at [left], [top]; [round] clips it to a circle. */
    fun draw(context: Context, canvas: Canvas, left: Float, top: Float, size: Float, alpha: Int = 255, round: Boolean = false) {
        val b = forSize(context, size)
        rect.set(left, top, left + size, top + size)
        paint.alpha = alpha
        if (round) {
            clip.reset()
            clip.addCircle(rect.centerX(), rect.centerY(), size / 2f, Path.Direction.CW)
            canvas.save()
            canvas.clipPath(clip)
            canvas.drawBitmap(b, null, rect, paint)
            canvas.restore()
        } else {
            canvas.drawBitmap(b, null, rect, paint)
        }
    }
}

/** The logo as a Compose image; decorative unless given a [contentDescription]. */
@Composable
internal fun BrandLogoImage(size: Dp, modifier: Modifier = Modifier, contentDescription: String? = null) {
    Image(
        ImageBitmap.imageResource(R.drawable.logo), contentDescription, modifier.size(size),
        filterQuality = FilterQuality.High,
    )
}
