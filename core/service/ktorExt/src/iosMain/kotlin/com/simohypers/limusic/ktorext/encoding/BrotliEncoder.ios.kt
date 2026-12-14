package com.simohypers.limusic.ktorext.encoding

import io.ktor.util.ContentEncoder

// Darwin's NSURLSession already decodes "br" transparently, so no encoder is registered.
actual fun createBrotliEncoder(): ContentEncoder = TODO("iOS: Brotli decoder (NSURLSession decodes br itself; only needed if the engine is not Darwin)")
