package com.botem.domain.friend.dto.response

import com.botem.domain.friend.repository.projection.FriendProjection
import com.botem.domain.user.entity.daysUntilNextBirthday
import com.botem.global.file.FileUrl
import com.fasterxml.jackson.annotation.JsonFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.MonthDay

data class FriendResponse(
    val userId: Long,
    val name: String,
    @FileUrl val profileImageUrl: String?,
    @get:JsonFormat(pattern = "MM-dd")
    val birthday: MonthDay?,
    val birthdayDday: Long?,
    val wishCount: Long,
    val fundingInProgress: Boolean,
    val surpriseFundingInProgress: Boolean,
    // 진행 중인 생일 펀딩의 마감 시각(여러 개면 가장 빠른 것). FE가 배지를 다시 조회할 시점을 잡는 데 쓴다
    val fundingDeadline: LocalDateTime?,
) {
    companion object {
        fun from(
            friend: FriendProjection,
            today: LocalDate,
            fundingInProgress: Boolean,
            surpriseFundingInProgress: Boolean,
            fundingDeadline: LocalDateTime?,
        ): FriendResponse =
            FriendResponse(
                userId = friend.userId,
                // 홈·서프라이즈 카드와 같이 이름을 우선하고 온보딩 전이면 카카오 닉네임
                name = friend.name ?: friend.nickname,
                profileImageUrl = friend.profileImageUrl,
                birthday = friend.birthday,
                birthdayDday = friend.birthday?.daysUntilNextBirthday(today),
                wishCount = friend.wishCount,
                fundingInProgress = fundingInProgress,
                surpriseFundingInProgress = surpriseFundingInProgress,
                fundingDeadline = fundingDeadline,
            )
    }
}
