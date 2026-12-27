package com.botem.domain.funding.repository

import com.botem.domain.funding.entity.Contribution
import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.repository.projection.FundingContributionSummary
import com.botem.domain.funding.repository.projection.FundingContributionReadProjection
import com.botem.domain.funding.repository.projection.FundingParticipantPreviewProjection
import com.botem.domain.funding.repository.projection.GuestPasswordCandidate
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.LocalDateTime

interface ContributionRepository : JpaRepository<Contribution, Long> {

    fun findAllByFundingIdOrderByCreatedAtAscIdAsc(fundingId: Long): List<Contribution>

    // 상세·결과·감사카드 목록에는 취소된 보탬을 표시하지 않으므로 엔티티 로딩 전에 DB에서 제외한다.
    fun findAllByFundingIdAndStatusNotOrderByCreatedAtAscIdAsc(
        fundingId: Long,
        status: ContributionStatus,
    ): List<Contribution>

    // 상세·관리·결과·감사카드 대상 목록이 공통으로 쓰는 읽기 전용 행이다.
    // 참여자 프로필은 별도 Projection 일괄 조회로 조립해, 정렬 인덱스를 타는 보탬 조회와 분리한다.
    @Query(
        value = """
            SELECT
                contribution.id AS contributionId,
                contribution.participant_user_id AS participantUserId,
                contribution.participant_name AS participantName,
                contribution.amount AS amount,
                contribution.status AS status,
                contribution.created_at AS createdAt
            FROM contributions contribution
            WHERE contribution.funding_id = :fundingId
              AND contribution.status <> 'CANCELLED'
            ORDER BY contribution.created_at ASC, contribution.id ASC
        """,
        nativeQuery = true,
    )
    fun findActiveReadProjectionsByFundingId(
        @Param("fundingId") fundingId: Long,
    ): List<FundingContributionReadProjection>

    fun findByIdAndParticipantUserId(contributionId: Long, participantUserId: Long): Contribution?

    fun findAllByFundingIdAndStatusOrderByCreatedAtAscIdAsc(
        fundingId: Long,
        status: ContributionStatus,
    ): List<Contribution>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT contribution
        FROM Contribution contribution
        WHERE contribution.fundingId = :fundingId
          AND contribution.status = :status
        ORDER BY contribution.createdAt ASC, contribution.id ASC
        """,
    )
    fun findAllByFundingIdAndStatusForUpdate(
        @Param("fundingId") fundingId: Long,
        @Param("status") status: ContributionStatus,
    ): List<Contribution>

    fun findAllByFundingIdAndParticipantUserIdAndStatusNotOrderByCreatedAtAscIdAsc(
        fundingId: Long,
        participantUserId: Long,
        status: ContributionStatus,
    ): List<Contribution>

    fun findByFundingIdAndRequestKey(fundingId: Long, requestKey: String): Contribution?

    fun findAllByFundingIdAndParticipantUserIdIsNullAndParticipantNameAndStatusNot(
        fundingId: Long,
        participantName: String,
        status: ContributionStatus,
    ): List<Contribution>

    // 잠금 전 BCrypt 검증에는 엔티티 대신 변경되지 않는 ID·해시만 읽는다.
    @Query("""
        SELECT c.id AS id, c.guestPasswordHash AS guestPasswordHash
        FROM Contribution c
        WHERE c.fundingId = :fundingId AND c.participantUserId IS NULL
          AND c.participantName = :participantName AND c.status <> :status
        ORDER BY c.id ASC
    """)
    fun findGuestPasswordCandidates(
        @Param("fundingId") fundingId: Long,
        @Param("participantName") participantName: String,
        @Param("status") status: ContributionStatus,
    ): List<GuestPasswordCandidate>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT contribution
        FROM Contribution contribution
        WHERE contribution.id = :contributionId
          AND contribution.fundingId = :fundingId
        """,
    )
    fun findByIdAndFundingIdForUpdate(
        @Param("contributionId") contributionId: Long,
        @Param("fundingId") fundingId: Long,
    ): Contribution?

    // 여러 건을 함께 잠글 때 교착을 피하도록 항상 ID 순서로 잠근다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
        """
        SELECT contribution
        FROM Contribution contribution
        WHERE contribution.id IN :contributionIds
          AND contribution.fundingId = :fundingId
        ORDER BY contribution.id ASC
        """,
    )
    fun findAllByIdInAndFundingIdForUpdate(
        @Param("contributionIds") contributionIds: Collection<Long>,
        @Param("fundingId") fundingId: Long,
    ): List<Contribution>

    @Query(
        """
        SELECT COALESCE(SUM(contribution.amount), 0)
        FROM Contribution contribution
        WHERE contribution.fundingId = :fundingId
          AND contribution.status = :status
        """,
    )
    fun sumAmountByFundingIdAndStatus(
        @Param("fundingId") fundingId: Long,
        @Param("status") status: ContributionStatus,
    ): Long

    // 보태기가 마감되면 송금 전 기록은 금액을 빼고 메시지 전용으로 바꾼다.
    // 행마다 현재 값을 다시 읽어 갱신하므로, 그사이 '보냈어요'로 바뀐 기록은 건드리지 않는다
    @Modifying(flushAutomatically = true)
    @Query(
        """
        UPDATE Contribution contribution
        SET contribution.status = com.botem.domain.funding.entity.ContributionStatus.MESSAGE_ONLY,
            contribution.amount = 0,
            contribution.updatedAt = :now
        WHERE contribution.fundingId = :fundingId
          AND contribution.status = com.botem.domain.funding.entity.ContributionStatus.AWAITING_TRANSFER
        """,
    )
    fun convertAwaitingTransfersToMessageOnly(
        @Param("fundingId") fundingId: Long,
        @Param("now") now: LocalDateTime,
    ): Int

    fun existsByFundingIdAndParticipantUserIdAndStatusNot(
        fundingId: Long,
        participantUserId: Long,
        status: ContributionStatus,
    ): Boolean

    fun existsByFundingIdAndParticipantUserIdAndStatusNotAndCreatedAtAfter(
        fundingId: Long,
        participantUserId: Long,
        status: ContributionStatus,
        createdAt: LocalDateTime,
    ): Boolean

    fun existsByFundingIdAndStatus(
        fundingId: Long,
        status: ContributionStatus,
    ): Boolean

    fun existsByFundingIdAndStatusNot(
        fundingId: Long,
        status: ContributionStatus,
    ): Boolean

    @Query(
        """
        SELECT new com.botem.domain.funding.repository.projection.FundingContributionSummary(
            contribution.fundingId,
            COALESCE(SUM(CASE
                WHEN contribution.status = com.botem.domain.funding.entity.ContributionStatus.CONFIRMED
                THEN contribution.amount ELSE 0 END), 0),
            COALESCE(SUM(CASE
                WHEN contribution.status = com.botem.domain.funding.entity.ContributionStatus.PENDING_CONFIRMATION
                THEN contribution.amount ELSE 0 END), 0),
            COALESCE(SUM(CASE
                WHEN contribution.status = com.botem.domain.funding.entity.ContributionStatus.PENDING_CONFIRMATION
                THEN 1 ELSE 0 END), 0),
            COUNT(DISTINCT CASE
                WHEN contribution.status <> com.botem.domain.funding.entity.ContributionStatus.CANCELLED
                THEN contribution.participantUserId ELSE NULL END)
                + COALESCE(SUM(CASE
                    WHEN contribution.status <> com.botem.domain.funding.entity.ContributionStatus.CANCELLED
                        AND contribution.participantUserId IS NULL
                    THEN 1 ELSE 0 END), 0)
        )
        FROM Contribution contribution
        WHERE contribution.fundingId IN :fundingIds
        GROUP BY contribution.fundingId
        """,
    )
    fun summarizeByFundingIds(
        @Param("fundingIds") fundingIds: Collection<Long>,
    ): List<FundingContributionSummary>

    // 참여자 인덱스(idx_contributions_participant_user)로 사용자가 보탠 펀딩만 좁힌다
    @Query(
        """
        SELECT DISTINCT contribution.fundingId
        FROM Contribution contribution
        WHERE contribution.participantUserId = :userId
          AND contribution.status <> com.botem.domain.funding.entity.ContributionStatus.CANCELLED
        """,
    )
    fun findParticipatedFundingIds(@Param("userId") userId: Long): List<Long>

    @Query(
        value = """
            WITH deduplicated_participants AS (
                SELECT
                    contribution.id AS contribution_id,
                    contribution.funding_id AS funding_id,
                    contribution.participant_user_id AS participant_user_id,
                    contribution.participant_name AS participant_name,
                    participant.profile_image_url AS profile_image_url,
                    contribution.created_at AS participated_at,
                    ROW_NUMBER() OVER (
                        PARTITION BY
                            contribution.funding_id,
                            contribution.participant_user_id,
                            CASE
                                WHEN contribution.participant_user_id IS NULL THEN contribution.id
                                ELSE 0
                            END
                        ORDER BY contribution.created_at ASC, contribution.id ASC
                    ) AS participant_rank
                FROM contributions contribution
                LEFT JOIN users participant
                    ON participant.id = contribution.participant_user_id
                WHERE contribution.funding_id IN (:fundingIds)
                  AND contribution.status <> 'CANCELLED'
            ),
            ranked_previews AS (
                SELECT
                    contribution_id,
                    funding_id,
                    participant_user_id,
                    participant_name,
                    profile_image_url,
                    ROW_NUMBER() OVER (
                        PARTITION BY funding_id
                        ORDER BY participated_at ASC, contribution_id ASC
                    ) AS preview_rank
                FROM deduplicated_participants
                WHERE participant_rank = 1
            )
            SELECT
                funding_id AS fundingId,
                participant_user_id AS participantUserId,
                participant_name AS participantName,
                profile_image_url AS profileImageUrl
            FROM ranked_previews
            WHERE preview_rank <= 3
            ORDER BY funding_id ASC, preview_rank ASC
        """,
        nativeQuery = true,
    )
    fun findParticipantPreviewsByFundingIds(
        @Param("fundingIds") fundingIds: Collection<Long>,
    ): List<FundingParticipantPreviewProjection>
}
