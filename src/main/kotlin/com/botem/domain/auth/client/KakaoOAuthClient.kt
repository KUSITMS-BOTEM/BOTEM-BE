package com.botem.domain.auth.client

import io.github.resilience4j.circuitbreaker.CallNotPermittedException
import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry
import com.botem.global.property.KakaoProperties
import com.botem.global.exception.AuthErrorCode
import com.botem.global.exception.BusinessException
import com.botem.domain.friend.exception.FriendErrorCode
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import org.springframework.web.client.body
import org.springframework.web.util.UriComponentsBuilder

@Component
class KakaoOAuthClient(
    private val kakaoProperties: KakaoProperties,
    restClientBuilder: RestClient.Builder,
    circuitBreakerRegistry: CircuitBreakerRegistry,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient = restClientBuilder.build()

    private val loginCircuitBreaker = circuitBreakerRegistry.circuitBreaker(KAKAO_CIRCUIT_BREAKER)
    private val friendsCircuitBreaker = circuitBreakerRegistry.circuitBreaker(KAKAO_FRIENDS_CIRCUIT_BREAKER)
    private val syncAuthCircuitBreaker = circuitBreakerRegistry.circuitBreaker(KAKAO_SYNC_AUTH_CIRCUIT_BREAKER)
    private val syncFriendsCircuitBreaker = circuitBreakerRegistry.circuitBreaker(KAKAO_SYNC_FRIENDS_CIRCUIT_BREAKER)

    fun getLoginUri(redirectUri: String?): String =
        UriComponentsBuilder.fromUriString(AUTHORIZE_URI)
            .queryParam("client_id", kakaoProperties.clientId)
            .queryParam("redirect_uri", resolveRedirectUri(redirectUri))
            .queryParam("response_type", "code")
            // scope를 지정하면 지정한 항목만 동의 화면에 나오므로 필수 항목도 함께 넣는다. birthday(#292)와 friends(#248)는 선택 동의
            .queryParam("scope", LOGIN_SCOPES)
            .encode()
            .toUriString()

    fun login(code: String, redirectUri: String?): KakaoLoginProfile {
        val authorizedUser = authorize(code, redirectUri, loginCircuitBreaker)

        return KakaoLoginProfile(
            userInfo = authorizedUser.userInfo,
            friendKakaoIds = requestFriendKakaoIdsOrEmpty(authorizedUser.accessToken),
        )
    }

    // 수동 동기화는 빈 친구 목록과 외부 조회 실패를 구분해야 하므로, 실패를 빈 목록으로 바꾸지 않는다.
    // 인가 코드와 카카오 회원 번호를 함께 반환해 호출자가 현재 보탬 회원과 같은 계정인지 검증할 수 있게 한다.
    fun getFriendSyncProfile(code: String, redirectUri: String?, expectedKakaoId: Long): KakaoFriendSyncProfile {
        val authorizedUser = authorize(code, redirectUri, syncAuthCircuitBreaker)

        if (authorizedUser.userInfo.id != expectedKakaoId) {
            throw BusinessException(FriendErrorCode.KAKAO_ACCOUNT_MISMATCH)
        }

        return KakaoFriendSyncProfile(
            kakaoId = authorizedUser.userInfo.id,
            friendKakaoIds = requestFriendKakaoIdsForSync(authorizedUser.accessToken),
        )
    }

    private fun authorize(code: String, redirectUri: String?, circuitBreaker: CircuitBreaker): KakaoAuthorizedUser {
        val resolvedRedirectUri = resolveRedirectUri(redirectUri)

        return try {
            circuitBreaker.executeSupplier {
                val accessToken = requestAccessToken(code, resolvedRedirectUri)
                val userInfo = restClient.get()
                    .uri(USER_INFO_URI)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                    .retrieve()
                    .body<KakaoUserInfoResponse>()
                    ?: throw BusinessException(AuthErrorCode.KAKAO_LOGIN_FAILED)

                KakaoAuthorizedUser(accessToken = accessToken, userInfo = userInfo)
            }
        } catch (exception: CallNotPermittedException) {
            log.warn("Kakao authorization circuit breaker is open: name={}", circuitBreaker.name)

            throw BusinessException(AuthErrorCode.KAKAO_UNAVAILABLE)
        } catch (exception: RestClientException) {
            log.warn("Kakao login request failed", exception)

            throw BusinessException(AuthErrorCode.KAKAO_LOGIN_FAILED)
        }
    }

    // 친구 목록은 부가 기능이라 동의 거부·권한 없음·카카오 오류가 나도 로그인은 계속한다.
    // 동의하지 않은 사용자의 오류 코드는 문서에 없어 모든 실패를 '친구 없음'으로 본다
    private fun requestFriendKakaoIdsOrEmpty(accessToken: String): List<Long> =
        try {
            requestFriendKakaoIds(accessToken, friendsCircuitBreaker)
        } catch (exception: CallNotPermittedException) {
            log.warn("Kakao friends request skipped because circuit breaker is open")

            emptyList()
        } catch (exception: RestClientException) {
            log.warn("Kakao friends request failed", exception)

            emptyList()
        }

    private fun requestFriendKakaoIdsForSync(accessToken: String): List<Long> =
        try {
            requestFriendKakaoIds(accessToken, syncFriendsCircuitBreaker, requireComplete = true)
        } catch (exception: CallNotPermittedException) {
            log.warn("Kakao friends sync skipped because circuit breaker is open")

            throw BusinessException(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE)
        } catch (exception: KakaoFriendsEmptyBodyException) {
            log.warn("Kakao friends sync returned an empty response body")

            throw BusinessException(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE)
        } catch (exception: RestClientResponseException) {
            if (exception.statusCode == HttpStatus.FORBIDDEN) {
                throw BusinessException(AuthErrorCode.KAKAO_FRIENDS_CONSENT_REQUIRED)
            }
            log.warn("Kakao friends sync request failed: status={}", exception.statusCode)

            throw BusinessException(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE)
        } catch (exception: RestClientException) {
            log.warn("Kakao friends sync request failed: type={}", exception.javaClass.simpleName)

            throw BusinessException(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE)
        }

    private fun requestFriendKakaoIds(
        accessToken: String,
        circuitBreaker: CircuitBreaker,
        requireComplete: Boolean = false,
    ): List<Long> {
        val friendKakaoIds = mutableListOf<Long>()
        for (page in 0 until MAX_FRIEND_PAGES) {
            val response = executeCall(circuitBreaker) {
                val body = restClient.get()
                    .uri(FRIENDS_URI, FRIENDS_PAGE_SIZE, page * FRIENDS_PAGE_SIZE)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer $accessToken")
                    .retrieve()
                    .body<KakaoFriendsResponse>()
                if (body == null && requireComplete) {
                    throw KakaoFriendsEmptyBodyException()
                }
                body
            }
            if (response == null) {
                break
            }
            response.elements.mapTo(friendKakaoIds) { it.id }
            if (response.afterUrl == null) {
                break
            }
            if (requireComplete && page == MAX_FRIEND_PAGES - 1) {
                log.warn("Kakao friends sync exceeded the page limit")
                throw BusinessException(AuthErrorCode.KAKAO_FRIENDS_UNAVAILABLE)
            }
        }

        return friendKakaoIds
    }

    private fun <T> executeCall(circuitBreaker: CircuitBreaker, request: () -> T): T =
        circuitBreaker.executeSupplier { request() }

    private fun requestAccessToken(code: String, redirectUri: String): String {
        val form = LinkedMultiValueMap<String, String>().apply {
            add("grant_type", "authorization_code")
            add("client_id", kakaoProperties.clientId)
            add("client_secret", kakaoProperties.clientSecret)
            add("redirect_uri", redirectUri)
            add("code", code)
        }

        return restClient.post()
            .uri(TOKEN_URI)
            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
            .body(form)
            .retrieve()
            .body<KakaoTokenResponse>()
            ?.accessToken
            ?: throw BusinessException(AuthErrorCode.KAKAO_LOGIN_FAILED)
    }

    // 카카오가 인가 코드를 임의 주소로 보내지 않도록 허용 목록과 정확히 일치하는 값만 사용
    private fun resolveRedirectUri(redirectUri: String?): String {
        if (redirectUri == null) return kakaoProperties.redirectUri
        if (redirectUri !in kakaoProperties.allowedRedirectUris) {
            throw BusinessException(AuthErrorCode.INVALID_REDIRECT_URI)
        }

        return redirectUri
    }

    private data class KakaoAuthorizedUser(
        val accessToken: String,
        val userInfo: KakaoUserInfoResponse,
    )

    companion object {
        private const val AUTHORIZE_URI = "https://kauth.kakao.com/oauth/authorize"
        private const val TOKEN_URI = "https://kauth.kakao.com/oauth/token"
        private const val USER_INFO_URI = "https://kapi.kakao.com/v2/user/me?secure_resource=true"
        private const val FRIENDS_URI = "https://kapi.kakao.com/v1/api/talk/friends?limit={limit}&offset={offset}"
        private const val LOGIN_SCOPES = "profile_nickname,profile_image,account_email,birthday,friends"
        private const val FRIENDS_PAGE_SIZE = 100
        private const val KAKAO_CIRCUIT_BREAKER = "kakao"
        private const val KAKAO_FRIENDS_CIRCUIT_BREAKER = "kakaoFriends"
        private const val KAKAO_SYNC_AUTH_CIRCUIT_BREAKER = "kakaoSyncAuth"
        private const val KAKAO_SYNC_FRIENDS_CIRCUIT_BREAKER = "kakaoSyncFriends"

        // ponytail: 로그인마다 최대 5,000명까지만 연결한다. 친구가 더 많은 사용자가 생기면 비동기 동기화로 옮긴다
        private const val MAX_FRIEND_PAGES = 50
    }
}
