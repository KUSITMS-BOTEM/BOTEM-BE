package com.botem.domain.auth.client

import com.botem.global.exception.AuthErrorCode
import com.botem.global.exception.BusinessException
import com.botem.global.property.KakaoProperties
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import org.junit.jupiter.api.Test
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.boot.env.YamlPropertySourceLoader
import org.springframework.core.io.ClassPathResource
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class KakaoOAuthClientTest {

    private val restClientBuilder = RestClient.builder()
    private val circuitBreakerRegistry = CircuitBreakerRegistry.ofDefaults()

    // 클라이언트가 builder로 RestClient를 만들기 전에 가짜 서버를 연결해야 카카오 호출을 가로챈다
    private val kakaoServer = MockRestServiceServer.bindTo(restClientBuilder).build()

    private val client = KakaoOAuthClient(
        KakaoProperties(
            clientId = "client-id",
            clientSecret = "client-secret",
            redirectUri = REDIRECT_URI,
            allowedRedirectUris = emptyList(),
        ),
        restClientBuilder,
        circuitBreakerRegistry,
    )

    @Test
    fun `인가 코드로 토큰을 발급받아 카카오 회원 정보를 조회한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andExpect(method(HttpMethod.POST))
            .andExpect(
                content().formData(
                    LinkedMultiValueMap<String, String>().apply {
                        add("grant_type", "authorization_code")
                        add("client_id", "client-id")
                        add("client_secret", "client-secret")
                        add("redirect_uri", REDIRECT_URI)
                        add("code", "auth-code")
                    },
                ),
            )
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andExpect(method(HttpMethod.GET))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer kakao-token"))
            .andRespond(
                withSuccess(
                    """
                    {
                      "id": 12345,
                      "kakao_account": {
                        "profile": { "nickname": "지유", "profile_image_url": "https://k.kakaocdn.net/jiyu.jpg" },
                        "email": "jiyu@kakao.com",
                        "is_email_valid": true,
                        "is_email_verified": true
                      }
                    }
                    """,
                    MediaType.APPLICATION_JSON,
                ),
            )

        // 친구 목록은 100명 단위로 다음 페이지가 없을 때까지 조회한다
        kakaoServer.expect(requestTo(friendsUri(offset = 0)))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer kakao-token"))
            .andRespond(
                withSuccess(
                    """{ "elements": [{ "id": 2, "uuid": "u2" }, { "id": 3, "uuid": "u3" }], "total_count": 3, "after_url": "next" }""",
                    MediaType.APPLICATION_JSON,
                ),
            )
        kakaoServer.expect(requestTo(friendsUri(offset = 100)))
            .andRespond(
                withSuccess(
                    """{ "elements": [{ "id": 4, "uuid": "u4" }], "total_count": 3, "after_url": null }""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        val profile = client.login("auth-code", null)
        val userInfo = profile.userInfo

        kakaoServer.verify()
        assertEquals(listOf(2L, 3L, 4L), profile.friendKakaoIds)
        assertEquals(12345L, userInfo.id)
        assertEquals("지유", userInfo.kakaoAccount?.profile?.nickname)
        assertEquals("https://k.kakaocdn.net/jiyu.jpg", userInfo.kakaoAccount?.profile?.profileImageUrl)
        assertEquals("jiyu@kakao.com", userInfo.kakaoAccount?.verifiedEmail())
    }

    @Test
    fun `토큰 발급에 실패하면 회원 정보를 조회하지 않고 카카오 로그인 실패로 응답한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI)).andRespond(withStatus(HttpStatus.UNAUTHORIZED))

        val exception = assertFailsWith<BusinessException> { client.login("expired-code", null) }

        kakaoServer.verify()
        assertEquals(AuthErrorCode.KAKAO_LOGIN_FAILED, exception.errorCode)
    }

    @Test
    fun `회원 정보 조회에 실패하면 카카오 로그인 실패로 응답한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))

        val exception = assertFailsWith<BusinessException> { client.login("auth-code", null) }

        kakaoServer.verify()
        assertEquals(AuthErrorCode.KAKAO_LOGIN_FAILED, exception.errorCode)
    }

    @Test
    fun `친구 목록 조회에 실패하면 친구 없이 로그인을 계속한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        // 친구 목록 제공에 동의하지 않은 사용자 등
        kakaoServer.expect(requestTo(friendsUri(offset = 0))).andRespond(withStatus(HttpStatus.FORBIDDEN))

        val profile = client.login("auth-code", null)

        kakaoServer.verify()
        assertEquals(12345L, profile.userInfo.id)
        assertEquals(emptyList(), profile.friendKakaoIds)
    }

    @Test
    fun `카카오 회로가 열려 있으면 외부 호출 없이 일시 장애로 응답한다`() {
        circuitBreakerRegistry.circuitBreaker("kakao").transitionToOpenState()

        val exception = assertFailsWith<BusinessException> { client.login("auth-code", null) }

        assertEquals(AuthErrorCode.KAKAO_UNAVAILABLE, exception.errorCode)
    }

    @Test
    fun `수동 동기화 인증은 HALF_OPEN에서 토큰과 회원 정보 조회를 한 호출로 기록한다`() {
        val circuitBreaker = circuitBreakerRegistry.circuitBreaker("kakaoSyncAuth")
        circuitBreaker.transitionToOpenState()
        circuitBreaker.transitionToHalfOpenState()
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(friendsUri(offset = 0)))
            .andRespond(withSuccess("""{ "elements": [], "after_url": null }""", MediaType.APPLICATION_JSON))

        client.getFriendSyncProfile("auth-code", null, 12345L)

        assertEquals(1, circuitBreaker.metrics.numberOfSuccessfulCalls)
        kakaoServer.verify()
    }

    @Test
    fun `수동 동기화는 카카오 친구 제공 동의가 없으면 동의 필요 오류를 반환한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(friendsUri(offset = 0))).andRespond(withStatus(HttpStatus.FORBIDDEN))

        val exception = assertFailsWith<BusinessException> { client.getFriendSyncProfile("auth-code", null, 12345L) }

        kakaoServer.verify()
        assertEquals(AuthErrorCode.KAKAO_FRIENDS_CONSENT_REQUIRED, exception.errorCode)
    }

    @Test
    fun `수동 동기화는 카카오 친구 조회의 서버 오류를 일시 장애로 구분한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(friendsUri(offset = 0))).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))

        val exception = assertFailsWith<BusinessException> { client.getFriendSyncProfile("auth-code", null, 12345L) }

        kakaoServer.verify()
        assertEquals(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE, exception.errorCode)
    }

    @Test
    fun `친구 조회 회로가 열려도 필수 로그인은 친구 없이 계속한다`() {
        circuitBreakerRegistry.circuitBreaker("kakaoFriends").transitionToOpenState()
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))

        val profile = client.login("auth-code", null)

        kakaoServer.verify()
        assertEquals(12345L, profile.userInfo.id)
        assertEquals(emptyList(), profile.friendKakaoIds)
    }

    @Test
    fun `수동 동기화는 카카오 계정 ID와 친구 목록을 함께 반환한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(friendsUri(offset = 0)))
            .andRespond(withSuccess("""{ "elements": [{ "id": 2 }, { "id": 3 }], "after_url": null }""", MediaType.APPLICATION_JSON))

        val profile = client.getFriendSyncProfile("auth-code", null, 12345L)

        kakaoServer.verify()
        assertEquals(12345L, profile.kakaoId)
        assertEquals(listOf(2L, 3L), profile.friendKakaoIds)
    }

    @Test
    fun `수동 동기화는 중간 페이지에 본문이 없으면 부분 결과 대신 오류를 반환한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(friendsUri(offset = 0)))
            .andRespond(withSuccess("""{ "elements": [{ "id": 2 }], "after_url": "next" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(friendsUri(offset = 100))).andRespond(withStatus(HttpStatus.NO_CONTENT))

        val exception = assertFailsWith<BusinessException> { client.getFriendSyncProfile("auth-code", null, 12345L) }

        assertEquals(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE, exception.errorCode)
        assertEquals(1, circuitBreakerRegistry.circuitBreaker("kakaoSyncFriends").metrics.numberOfFailedCalls)
        kakaoServer.verify()
    }

    @Test
    fun `수동 동기화 회로 설정은 빈 본문 예외를 실패 집계 대상으로 등록한다`() {
        val properties = YamlPropertySourceLoader().load("application", ClassPathResource("application.yaml"))
        val exceptionClassName = KakaoFriendsEmptyBodyException::class.java.name

        assertTrue(properties.any { source ->
            (0..5).any { index ->
                source.getProperty("resilience4j.circuitbreaker.instances.kakaoSyncFriends.record-exceptions[$index]") == exceptionClassName
            }
        })
    }

    @Test
    fun `수동 동기화는 정상적으로 전달된 빈 친구 목록은 성공한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(friendsUri(offset = 0)))
            .andRespond(withSuccess("""{ "elements": [], "after_url": null }""", MediaType.APPLICATION_JSON))

        assertEquals(emptyList(), client.getFriendSyncProfile("auth-code", null, 12345L).friendKakaoIds)
        kakaoServer.verify()
    }

    @Test
    fun `로그인은 친구 목록 본문이 없어도 기존처럼 계속한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(friendsUri(offset = 0))).andRespond(withStatus(HttpStatus.NO_CONTENT))

        assertEquals(emptyList(), client.login("auth-code", null).friendKakaoIds)
        kakaoServer.verify()
    }

    @Test
    fun `수동 동기화에서 마지막 허용 페이지에도 다음 페이지가 있으면 실패한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        repeat(50) { page ->
            kakaoServer.expect(requestTo(friendsUri(offset = page * 100)))
                .andRespond(withSuccess("""{ "elements": [{ "id": 2 }], "after_url": "next" }""", MediaType.APPLICATION_JSON))
        }

        val exception = assertFailsWith<BusinessException> { client.getFriendSyncProfile("auth-code", null, 12345L) }

        assertEquals(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE, exception.errorCode)
        kakaoServer.verify()
    }

    @Test
    fun `수동 동기화에서 마지막 허용 페이지가 끝이면 성공한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        repeat(50) { page ->
            val afterUrl = if (page == 49) "null" else "\"next\""
            kakaoServer.expect(requestTo(friendsUri(offset = page * 100)))
                .andRespond(withSuccess("""{ "elements": [{ "id": 2 }], "after_url": $afterUrl }""", MediaType.APPLICATION_JSON))
        }

        val profile = client.getFriendSyncProfile("auth-code", null, 12345L)

        assertEquals(50, profile.friendKakaoIds.size)
        kakaoServer.verify()
    }

    @Test
    fun `로그인은 페이지 상한을 넘어도 기존처럼 조회한 친구 목록으로 계속한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        repeat(50) { page ->
            kakaoServer.expect(requestTo(friendsUri(offset = page * 100)))
                .andRespond(withSuccess("""{ "elements": [{ "id": 2 }], "after_url": "next" }""", MediaType.APPLICATION_JSON))
        }

        val profile = client.login("auth-code", null)

        assertEquals(50, profile.friendKakaoIds.size)
        kakaoServer.verify()
    }

    @Test
    fun `다른 카카오 계정이면 친구 목록을 호출하기 전에 계정 불일치를 반환한다`() {
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))

        val exception = assertFailsWith<BusinessException> {
            client.getFriendSyncProfile("auth-code", null, 999L)
        }

        assertEquals(com.botem.domain.friend.exception.FriendErrorCode.KAKAO_ACCOUNT_MISMATCH, exception.errorCode)
        kakaoServer.verify()
    }

    @Test
    fun `수동 동기화는 친구 조회 회로가 열리면 실패를 빈 목록으로 바꾸지 않는다`() {
        circuitBreakerRegistry.circuitBreaker("kakaoSyncFriends").transitionToOpenState()
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))

        val exception = assertFailsWith<BusinessException> { client.getFriendSyncProfile("auth-code", null, 12345L) }

        kakaoServer.verify()
        assertEquals(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE, exception.errorCode)
    }

    @Test
    fun `수동 동기화 회로가 열려도 로그인과 자동 친구 조회는 계속된다`() {
        circuitBreakerRegistry.circuitBreaker("kakaoSyncAuth").transitionToOpenState()
        circuitBreakerRegistry.circuitBreaker("kakaoSyncFriends").transitionToOpenState()
        kakaoServer.expect(requestTo(TOKEN_URI))
            .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(USER_INFO_URI))
            .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        kakaoServer.expect(requestTo(friendsUri(offset = 0)))
            .andRespond(withSuccess("""{ "elements": [{ "id": 2 }], "after_url": null }""", MediaType.APPLICATION_JSON))

        val exception = assertFailsWith<BusinessException> { client.getFriendSyncProfile("code", null, 12345L) }
        val profile = client.login("code", null)

        assertEquals(AuthErrorCode.KAKAO_UNAVAILABLE, exception.errorCode)
        assertEquals(listOf(2L), profile.friendKakaoIds)
        kakaoServer.verify()
    }

    @Test
    fun `수동 친구 조회 회로가 열려도 로그인 친구 조회는 계속된다`() {
        circuitBreakerRegistry.circuitBreaker("kakaoSyncFriends").transitionToOpenState()
        repeat(2) {
            kakaoServer.expect(requestTo(TOKEN_URI))
                .andRespond(withSuccess("""{ "access_token": "kakao-token" }""", MediaType.APPLICATION_JSON))
            kakaoServer.expect(requestTo(USER_INFO_URI))
                .andRespond(withSuccess("""{ "id": 12345, "kakao_account": {} }""", MediaType.APPLICATION_JSON))
        }
        kakaoServer.expect(requestTo(friendsUri(offset = 0)))
            .andRespond(withSuccess("""{ "elements": [{ "id": 2 }], "after_url": null }""", MediaType.APPLICATION_JSON))

        val exception = assertFailsWith<BusinessException> { client.getFriendSyncProfile("code", null, 12345L) }
        val profile = client.login("code", null)

        assertEquals(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE, exception.errorCode)
        assertEquals(listOf(2L), profile.friendKakaoIds)
        kakaoServer.verify()
    }

    private fun friendsUri(offset: Int) = "https://kapi.kakao.com/v1/api/talk/friends?limit=100&offset=$offset"

    companion object {
        private const val REDIRECT_URI = "https://botem.me/auth/callback"
        private const val TOKEN_URI = "https://kauth.kakao.com/oauth/token"
        private const val USER_INFO_URI = "https://kapi.kakao.com/v2/user/me?secure_resource=true"
    }
}
