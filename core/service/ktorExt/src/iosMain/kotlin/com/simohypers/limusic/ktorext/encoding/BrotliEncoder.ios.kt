package com.simohypers.limusic.ktorext.encoding

import io.ktor.util.ContentEncoder

// No Brotli decoder on iOS: `brotli()` registers nothing, so requests ask for gzip/deflate only.
actual fun createBrotliEncoder(): ContentEncoder? = null
