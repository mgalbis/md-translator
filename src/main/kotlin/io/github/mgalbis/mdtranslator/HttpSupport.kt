package io.github.mgalbis.mdtranslator

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException

/** Cancellable JSON POST with retry/backoff on 429/500/502/503/504/529. Shared by all providers. */
class HttpSupport {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()

    fun postJson(url: String, headers: Map<String, String>, body: String, cancel: CancelToken): String {
        val builder = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(180))
            .header("Content-Type", "application/json")
        headers.forEach { (k, v) -> builder.header(k, v) }
        val req = builder.POST(HttpRequest.BodyPublishers.ofString(body)).build()

        var attempt = 0
        while (true) {
            cancel.check()
            val fut = http.sendAsync(req, HttpResponse.BodyHandlers.ofString())
            val reg = cancel.onCancel { fut.cancel(true) }
            val r = try {
                fut.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            } catch (e: InterruptedException) {
                throw CancellationException("Translation cancelled")
            } finally { reg.close() }
            val mayRetry = r.headers().firstValue("x-should-retry").orElse("") != "false"
            if (r.statusCode() in RETRYABLE && mayRetry && attempt < MAX_RETRIES) {
                val wait = r.headers().firstValue("Retry-After").map { it.trim().toLongOrNull() }.orElse(null)
                    ?.let { it.coerceIn(0, 30) * 1000 } ?: (1000L shl attempt)
                attempt++
                cancel.sleep(wait)
                continue
            }
            if (r.statusCode() !in 200..299) {
                throw RuntimeException("HTTP ${r.statusCode()} from $url: ${r.body().take(500)}")
            }
            return r.body()
        }
    }

    private companion object {
        val RETRYABLE = setOf(429, 500, 502, 503, 504, 529)
        const val MAX_RETRIES = 3
    }
}
