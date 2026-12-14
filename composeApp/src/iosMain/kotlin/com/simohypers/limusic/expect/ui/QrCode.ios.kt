package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable

// TODO: CoreImage CIQRCodeGenerator. Null means "no code to show".
actual fun encodeQr(text: String): QrMatrix? = null

@Composable
actual fun KeepScreenBright() {}
