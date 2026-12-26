package com.musify.data.remote

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

expect fun createPlatformHttpClientEngine(): HttpClientEngineFactory<*>

val MusifyJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
}

fun createMusifyHttpClient(
    engineFactory: HttpClientEngineFactory<*> = createPlatformHttpClientEngine()
): HttpClient = HttpClient(engineFactory) { configureMusifyClient() }

fun createMusifyHttpClient(engine: HttpClientEngine): HttpClient =
    HttpClient(engine) { configureMusifyClient() }

/**
 * Dedicated streaming HTTP client for legally permitted offline audio downloads.
 * Avoids the API client's 20s request timeout and `Accept: application/json` header.
 */
fun createMusifyDownloadHttpClient(
    engineFactory: HttpClientEngineFactory<*> = createPlatformHttpClientEngine()
): HttpClient = HttpClient(engineFactory) {
    followRedirects = true
    install(HttpTimeout) {
        connectTimeoutMillis = 20_000L
        socketTimeoutMillis = 60_000L
        requestTimeoutMillis = 15 * 60_000L
    }
    defaultRequest {
        headers.append(HttpHeaders.UserAgent, "MUSIFY/1.0 (Android; Audio Download)")
        headers.append(HttpHeaders.Accept, "*/*")
    }
}

private fun HttpClientConfig<*>.configureMusifyClient() {
    install(ContentNegotiation) {
        json(MusifyJson)
    }
    install(HttpTimeout) {
        connectTimeoutMillis = 12_000L
        requestTimeoutMillis = 20_000L
        socketTimeoutMillis = 15_000L
    }
    defaultRequest {
        headers.append(HttpHeaders.UserAgent, "MUSIFY/1.0 (https://musify.app)")
        headers.append(HttpHeaders.Accept, "application/json")
    }
}

/**
 * Dedicated Ktor HttpClient with WebSockets installed for real-time Listen Together sync.
 */
fun createMusifyWebSocketHttpClient(
    engineFactory: HttpClientEngineFactory<*> = createPlatformHttpClientEngine()
): HttpClient = HttpClient(engineFactory) {
    install(io.ktor.client.plugins.websocket.WebSockets) {
        pingIntervalMillis = 20_000L
    }
    install(HttpTimeout) {
        connectTimeoutMillis = 12_000L
        socketTimeoutMillis = 60_000L
    }
    defaultRequest {
        headers.append(HttpHeaders.UserAgent, "MUSIFY/1.0 (ListenTogether)")
    }
}
