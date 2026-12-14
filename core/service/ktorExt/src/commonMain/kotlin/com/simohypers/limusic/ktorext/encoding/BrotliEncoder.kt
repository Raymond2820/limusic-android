package com.simohypers.limusic.ktorext.encoding

import io.ktor.client.plugins.compression.ContentEncodingConfig
import io.ktor.util.ContentEncoder

/** Null where there is no Brotli decoder: the client then doesn't offer "br" at all. */
expect fun createBrotliEncoder(): ContentEncoder?

fun ContentEncodingConfig.brotli(quality: Float? = null) {
    createBrotliEncoder()?.let { customEncoder(it, quality) }
}
