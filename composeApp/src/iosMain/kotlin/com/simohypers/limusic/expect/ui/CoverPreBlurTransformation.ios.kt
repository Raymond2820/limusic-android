package com.simohypers.limusic.expect.ui

import coil3.Bitmap
import coil3.size.Size
import coil3.transform.Transformation
import com.simohypers.limusic.ui.screen.player.content.immersive.CoverPreBlurSpec

// TODO: Skia blur. Identity for now: the cover is shown unblurred.
internal actual fun coverPreBlurTransformation(spec: CoverPreBlurSpec): Transformation =
    object : Transformation() {
        override val cacheKey: String = "coverPreBlur-ios-identity"

        override suspend fun transform(
            input: Bitmap,
            size: Size,
        ): Bitmap = input
    }
