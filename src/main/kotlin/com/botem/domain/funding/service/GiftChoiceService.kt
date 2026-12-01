package com.botem.domain.funding.service

import com.botem.domain.funding.dto.response.GiftChoiceResponse
import com.botem.domain.funding.entity.FundingStatus
import com.botem.domain.funding.entity.FundingType
import com.botem.domain.funding.entity.GiftVerification
import com.botem.domain.funding.exception.FundingErrorCode
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.funding.repository.GiftVerificationRepository
import com.botem.global.exception.BusinessException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

// 구매(쿠팡 이동)를 누르면 지금 상품을 선물로 정하고 인증 대기를 만든다. 생일 펀딩은 개설자, 서프라이즈는 수령자가 인증한다
@Service
class GiftChoiceService(
    private val fundingRepository: FundingRepository,
    private val giftVerificationRepository: GiftVerificationRepository,
) {

    @Transactional
    fun choose(userId: Long, fundingId: Long): GiftChoiceResponse {
        val funding = fundingRepository.findByIdForUpdate(fundingId)
            ?.takeIf { it.status != FundingStatus.CANCELLED }
            ?: throw BusinessException(FundingErrorCode.FUNDING_NOT_FOUND)
        when (funding.type) {
            FundingType.BIRTHDAY -> {
                if (funding.ownerId != userId) {
                    throw BusinessException(FundingErrorCode.FUNDING_OWNER_ONLY)
                }
                funding.chooseGift()
            }

            FundingType.SURPRISE -> {
                if (funding.recipientId != userId) {
                    throw BusinessException(FundingErrorCode.SURPRISE_REVEAL_NOT_AVAILABLE)
                }
                if (funding.status !in SURPRISE_GIFT_CHOOSABLE_STATUSES) {
                    throw BusinessException(FundingErrorCode.GIFT_CHOICE_NOT_AVAILABLE)
                }
                // 인증 없이 선물 선택만으로 완료하던 시기의 서프라이즈는 인증 정보 없이 그대로 돌려준다
                if (funding.status == FundingStatus.COMPLETED) {
                    return GiftChoiceResponse.of(funding, giftVerificationRepository.findByFundingId(fundingId))
                }
                funding.beginGiftVerification()
            }
        }
        val verification = giftVerificationRepository.findByFundingId(fundingId)
            ?: giftVerificationRepository.save(GiftVerification(fundingId))

        return GiftChoiceResponse.of(funding, verification)
    }

    companion object {
        private val SURPRISE_GIFT_CHOOSABLE_STATUSES = setOf(
            FundingStatus.REVEALED,
            FundingStatus.WAITING_GIFT_VERIFICATION,
            FundingStatus.COMPLETED,
        )
    }
}
