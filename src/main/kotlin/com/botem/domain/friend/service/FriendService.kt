package com.botem.domain.friend.service

import com.botem.domain.friend.dto.response.FriendListResponse
import com.botem.domain.friend.dto.response.FriendResponse
import com.botem.domain.friend.dto.response.KakaoFriendConnectionResult
import com.botem.domain.friend.entity.FriendRemoval
import com.botem.domain.friend.entity.Friendship
import com.botem.domain.friend.exception.FriendErrorCode
import com.botem.domain.friend.repository.FriendRemovalRepository
import com.botem.domain.friend.repository.FriendshipRepository
import com.botem.domain.funding.entity.FundingType
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.user.entity.UserStatus
import com.botem.domain.user.repository.UserRepository
import com.botem.domain.user.service.UserService
import com.botem.domain.user.service.UserWithdrawnEvent
import com.botem.global.exception.BusinessException
import java.text.Collator
import java.time.Clock
import java.time.LocalDateTime
import java.util.Locale
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional

@Service
class FriendService(
    private val friendshipRepository: FriendshipRepository,
    private val friendRemovalRepository: FriendRemovalRepository,
    private val userRepository: UserRepository,
    private val userService: UserService,
    private val fundingRepository: FundingRepository,
    private val clock: Clock,
) {

    // 친구 요청·수락 없이 친구의 위시 프로필(초대 링크)에서 로그인하면 서로 친구가 된다.
    // REPEATABLE READ면 첫 조회 시점 스냅샷이 고정돼 잠금 대기 중 커밋된 친구 관계·탈퇴를 못 보므로,
    // READ COMMITTED로 잠금 이후 조회가 최신 커밋 값을 읽게 한다 (중복 확인에 잠금 읽기를 쓰면 gap lock 교착 위험)
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun addFriend(userId: Long, wishProfileKey: String) {
        val friend = userRepository.findByWishProfileKey(wishProfileKey)
            ?.takeIf { it.status == UserStatus.ACTIVE }
            ?: throw BusinessException(FriendErrorCode.FRIEND_TARGET_NOT_FOUND)

        if (friend.id == userId) {
            return
        }

        // 두 회원 행을 id 순서로 잠가 같은 쌍의 동시 요청을 직렬화하고 교착을 피한다
        listOf(userId, friend.id).sorted().forEach { userService.lockUser(it) }

        // 영속성 컨텍스트의 friend는 갱신되지 않으므로 상태 값을 DB에서 다시 읽어 잠금 대기 중 탈퇴를 막는다
        if (userRepository.findStatusById(friend.id) != UserStatus.ACTIVE) {
            throw BusinessException(FriendErrorCode.FRIEND_TARGET_NOT_FOUND)
        }

        if (friendshipRepository.existsByUserIdAndFriendId(userId, friend.id)) {
            return
        }

        friendshipRepository.saveAll(listOf(Friendship(userId, friend.id), Friendship(friend.id, userId)))
        friendRemovalRepository.deleteBetween(userId, friend.id)
    }

    // 카카오톡 친구 중 활성 보탬 회원과 양방향 친구 관계를 맺는다 (#248). 둘 중 누구라도 직접 삭제한 친구는 다시 맺지 않는다.
    // 후보 회원을 id 순서로 잠가, 같은 친구 쌍을 동시에 동기화하거나 초대 링크로 추가해도 관계를 한 번만 만든다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun connectKakaoFriends(userId: Long, friendKakaoIds: Collection<Long>): KakaoFriendConnectionResult {
        return connectKakaoFriends(userId, friendKakaoIds, expectedKakaoId = null)
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    fun syncKakaoFriends(
        userId: Long,
        expectedKakaoId: Long,
        friendKakaoIds: Collection<Long>,
    ): KakaoFriendConnectionResult {
        // 잠금 전 스칼라 조회로 불일치 요청을 거절한다. 최종 검증은 기존 잠금 이후에도 수행한다.
        userRepository.findKakaoIdById(userId)?.let { validateKakaoAccount(it, expectedKakaoId) }
        return connectKakaoFriends(userId, friendKakaoIds, expectedKakaoId)
    }

    private fun connectKakaoFriends(
        userId: Long,
        friendKakaoIds: Collection<Long>,
        expectedKakaoId: Long?,
    ): KakaoFriendConnectionResult {
        val distinctKakaoFriendIds = friendKakaoIds.toSet()
        if (distinctKakaoFriendIds.isEmpty()) {
            val syncedAt = markKakaoFriendSynced(userId, expectedKakaoId)

            return KakaoFriendConnectionResult.empty(syncedAt)
        }

        val initialCandidateIds = userRepository.findAllByKakaoIdInAndStatus(distinctKakaoFriendIds, UserStatus.ACTIVE)
            .map { it.id }
            .filter { it != userId }
        if (initialCandidateIds.isEmpty()) {
            val syncedAt = markKakaoFriendSynced(userId, expectedKakaoId)

            return KakaoFriendConnectionResult(syncedAt = syncedAt, kakaoFriendCount = distinctKakaoFriendIds.size)
        }

        // 로그인 자동 연결은 실제로 새 관계가 생길 수 있는 후보만 잠근다.
        // 이미 연결됐거나 삭제 이력이 있는 후보까지 잠그면 부가 기능이 로그인 응답을 불필요하게 지연시킬 수 있다.
        val initiallyConnectedIds = friendshipRepository.findFriendIds(userId, initialCandidateIds).toSet()
        val initiallyRemovedIds = friendRemovalRepository.findRemovedCounterpartIds(userId, initialCandidateIds).toSet()
        val initialNewFriendIds = initialCandidateIds - initiallyConnectedIds - initiallyRemovedIds
        if (expectedKakaoId == null && initialNewFriendIds.isEmpty()) {
            return KakaoFriendConnectionResult(
                kakaoFriendCount = distinctKakaoFriendIds.size,
                activeBotemMemberCount = initialCandidateIds.size,
                alreadyConnectedCount = initiallyConnectedIds.size,
                excludedByRemovalCount = (initiallyRemovedIds - initiallyConnectedIds).size,
            )
        }

        // 초대 링크 추가·상대방 동기화와도 잠금 순서를 같게 유지해 교착을 피한다.
        (initialNewFriendIds + userId).distinct().sorted().forEach { candidateId -> userService.lockUser(candidateId) }
        val user = userService.lockActiveUser(userId)
        validateKakaoAccount(user.kakaoId, expectedKakaoId)
        // 같은 사용자의 동기화 요청을 직렬화한 뒤 시각을 확정해 마지막 동기화 시각이 역행하지 않게 한다.
        val syncedAt = expectedKakaoId?.let { LocalDateTime.now(clock) }

        // 잠금 대기 중 탈퇴한 회원은 제외하기 위해 잠금 뒤 활성 상태를 다시 확인한다.
        val candidateIds = userRepository.findAllByIdInAndStatus(initialCandidateIds, UserStatus.ACTIVE)
            .map { it.id }
        val existingFriendIds = friendshipRepository.findFriendIds(userId, candidateIds).toSet()
        val removedFriendIds = friendRemovalRepository.findRemovedCounterpartIds(userId, candidateIds).toSet()
        val excludedByRemovalIds = removedFriendIds - existingFriendIds
        // 관계 생성은 실제로 회원 행을 잠근 초기 신규 후보에 한정한다.
        // 잠그지 않은 기존 후보가 탈퇴하면서 관계·삭제 이력이 지워져도 다시 친구로 저장하지 않는다.
        val newFriendIds = candidateIds.intersect(initialNewFriendIds) - existingFriendIds - removedFriendIds

        friendshipRepository.saveAll(
            newFriendIds.flatMap { friendId -> listOf(Friendship(userId, friendId), Friendship(friendId, userId)) },
        )
        syncedAt?.let(user::markKakaoFriendSyncedAt)

        return KakaoFriendConnectionResult(
            syncedAt = syncedAt,
            kakaoFriendCount = distinctKakaoFriendIds.size,
            activeBotemMemberCount = existingFriendIds.size + excludedByRemovalIds.size + newFriendIds.size,
            alreadyConnectedCount = existingFriendIds.size,
            excludedByRemovalCount = excludedByRemovalIds.size,
            newlyConnectedCount = newFriendIds.size,
        )
    }

    private fun markKakaoFriendSynced(userId: Long, expectedKakaoId: Long?): LocalDateTime? {
        if (expectedKakaoId == null) {
            return null
        }

        val user = userService.lockActiveUser(userId)
        validateKakaoAccount(user.kakaoId, expectedKakaoId)
        val syncedAt = LocalDateTime.now(clock)
        user.markKakaoFriendSyncedAt(syncedAt)

        return syncedAt
    }

    private fun validateKakaoAccount(kakaoId: Long, expectedKakaoId: Long?) {
        if (expectedKakaoId != null && kakaoId != expectedKakaoId) {
            throw BusinessException(FriendErrorCode.KAKAO_ACCOUNT_MISMATCH)
        }
    }

    // ponytail: 페이징 없이 전체 조회. 친구 수가 수백 명 단위로 늘면 전체 목록에 페이징 추가
    @Transactional(readOnly = true)
    fun getFriends(userId: Long): FriendListResponse {
        val now = LocalDateTime.now(clock)
        val koreanOrder = Collator.getInstance(Locale.KOREAN)
        val friendProjections = friendshipRepository.findFriends(userId)
        // 친구 프로필과 같은 기준으로 배지를 붙인다. 목록을 보는 사람은 친구 본인이 아니므로 서프라이즈도 포함한다
        val fundingsByFriendId = if (friendProjections.isEmpty()) {
            emptyMap()
        } else {
            fundingRepository.findProfileFundingTypes(friendProjections.map { it.userId }, now)
                .groupBy { it.userId }
        }
        val friends = friendProjections
            .map { friend ->
                val fundings = fundingsByFriendId[friend.userId].orEmpty()
                val birthdayFundings = fundings.filter { it.type == FundingType.BIRTHDAY }
                FriendResponse.from(
                    friend = friend,
                    today = now.toLocalDate(),
                    fundingInProgress = birthdayFundings.isNotEmpty(),
                    surpriseFundingInProgress = fundings.any { it.type == FundingType.SURPRISE },
                    fundingDeadline = birthdayFundings.minOfOrNull { it.deadline },
                )
            }
            .sortedWith(compareBy(koreanOrder) { it.name })

        val upcomingBirthdayFriends = friends
            .filter { friend -> friend.birthdayDday?.let { it <= UPCOMING_BIRTHDAY_DAYS } == true }
            .sortedBy { it.birthdayDday }

        return FriendListResponse(
            totalCount = friends.size,
            upcomingBirthdayFriends = upcomingBirthdayFriends,
            friends = friends,
        )
    }

    @Transactional
    fun deleteFriend(userId: Long, friendId: Long) {
        // 관계가 없는 임의 회원 행을 잠가 프로필 수정·탈퇴를 지연시키지 않는다.
        if (!friendshipRepository.existsByUserIdAndFriendId(userId, friendId)) {
            throw BusinessException(FriendErrorCode.FRIEND_NOT_FOUND)
        }

        // 카카오 동기화의 신규 관계 생성과 같은 순서로 회원 행을 잠가 삭제 이력이 저장되기 전에 관계가 되살아나는 경합을 막는다.
        listOf(userId, friendId).distinct().sorted().forEach { targetUserId -> userService.lockUser(targetUserId) }

        if (friendshipRepository.deleteBetween(userId, friendId) == 0) {
            throw BusinessException(FriendErrorCode.FRIEND_NOT_FOUND)
        }
        // 카카오 친구 자동 연결이 다음 로그인에서 다시 맺지 않도록 남긴다
        if (!friendRemovalRepository.existsByUserIdAndFriendId(userId, friendId)) {
            friendRemovalRepository.save(FriendRemoval(userId, friendId))
        }
    }

    // 탈퇴 트랜잭션 안에서 실행해 탈퇴와 친구 관계 삭제가 함께 커밋·롤백되게 한다
    @EventListener
    fun deleteAllFriendships(event: UserWithdrawnEvent) {
        friendshipRepository.deleteAllByUserId(event.userId)
        friendshipRepository.deleteAllByFriendId(event.userId)
        friendRemovalRepository.deleteAllByUserId(event.userId)
        friendRemovalRepository.deleteAllByFriendId(event.userId)
    }

    companion object {
        private const val UPCOMING_BIRTHDAY_DAYS = 60L
    }
}
