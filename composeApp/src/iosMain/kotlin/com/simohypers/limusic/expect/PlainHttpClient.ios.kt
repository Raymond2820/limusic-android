package com.simohypers.limusic.expect

import io.ktor.client.HttpClient
import io.ktor.client.engine.darwin.Darwin

actual fun plainHttpClient(): HttpClient = HttpClient(Darwin)
