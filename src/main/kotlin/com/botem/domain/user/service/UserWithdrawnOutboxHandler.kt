package com.botem.domain.user.service

import com.botem.global.outbox.OutboxEventHandler
import com.botem.global.outbox.OutboxEventType
import org.springframework.stereotype.Component

// 탈퇴가 커밋된 뒤 회원 경로의 프로필 이미지를 지운다. 경로 전체 삭제라 여러 번 실행해도 결과가 같다
@Component
class UserWithdrawnOutboxHandler(
    private val profileImageService: ProfileImageService,
) : OutboxEventHandler {

    override val eventType = OutboxEventType.USER_WITHDRAWN

    override fun handle(aggregateId: Long) {
        profileImageService.deleteAllImages(aggregateId)
    }
}
