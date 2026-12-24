package com.simohypers.limusic.kotlinytmusicscraper

import com.simohypers.limusic.kotlinytmusicscraper.models.response.PlayerResponse
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.callContext
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.post
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpProtocolVersion
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import io.ktor.util.date.GMTDate
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** VISIONOS 1.02 is asked only when 0.1 refused, judged on saved /player answers. */
class VisionOsFallbackTest {
    /** Answers every request with one saved response. */
    private class Saved(
        private val status: HttpStatusCode,
        private val body: String,
    ) : HttpClientEngineBase("saved") {
        override val config = HttpClientEngineConfig()

        @InternalAPI
        override suspend fun execute(data: HttpRequestData) =
            HttpResponseData(
                status,
                GMTDate(),
                headersOf(HttpHeaders.ContentType, "application/json"),
                HttpProtocolVersion.HTTP_1_1,
                ByteReadChannel(body),
                callContext(),
            )
    }

    /** 0.1's /player call answered with [body]: its answer or its error, as the stream loop catches them. */
    private fun ask(
        status: HttpStatusCode,
        body: String,
    ): Pair<PlayerResponse?, Throwable?> =
        runBlocking {
            // The app's own client settings: errors throw, missing nullable fields read as null.
            val client =
                HttpClient(Saved(status, body)) {
                    expectSuccess = true
                    install(ContentNegotiation) {
                        json(
                            Json {
                                ignoreUnknownKeys = true
                                explicitNulls = false
                            },
                        )
                    }
                }
            try {
                client.post("https://music.youtube.com/youtubei/v1/player").body<PlayerResponse>() to null
            } catch (e: Exception) {
                null to e
            }
        }

    @Test
    fun aPreconditionFailureAsksOneOhTwo() {
        // What 0.1 answers some visitor IDs since 2026-12-11.
        val failed =
            """{"error":{"code":400,"message":"Precondition check failed.","errors":[{"message":"Precondition check failed.",""" +
                """"domain":"global","reason":"failedPrecondition"}],"status":"FAILED_PRECONDITION"}}"""
        val (answer, error) = ask(HttpStatusCode.BadRequest, failed)
        assertIs<ClientRequestException>(error)
        assertTrue(playerRefused(answer, error))
    }

    @Test
    fun aRefusalStatusAsksOneOhTwo() {
        val refused =
            """{"responseContext":{"visitorData":"Cgt4"},"playabilityStatus":{"status":"LOGIN_REQUIRED",""" +
                """"reason":"Sign in to confirm you’re not a bot"}}"""
        val (answer, error) = ask(HttpStatusCode.OK, refused)
        assertNull(error)
        assertTrue(playerRefused(answer, error))
    }

    @Test
    fun anOkAnswerDoesNotAskOneOhTwo() {
        val ok =
            """{"responseContext":{"visitorData":"Cgt4"},"playabilityStatus":{"status":"OK","playableInEmbed":true},""" +
                """"streamingData":{"expiresInSeconds":"21540","adaptiveFormats":[{"itag":251,""" +
                """"url":"https://h/videoplayback?c=VISIONOS&cver=0.1","mimeType":"audio/webm; codecs=\"opus\"",""" +
                """"bitrate":140000,"quality":"tiny","contentLength":"3500000"}]}}"""
        val (answer, error) = ask(HttpStatusCode.OK, ok)
        assertNull(error)
        assertFalse(playerRefused(answer, error))
    }

    @Test
    fun aNetworkFailureDoesNotAskOneOhTwo() {
        assertFalse(playerRefused(null, kotlinx.io.IOException("timeout")))
    }
}
