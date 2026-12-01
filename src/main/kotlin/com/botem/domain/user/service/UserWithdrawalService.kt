package com.botem.domain.user.service

import com.botem.domain.account.service.PayoutAccountService
import com.botem.domain.auth.service.RefreshTokenService
import com.botem.domain.user.entity.UserStatus
import com.botem.domain.user.exception.UserErrorCode
import com.botem.domain.user.repository.UserRepository
import com.botem.global.exception.BusinessException
import com.botem.global.outbox.OutboxEventRecorder
import com.botem.global.outbox.OutboxEventType
import java.time.LocalDateTime
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class UserWithdrawalService(
    private val userRepository: UserRepository,
    private val refreshTokenService: RefreshTokenService,
    private val payoutAccountService: PayoutAccountService,
    private val activeFundingChecker: ActiveFundingChecker,
    private val eventPublisher: ApplicationEventPublisher,
    private val userStatusCache: UserStatusCache,
    private val outboxEventRecorder: OutboxEventRecorder,
) {

    @Transactional
    fun withdraw(userId: Long) {
        val user = userRepository.findByIdForUpdate(userId)
            ?: throw BusinessException(UserErrorCode.USER_NOT_FOUND)

        if (user.status == UserStatus.WITHDRAWN) {
            return
        }

        if (activeFundingChecker.existsByUserId(userId)) {
            throw BusinessException(UserErrorCode.ACTIVE_FUNDING_EXISTS)
        }

        refreshTokenService.deleteAllOf(userId)
        payoutAccountService.deleteAllOf(userId)
        userStatusCache.blockCaching(userId)
        user.withdraw(LocalDateTime.now())
        eventPublisher.publishEvent(UserWithdrawnEvent(userId))
        // 프로필 이미지 정리는 S3 호출이라 탈퇴와 함께 커밋되는 Outbox로 넘겨, 서버가 죽거나 S3가 실패해도 재시도한다
        outboxEventRecorder.record(OutboxEventType.USER_WITHDRAWN, userId)
    }
}
