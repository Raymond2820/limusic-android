package com.simohypers.limusic.expect

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO

actual fun plainHttpClient(): HttpClient = HttpClient(CIO)
