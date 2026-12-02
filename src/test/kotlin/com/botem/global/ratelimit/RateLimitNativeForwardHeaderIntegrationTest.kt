package com.botem.global.ratelimit

import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.TestPropertySource
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals

// MockMvc를 거치지 않고 Tomcat RemoteIpValve가 X-Forwarded-For를 처리한 뒤 요청 제한 필터가 실행되는지 검증한다.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test", "lab")
@TestPropertySource(
    properties = [
        "rate-limit.guest-access-per-minute=2",
        "server.tomcat.remoteip.internal-proxies=127\\.0\\.0\\.1",
    ],
)
@Import(RateLimitIntegrationTest.InMemoryCounterConfig::class)
class RateLimitNativeForwardHeaderIntegrationTest {

    @LocalServerPort
    private var port: Int = 0

    private val client = HttpClient.newHttpClient()

    @Test
    fun `신뢰 프록시가 처리한 마지막 XFF IP를 기준으로 요청을 제한한다`() {
        assertEquals(404, guestAccess("spoofed-a, 198.51.100.10").statusCode())
        assertEquals(404, guestAccess("spoofed-b, 198.51.100.10").statusCode())
        assertEquals(429, guestAccess("spoofed-c, 198.51.100.10").statusCode())
        assertEquals(404, guestAccess("spoofed-d, 198.51.100.11").statusCode())
    }

    private fun guestAccess(forwardedFor: String): HttpResponse<String> =
        client.send(
            HttpRequest.newBuilder(
                URI("http://127.0.0.1:$port/api/fundings/share/$MISSING_SHARE_KEY/contributions/guest/access"),
            ).header("X-Forwarded-For", forwardedFor)
                .header("X-Real-IP", "spoofed-real-ip")
                .header("Content-Type", MediaType.APPLICATION_JSON_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString("""{ "participantName": "민지", "guestPassword": "1234" }"""))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    companion object {
        private const val MISSING_SHARE_KEY = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"
    }
}
