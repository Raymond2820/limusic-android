package com.simohypers.limusic.expect.ui

import coil3.Bitmap
import coil3.size.Size
import coil3.transform.Transformation
import com.simohypers.limusic.ui.screen.player.content.immersive.CoverPreBlur
import com.simohypers.limusic.ui.screen.player.content.immersive.CoverPreBlurSpec
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import kotlin.math.max

internal actual fun coverPreBlurTransformation(spec: CoverPreBlurSpec): Transformation = CoverPreBlurTransformation(spec)

// The Android transformation with Skia in place of android.graphics. Coil's Bitmap is a Skia bitmap here.
private class CoverPreBlurTransformation(
    private val spec: CoverPreBlurSpec,
) : Transformation() {
    override val cacheKey: String = spec.cacheKey

    override suspend fun transform(
        input: Bitmap,
        size: Size,
    ): Bitmap {
        val width = spec.width
        val height = spec.height
        // RGBA, premultiplied: read as little-endian Ints, alpha is the top byte, as CoverPreBlur wants.
        val info = ImageInfo(width, height, ColorType.RGBA_8888, ColorAlphaType.PREMUL)
        val out = Bitmap()
        if (!out.allocPixels(info)) return input
        val source = Image.makeFromBitmap(input)
        val canvas = Canvas(out)
        drawCropped(canvas, source)
        if (spec.mirrored) {
            // Upside down right below the picture, as a scaleY = -1 layer one picture lower draws it.
            canvas.save()
            canvas.translate(0f, 2f * spec.pictureHeight)
            canvas.scale(1f, -1f)
            drawCropped(canvas, source)
            canvas.restore()
        }
        canvas.close()
        source.close()

        val bytes = out.readPixels(info, width * 4, 0, 0) ?: return input
        val pixels = IntArray(width * height)
        for (i in pixels.indices) {
            val b = i * 4
            pixels[i] = (bytes[b].toInt() and 0xFF) or
                ((bytes[b + 1].toInt() and 0xFF) shl 8) or
                ((bytes[b + 2].toInt() and 0xFF) shl 16) or
                ((bytes[b + 3].toInt() and 0xFF) shl 24)
        }
        CoverPreBlur.render(pixels, width, height, spec)
        for (i in pixels.indices) {
            val p = pixels[i]
            val b = i * 4
            bytes[b] = p.toByte()
            bytes[b + 1] = (p ushr 8).toByte()
            bytes[b + 2] = (p ushr 16).toByte()
            bytes[b + 3] = (p ushr 24).toByte()
        }
        if (!out.installPixels(info, bytes, width * 4)) return input
        out.setImmutable()
        return out
    }

    // The picture cropped to fill (0, 0, pictureWidth, pictureHeight), centred: ContentScale.Crop.
    private fun drawCropped(
        canvas: Canvas,
        source: Image,
    ) {
        val pictureWidth = spec.pictureWidth
        val pictureHeight = spec.pictureHeight
        if (source.width <= 0 || source.height <= 0) return
        val scale = max(pictureWidth / source.width, pictureHeight / source.height)
        val left = (pictureWidth - source.width * scale) / 2f
        val top = (pictureHeight - source.height * scale) / 2f
        canvas.save()
        canvas.clipRect(Rect.makeWH(pictureWidth, pictureHeight))
        canvas.drawImageRect(
            source,
            Rect.makeWH(source.width.toFloat(), source.height.toFloat()),
            Rect.makeXYWH(left, top, source.width * scale, source.height * scale),
            FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE),
            Paint(),
            true,
        )
        canvas.restore()
    }
}
