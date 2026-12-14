package com.simohypers.limusic.expect

import io.ktor.client.HttpClient

/** A bare Ktor client: CIO on Android, Darwin on iOS. */
expect fun plainHttpClient(): HttpClient
