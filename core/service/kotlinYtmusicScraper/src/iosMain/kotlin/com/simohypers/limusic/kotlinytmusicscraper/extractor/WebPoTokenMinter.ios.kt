package com.simohypers.limusic.kotlinytmusicscraper.extractor

import com.simohypers.limusic.ktorext.getEngine
import com.simohypers.limusic.logger.Logger
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.darwin.NSObject
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlin.time.Clock

private const val TAG = "PoToken"

/**
 * The iOS port of androidMain's WebPoTokenMinter: YouTube's BotGuard in a hidden WKWebView, with
 * Ktor for BotGuard's two requests. Same recipe, same re-rolls and the same 64-byte accepted class;
 * keep the two in step. What differs is only WebKit's plumbing:
 * - the JS bridge is a `window.LimusicBotGuard` shim over `webkit.messageHandlers`;
 * - uncaught errors come from `window.onerror` (WKWebView has no console hook);
 * - network loads are blocked by a CSP meta tag (WKWebView has no blockNetworkLoads);
 * - `evaluateJavaScript` hands back native values, so strings arrive unquoted;
 * - the view sits invisible in the key window, since WebKit may throttle timers of a view that is
 *   in no window, and BotGuard's VM is polled with setInterval.
 */
internal class WebPoTokenMinter {
    private val lock = Mutex()
    private val http = HttpClient(getEngine())
    private var roll: Roll? = null
    private var sessionId: String? = null
    private var sessionToken: String? = null
    private var expiresAtMs = 0L
    private var integrityTokenSize = 0
    private var lastDropMs = 0L
    private var dropped = false

    /**
     * The session token for the `/player` body and [videoId]'s token for `&pot=`, or null when
     * BotGuard cannot be run right now. Never throws: playback goes on without them.
     */
    suspend fun tokens(
        videoId: String,
        visitorData: String,
    ): WebPoTokens? =
        lock.withLock {
            try {
                withTimeout(BUDGET_MS) {
                    if (roll == null || dropped || sessionId != visitorData || now() >= expiresAtMs) {
                        bootstrap(visitorData)
                    }
                    WebPoTokens(session = sessionToken!!, video = mint(videoId))
                }
            } catch (e: Exception) {
                // A timeout is ours to handle; any other cancellation belongs to the caller.
                if (e is kotlinx.coroutines.CancellationException && e !is TimeoutCancellationException) throw e
                Logger.w(TAG, "no PoToken: ${e.message}")
                close()
                null
            }
        }

    /** As on Android: a refused rejected-class token is dropped so the next call re-rolls, at most once per [DROP_GAP_MS]. */
    fun refused() {
        val now = now()
        if (integrityTokenSize > ACCEPTED_MAX_IT && now - lastDropMs >= DROP_GAP_MS) {
            lastDropMs = now
            dropped = true
            Logger.i(TAG, "a rejected-class token was refused, re-rolling on the next song")
        }
    }

    private suspend fun bootstrap(visitorData: String) {
        dropped = false
        close()
        val started = now()
        use(runBotGuard(1))
        var attempt = 1
        while (integrityTokenSize > ACCEPTED_MAX_IT) {
            val left = BUDGET_MS / 2 - (now() - started)
            if (attempt == MAX_BOOTSTRAPS || left <= 0) {
                Logger.w(TAG, "no accepted-class integrity token in $attempt bootstraps, using a rejected one")
                break
            }
            attempt++
            val next =
                try {
                    withTimeoutOrNull(left) { runBotGuard(attempt) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "re-roll $attempt failed, keeping the token in hand: ${e.message}")
                    null
                } ?: break
            close()
            use(next)
        }
        sessionId = visitorData
        sessionToken = mint(visitorData)
    }

    private class Roll(
        val view: WKWebView,
        val bridge: Bridge,
        val integrityTokenSize: Int,
        val expiresAtMs: Long,
    )

    private fun use(next: Roll) {
        roll = next
        integrityTokenSize = next.integrityTokenSize
        expiresAtMs = next.expiresAtMs
    }

    /** One BotGuard run in a fresh WKWebView, its minter set up; the view is destroyed if the run fails. */
    private suspend fun runBotGuard(attempt: Int): Roll {
        val bridge = Bridge()
        val view = withContext(Dispatchers.Main) { newWebView(bridge) }
        try {
            return runBotGuard(attempt, bridge, view)
        } catch (e: Throwable) {
            destroy(view)
            throw e
        }
    }

    private suspend fun runBotGuard(
        attempt: Int,
        bridge: Bridge,
        view: WKWebView,
    ): Roll {
        bridge.pageReady.await()

        // BotGuard fingerprints the real engine: tokens minted under a User-Agent that claims another
        // platform get googlevideo 403 after the first MB or so (Metrolist #5875, upstream 6c8fb772).
        // So the view keeps WebKit's own and the posts send the same one.
        val userAgent = checkNotNull(evaluate(view, "navigator.userAgent")) { "no user agent" }
        val challenge = parseChallenge(post(CREATE_URL, "[\"$REQUEST_KEY\"]", userAgent))
        evaluate(
            view,
            """try {
                runBotGuard($challenge).then(function (r) {
                    window.webPoSignalOutput = r.webPoSignalOutput
                    $BRIDGE.onBotguard(r.botguardResponse)
                }, function (e) { $BRIDGE.onError(String(e)) })
            } catch (e) { $BRIDGE.onError(String(e)) }
            null""",
        )
        val botguardResponse = bridge.botguard.await()

        val generated = Json.parseToJsonElement(post(GENERATE_IT_URL, "[\"$REQUEST_KEY\",\"$botguardResponse\"]", userAgent)).jsonArray
        val integrityToken = youtubeBase64(generated[0].jsonPrimitive.content)
        val ttlSeconds = generated[1].jsonPrimitive.long
        val kind = if (integrityToken.size <= ACCEPTED_MAX_IT) "accepted" else "rejected"
        Logger.i(TAG, "BotGuard ready: integrity token ${integrityToken.size} bytes ($kind class), try $attempt, valid ${ttlSeconds}s, WKWebView")
        // One minter for the life of the integrity token (see the Android minter for why).
        val made =
            evaluate(
                view,
                "(function(){try{window.poMinter = webPoSignalOutput[0](${uint8Array(integrityToken)});" +
                    "return typeof poMinter}catch(e){return 'error: '+e}})()",
            )
        check(made == "function") { "no minter: $made" }

        return Roll(view, bridge, integrityToken.size, now() + (ttlSeconds - 600) * 1000)
    }

    private suspend fun mint(identifier: String): String {
        val view = checkNotNull(roll?.view) { "BotGuard is not running" }
        val identifierBytes = identifier.encodeToByteArray()
        val bytes =
            evaluate(
                view,
                "(function(){try{var t = poMinter(${uint8Array(identifierBytes)});" +
                    "if (!(t instanceof Uint8Array)) return 'error: not a Uint8Array';" +
                    "return Array.from(t).join(',')}catch(e){return 'error: '+e}})()",
            )
        check(!bytes.isNullOrEmpty() && !bytes.startsWith("error")) { "minting: $bytes" }
        val token = bytes.split(',').map { it.toInt().toByte() }.toByteArray()
        val expected = identifierBytes.size + integrityTokenSize + 14
        if ('%' !in identifier && token.size != expected) Logger.w(TAG, "token is ${token.size} bytes, expected $expected")
        return Base64.UrlSafe.encode(token)
    }

    private suspend fun close() {
        val view = roll?.view ?: return
        roll = null
        sessionToken = null
        destroy(view)
    }

    // NonCancellable: also runs for a run that was cancelled, whose view would otherwise leak.
    private suspend fun destroy(view: WKWebView) =
        withContext(NonCancellable + Dispatchers.Main) {
            // The content controller holds the bridge strongly; let both go.
            view.configuration.userContentController.removeScriptMessageHandlerForName(BRIDGE)
            view.stopLoading()
            view.removeFromSuperview()
        }

    /** Receives the shim's `[kind, value]` messages. */
    private class Bridge :
        NSObject(),
        WKScriptMessageHandlerProtocol {
        val pageReady = CompletableDeferred<Unit>()
        val botguard = CompletableDeferred<String>()

        override fun userContentController(
            userContentController: WKUserContentController,
            didReceiveScriptMessage: WKScriptMessage,
        ) {
            val message = didReceiveScriptMessage.body as? List<*> ?: return
            val value = message.getOrNull(1)?.toString().orEmpty()
            when (message.getOrNull(0)) {
                "ready" -> pageReady.complete(Unit)
                "botguard" -> botguard.complete(value)
                "error" -> {
                    val e = IllegalStateException("BotGuard: $value")
                    pageReady.completeExceptionally(e)
                    botguard.completeExceptionally(e)
                }
            }
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun newWebView(bridge: Bridge): WKWebView {
        val configuration = WKWebViewConfiguration()
        configuration.userContentController.addScriptMessageHandler(bridge, BRIDGE)
        val view = WKWebView(frame = CGRectMake(0.0, 0.0, 1.0, 1.0), configuration = configuration)
        view.alpha = 0.0
        view.userInteractionEnabled = false
        @Suppress("DEPRECATION")
        UIApplication.sharedApplication.keyWindow?.addSubview(view)
        view.loadHTMLString(
            HARNESS
                .replaceFirst("<head>", "<head>$CSP<script>$SHIM</script>")
                .replaceFirst("</script></head>", "\n$BRIDGE.onPageReady()</script></head>"),
            baseURL = NSURL(string = "https://www.youtube.com"),
        )
        return view
    }

    /** The script's value as a string, or null when it is anything else or threw. */
    private suspend fun evaluate(
        view: WKWebView,
        js: String,
    ): String? =
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                view.evaluateJavaScript(js) { result, _ -> continuation.resume(result as? String) }
            }
        }

    private suspend fun post(
        url: String,
        body: String,
        userAgent: String,
    ): String {
        val response =
            http.post(url) {
                header("User-Agent", userAgent)
                header("Accept", "application/json")
                header("x-goog-api-key", GOOGLE_API_KEY)
                header("x-user-agent", "grpc-web-javascript/0.1")
                contentType(ContentType.parse("application/json+protobuf"))
                setBody(body)
            }
        check(response.status.isSuccess()) { "${url.substringAfterLast('/')} answered ${response.status.value}" }
        return response.bodyAsText()
    }

    private companion object {
        const val BUDGET_MS = 20_000L
        const val ACCEPTED_MAX_IT = 64
        const val MAX_BOOTSTRAPS = 8
        const val DROP_GAP_MS = 10 * 60_000L
        const val BRIDGE = "LimusicBotGuard"
        const val CREATE_URL = "https://www.youtube.com/api/jnn/v1/Create"
        const val GENERATE_IT_URL = "https://www.youtube.com/api/jnn/v1/GenerateIT"
        const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"

        // Inline scripts and BotGuard's `new Function` run; nothing else may load.
        const val CSP =
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'\">"

        // Android's @JavascriptInterface bridge, as WebKit messages.
        const val SHIM = """
window.$BRIDGE = {
  post: function (kind, value) { window.webkit.messageHandlers.$BRIDGE.postMessage([kind, String(value)]) },
  onPageReady: function () { this.post('ready', '') },
  onBotguard: function (response) { this.post('botguard', response) },
  onError: function (error) { this.post('error', error) }
};
window.onerror = function (message) { $BRIDGE.onError('Uncaught ' + message) };
"""

        fun now(): Long = Clock.System.now().toEpochMilliseconds()

        /** Create's challenge, descrambled when it comes scrambled, as the object runBotGuard takes. */
        fun parseChallenge(raw: String): String {
            val scrambled = Json.parseToJsonElement(raw).jsonArray
            val data =
                if (scrambled.size > 1 && (scrambled[1] as? JsonPrimitive)?.isString == true) {
                    val descrambled = youtubeBase64(scrambled[1].jsonPrimitive.content).map { (it + 97).toByte() }.toByteArray()
                    Json.parseToJsonElement(descrambled.decodeToString()).jsonArray
                } else {
                    scrambled[0].jsonArray
                }

            fun text(i: Int) = (data.getOrNull(i) as? JsonPrimitive)?.contentOrNull

            fun firstText(i: Int) =
                (data.getOrNull(i) as? JsonArray)
                    ?.firstOrNull { it is JsonPrimitive && it.isString }
                    ?.jsonPrimitive
                    ?.content
            return buildJsonObject {
                put("messageId", text(0))
                putJsonObject("interpreterJavascript") {
                    put("privateDoNotAccessOrElseSafeScriptWrappedValue", firstText(1))
                    put("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue", firstText(2))
                }
                put("interpreterHash", text(3))
                put("program", text(4))
                put("globalName", text(5))
                put("clientExperimentsStateBlob", text(7))
            }.toString()
        }

        /** YouTube's base64: URL-safe, with `.` for padding, which may also be missing. */
        fun youtubeBase64(text: String): ByteArray =
            Base64.UrlSafe
                .withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
                .decode(text.replace('+', '-').replace('/', '_').replace('.', '='))

        fun uint8Array(bytes: ByteArray) = bytes.joinToString(",", "new Uint8Array([", "])") { it.toUByte().toString() }

        /** NewPipe's po_token.html, minus obtainPoToken: the same harness as the Android minter's. */
        const val HARNESS = """<!DOCTYPE html>
<html lang="en"><head><title></title><script>
function loadBotGuard(challengeData) {
  this.vm = this[challengeData.globalName];
  this.program = challengeData.program;
  this.vmFunctions = {};
  this.syncSnapshotFunction = null;

  if (!this.vm)
    throw new Error('[BotGuardClient]: VM not found in the global object');

  if (!this.vm.a)
    throw new Error('[BotGuardClient]: Could not load program');

  const vmFunctionsCallback = function (
    asyncSnapshotFunction,
    shutdownFunction,
    passEventFunction,
    checkCameraFunction
  ) {
    this.vmFunctions = {
      asyncSnapshotFunction: asyncSnapshotFunction,
      shutdownFunction: shutdownFunction,
      passEventFunction: passEventFunction,
      checkCameraFunction: checkCameraFunction
    };
  };

  this.syncSnapshotFunction = this.vm.a(this.program, vmFunctionsCallback, true, this.userInteractionElement, function () {/** no-op */ }, [ [], [] ])[0]

  return new Promise(function (resolve, reject) {
    i = 0
    refreshIntervalId = setInterval(function () {
      if (!!this.vmFunctions.asyncSnapshotFunction) {
        resolve(this)
        clearInterval(refreshIntervalId);
      }
      if (i >= 10000) {
        reject("asyncSnapshotFunction is null even after 10 seconds")
        clearInterval(refreshIntervalId);
      }
      i += 1;
    }, 1);
  })
}

function snapshot(args) {
  return new Promise(function (resolve, reject) {
    if (!this.vmFunctions.asyncSnapshotFunction)
      return reject(new Error('[BotGuardClient]: Async snapshot function not found'));

    this.vmFunctions.asyncSnapshotFunction(function (response) { resolve(response) }, [
      args.contentBinding,
      args.signedTimestamp,
      args.webPoSignalOutput,
      args.skipPrivacyBuffer
    ]);
  });
}

function runBotGuard(challengeData) {
  const interpreterJavascript = challengeData.interpreterJavascript.privateDoNotAccessOrElseSafeScriptWrappedValue;

  if (interpreterJavascript) {
    new Function(interpreterJavascript)();
  } else throw new Error('Could not load VM');

  const webPoSignalOutput = [];
  return loadBotGuard({
    globalName: challengeData.globalName,
    globalObj: this,
    program: challengeData.program
  }).then(function (botguard) {
    return botguard.snapshot({ webPoSignalOutput: webPoSignalOutput })
  }).then(function (botguardResponse) {
    return { webPoSignalOutput: webPoSignalOutput, botguardResponse: botguardResponse }
  })
}
</script></head><body></body></html>"""
    }
}
