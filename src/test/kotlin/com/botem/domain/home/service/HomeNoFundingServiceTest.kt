package com.botem.domain.home.service

import com.botem.domain.funding.entity.FundingType
import com.botem.domain.home.dto.response.HomeFundingCardResponse
import com.botem.domain.home.dto.response.HomeFundingCardType
import com.botem.domain.home.dto.response.HomeFundingListResponse
import com.botem.domain.home.dto.response.HomeNoFundingState
import com.botem.domain.user.entity.User
import com.botem.domain.user.repository.UserRepository
import com.botem.domain.wish.entity.Wish
import com.botem.domain.wish.repository.WishRepository
import com.botem.global.exception.BusinessException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.BDDMockito.given
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.PageRequest
import org.springframework.data.domain.Sort
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.MonthDay
import java.time.ZoneId
import java.util.Optional
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HomeNoFundingServiceTest {

    private val homeFundingService = mock(HomeFundingService::class.java)
    private val userRepository = mock(UserRepository::class.java)
    private val wishRepository = mock(WishRepository::class.java)
    private val service = HomeNoFundingService(
        homeFundingService = homeFundingService,
        userRepository = userRepository,
        wishRepository = wishRepository,
        clock = Clock.fixed(Instant.parse("2026-11-08T03:00:00Z"), ZoneId.of("Asia/Seoul")),
    )

    @Test
    fun `이름이 있으면 카카오 닉네임 대신 이름을 표시한다`() {
        given(homeFundingService.getHomeFundings(USER_ID)).willReturn(emptyHomeFundings())
        given(userRepository.findById(USER_ID)).willReturn(Optional.of(user(MonthDay.of(12, 1), name = "이정민")))
        given(wishRepository.findAllByUserId(USER_ID, wishPageRequest()))
            .willReturn(PageImpl(emptyList(), wishPageRequest(), 0L))

        val response = service.getNoFundingHome(USER_ID)

        assertEquals("이정민", response.nickname)
    }

    @Test
    fun `펀딩이 없고 위시가 있으면 최신순 위시와 생일 D-day를 반환한다`() {
        val latestWish = wish(id = 2L, productName = "무선 헤드폰")
        val olderWish = wish(id = 1L, productName = "향수")
        given(homeFundingService.getHomeFundings(USER_ID)).willReturn(emptyHomeFundings())
        given(userRepository.findById(USER_ID)).willReturn(Optional.of(user(MonthDay.of(12, 1))))
        given(wishRepository.findAllByUserId(USER_ID, wishPageRequest()))
            .willReturn(PageImpl(listOf(latestWish, olderWish), wishPageRequest(), 12L))

        val response = service.getNoFundingHome(USER_ID)

        assertEquals(HomeNoFundingState.WISH_RECOMMENDATION, response.state)
        assertEquals("지유", response.nickname)
        assertEquals(23L, response.birthdayDday)
        assertEquals(listOf(2L, 1L), response.wishes.content.map { it.wishId })
        assertEquals("무선 헤드폰", response.wishes.content.first().productName)
        assertEquals(0, response.wishes.page)
        assertEquals(10, response.wishes.size)
        assertEquals(12L, response.wishes.totalElements)
        assertEquals(true, response.wishes.hasNext)
    }

    @Test
    fun `펀딩과 위시가 없고 생일까지 30일을 초과하면 빈 상태와 null D-day를 반환한다`() {
        given(homeFundingService.getHomeFundings(USER_ID)).willReturn(emptyHomeFundings())
        given(userRepository.findById(USER_ID)).willReturn(Optional.of(user(MonthDay.of(12, 9))))
        given(wishRepository.findAllByUserId(USER_ID, wishPageRequest()))
            .willReturn(PageImpl(emptyList(), wishPageRequest(), 0L))

        val response = service.getNoFundingHome(USER_ID)

        assertEquals(HomeNoFundingState.EMPTY, response.state)
        assertNull(response.birthdayDday)
        assertEquals(emptyList(), response.wishes.content)
        assertEquals(false, response.wishes.hasNext)
    }

    @Test
    fun `생일까지 정확히 30일이면 D-day를 반환한다`() {
        given(homeFundingService.getHomeFundings(USER_ID)).willReturn(emptyHomeFundings())
        given(userRepository.findById(USER_ID)).willReturn(Optional.of(user(MonthDay.of(12, 8))))
        given(wishRepository.findAllByUserId(USER_ID, wishPageRequest()))
            .willReturn(PageImpl(emptyList(), wishPageRequest(), 0L))

        val response = service.getNoFundingHome(USER_ID)

        assertEquals(30L, response.birthdayDday)
    }

    @Test
    fun `페이지 크기가 최대값을 초과하면 조회하지 않고 예외를 반환한다`() {
        val exception = assertThrows<BusinessException> {
            service.getNoFundingHome(USER_ID, page = 0, size = 21)
        }

        assertEquals("COMMON_001", exception.errorCode.code)
        verifyNoInteractions(homeFundingService, userRepository, wishRepository)
    }

    @Test
    fun `홈에 표시할 펀딩이 있으면 위시를 조회하지 않고 펀딩 있음 상태를 반환한다`() {
        given(userRepository.findById(USER_ID)).willReturn(Optional.of(user(MonthDay.of(12, 1))))
        given(homeFundingService.getHomeFundings(USER_ID)).willReturn(
            HomeFundingListResponse(
                fundingCards = listOf(homeFundingCard()),
                activeFundingCount = 1,
                canOpenFunding = true,
            ),
        )

        val response = service.getNoFundingHome(USER_ID)

        assertEquals(HomeNoFundingState.HAS_FUNDING, response.state)
        assertEquals("지유", response.nickname)
        assertNull(response.birthdayDday)
        assertEquals(emptyList(), response.wishes.content)
        assertEquals(0L, response.wishes.totalElements)
        verifyNoInteractions(wishRepository)
    }

    private fun emptyHomeFundings(): HomeFundingListResponse =
        HomeFundingListResponse(
            fundingCards = emptyList(),
            activeFundingCount = 0,
            canOpenFunding = true,
        )

    private fun homeFundingCard(): HomeFundingCardResponse =
        HomeFundingCardResponse(
            fundingId = 10L,
            shareKey = "0123456789abcdef0123456789abcdef",
            cardType = HomeFundingCardType.IN_PROGRESS,
            fundingType = FundingType.BIRTHDAY,
            productName = "무선 헤드폰",
            productImageUrl = "https://image.example.com/product.jpg",
            targetAmount = 100_000L,
            participantCount = 3L,
            remainingDays = 7L,
            confirmedPercentage = 50,
            pendingPercentage = 10,
            pendingContributionCount = 1L,
            deadline = LocalDateTime.of(2026, 11, 15, 23, 59, 59),
        )

    private fun wishPageRequest(): PageRequest =
        PageRequest.of(
            0,
            10,
            Sort.by(
                Sort.Order.desc("createdAt"),
                Sort.Order.desc("id"),
            ),
        )

    private fun user(birthday: MonthDay, name: String? = null): User =
        User(
            kakaoId = 12345L,
            nickname = "지유",
            profileImageUrl = null,
            birthday = birthday,
            name = name,
        )

    private fun wish(
        id: Long,
        productName: String,
    ): Wish =
        Wish(
            userId = USER_ID,
            productName = productName,
            productImageUrl = "https://image.example.com/$id.jpg",
            price = 100_000L,
            productUrl = "https://shop.example.com/$id",
        ).also { setField(it, "id", id) }

    private fun setField(target: Any, fieldName: String, value: Any) {
        target.javaClass.getDeclaredField(fieldName).apply {
            isAccessible = true
            set(target, value)
        }
    }

    companion object {
        private const val USER_ID = 1L
    }
}
