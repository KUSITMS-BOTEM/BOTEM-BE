package com.botem.domain.auth.client

import com.fasterxml.jackson.annotation.JsonProperty
import java.time.MonthDay
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

data class KakaoUserInfoResponse(
    val id: Long,

    @JsonProperty("kakao_account")
    val kakaoAccount: KakaoAccount?,
) {
    data class KakaoAccount(
        val profile: Profile?,

        val email: String? = null,

        @JsonProperty("is_email_valid")
        val isEmailValid: Boolean? = null,

        @JsonProperty("is_email_verified")
        val isEmailVerified: Boolean? = null,

        // MMDD
        val birthday: String? = null,

        // SOLAR 또는 LUNAR
        @JsonProperty("birthday_type")
        val birthdayType: String? = null,
    ) {
        // 만료되었거나 인증되지 않은 이메일은 본인 이메일이라고 볼 수 없어 저장하지 않음
        fun verifiedEmail(): String? =
            email?.takeIf { isEmailValid == true && isEmailVerified == true }

        // 서비스는 음력을 구분하지 않으므로 음력 생일은 쓰지 않는다. 형식이 잘못돼도 로그인은 계속한다 (#292)
        fun solarBirthday(): MonthDay? {
            if (birthdayType == "LUNAR") {
                return null
            }
            return try {
                birthday?.let { MonthDay.parse(it, BIRTHDAY_FORMAT) }
            } catch (exception: DateTimeParseException) {
                null
            }
        }
    }

    data class Profile(
        val nickname: String?,

        @JsonProperty("profile_image_url")
        val profileImageUrl: String?,
    )

    companion object {
        private val BIRTHDAY_FORMAT = DateTimeFormatter.ofPattern("MMdd")
    }
}
