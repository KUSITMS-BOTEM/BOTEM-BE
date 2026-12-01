package com.botem.domain.funding.repository

import com.botem.domain.funding.entity.GiftVerification
import com.botem.domain.funding.entity.GiftVerificationStatus
import com.botem.domain.funding.entity.ContributionStatus
import com.botem.domain.funding.repository.projection.PendingGiftVerificationTarget
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface GiftVerificationRepository : JpaRepository<GiftVerification, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT verification FROM GiftVerification verification WHERE verification.id = :verificationId")
    fun findByIdForUpdate(@Param("verificationId") verificationId: Long): GiftVerification?

    fun findByFundingId(fundingId: Long): GiftVerification?

    // 인증 없이 완료 처리했던 서프라이즈(V39)에 남은 PENDING 인증은 funding.completedAt으로 걸러낸다
    @Query(
        """
        SELECT COUNT(verification.id)
        FROM GiftVerification verification
        JOIN Funding funding ON funding.id = verification.fundingId
        WHERE verification.status = :status
          AND funding.completedAt IS NULL
          AND (
            (funding.type = com.botem.domain.funding.entity.FundingType.BIRTHDAY AND funding.ownerId = :userId)
            OR
            (funding.type = com.botem.domain.funding.entity.FundingType.SURPRISE AND funding.recipientId = :userId)
          )
        """,
    )
    fun countByRecipientAndStatus(
        @Param("userId") userId: Long,
        @Param("status") status: GiftVerificationStatus,
    ): Long

    @Query(
        """
        SELECT new com.botem.domain.funding.repository.projection.PendingGiftVerificationTarget(
            verification.id,
            funding.id,
            funding.product.name,
            funding.product.imageUrl,
            funding.product.url,
            funding.deadline,
            COUNT(DISTINCT contribution.participantUserId)
                + COALESCE(SUM(CASE
                    WHEN contribution.id IS NOT NULL AND contribution.participantUserId IS NULL
                    THEN 1 ELSE 0 END), 0),
            verification.replacementProductName
        )
        FROM GiftVerification verification
        JOIN Funding funding ON funding.id = verification.fundingId
        LEFT JOIN Contribution contribution
          ON contribution.fundingId = funding.id
          AND contribution.status <> :excludedContributionStatus
        WHERE verification.status = :status
          AND funding.completedAt IS NULL
          AND (
            (funding.type = com.botem.domain.funding.entity.FundingType.BIRTHDAY AND funding.ownerId = :userId)
            OR
            (funding.type = com.botem.domain.funding.entity.FundingType.SURPRISE AND funding.recipientId = :userId)
          )
        GROUP BY
            verification.id,
            funding.id,
            funding.product.name,
            funding.product.imageUrl,
            funding.product.url,
            funding.deadline,
            verification.replacementProductName
        ORDER BY funding.deadline ASC, verification.id ASC
        """,
    )
    fun findTargetsByRecipientAndStatus(
        @Param("userId") userId: Long,
        @Param("status") status: GiftVerificationStatus,
        @Param("excludedContributionStatus") excludedContributionStatus: ContributionStatus,
    ): List<PendingGiftVerificationTarget>
}
