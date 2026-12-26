package com.musify.data

import com.musify.core.result.AppError
import com.musify.core.result.AppResult
import com.musify.data.remote.sync.KtorListenTogetherClient
import com.musify.domain.model.ListenTogetherConnectionStatus
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ListenTogetherConfigAndSyncTest {

    @Test
    fun urlValidation_acceptsValidHttpAndWsAndRejectsMalformedOrSecretBearingUrls() {
        assertEquals(
            "https://sync.example.com",
            KtorListenTogetherClient.normalizeServerUrl("https://sync.example.com/")
        )
        assertEquals(
            "wss://sync.example.com/ws/listen-together",
            KtorListenTogetherClient.toWebSocketUrl("https://sync.example.com")
        )
        assertEquals(
            "wss://sync.example.com/custom/ws/listen-together",
            KtorListenTogetherClient.toWebSocketUrl("https://sync.example.com/custom/")
        )
        assertEquals(
            "ws://10.0.2.2:8080/ws/listen-together",
            KtorListenTogetherClient.toWebSocketUrl("http://10.0.2.2:8080")
        )
        assertEquals(
            "ws://127.0.0.1:8080/ws/listen-together",
            KtorListenTogetherClient.toWebSocketUrl("ws://127.0.0.1:8080/ws/listen-together")
        )
        assertEquals(
            "wss://sync.example.com/ws/listen-together",
            KtorListenTogetherClient.toWebSocketUrl("wss://sync.example.com/ws/listen-together")
        )

        // Rejected invalid URLs
        assertNull(KtorListenTogetherClient.normalizeServerUrl(""))
        assertNull(KtorListenTogetherClient.normalizeServerUrl("   "))
        assertNull(KtorListenTogetherClient.normalizeServerUrl("ftp://sync.example.com"))
        assertNull(KtorListenTogetherClient.normalizeServerUrl("sync.example.com"))
        assertNull(KtorListenTogetherClient.normalizeServerUrl("https://"))
        assertNull(KtorListenTogetherClient.normalizeServerUrl("https://bad host.com"))
        assertNull(KtorListenTogetherClient.normalizeServerUrl("https://user:pass@sync.example.com"))
        assertNull(KtorListenTogetherClient.normalizeServerUrl("https://sync.example.com:99999"))
        assertNull(KtorListenTogetherClient.normalizeServerUrl("https://sync.example.com:0"))

        // Query strings and userinfo redacted cleanly for logs
        assertEquals(
            "https://sync.example.com/ws/listen-together",
            KtorListenTogetherClient.sanitizeUrlForLog("https://sync.example.com/ws/listen-together?token=secret")
        )
    }

    @Test
    fun client_startsNotConfiguredWhenDefaultBlankAndRejectsInvalidUrlWithoutFakeConnected() = runTest {
        val mockEngine = MockEngine { respond("unavailable", HttpStatusCode.ServiceUnavailable) }
        val client = KtorListenTogetherClient(
            httpClient = HttpClient(mockEngine) { install(WebSockets) },
            defaultBaseUrlProvider = { "" },
            connectHandshakeTimeoutMs = 2_000L
        )
        assertEquals(ListenTogetherConnectionStatus.NOT_CONFIGURED, client.state.value.connectionStatus)

        val invalidRes = client.connect("not-a-url")
        assertIs<AppError.ValidationError>(assertIs<AppResult.Error>(invalidRes).error)
        assertTrue(client.state.value.connectionStatus != ListenTogetherConnectionStatus.CONNECTED)

        val unavailableRes = client.connect("https://unreachable.example.com")
        assertIs<AppError.ProviderUnavailable>(assertIs<AppResult.Error>(unavailableRes).error)
        assertEquals(ListenTogetherConnectionStatus.ERROR, client.state.value.connectionStatus)

        // Disconnect clears session cleanly without inventing a connected state
        client.disconnect()
        assertTrue(client.state.value.connectionStatus != ListenTogetherConnectionStatus.CONNECTED)
    }
}
