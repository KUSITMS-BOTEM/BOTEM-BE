package com.botem.domain.user.repository

import com.botem.domain.user.entity.User
import com.botem.domain.user.entity.UserStatus
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface UserRepository : JpaRepository<User, Long> {

    fun findByKakaoId(kakaoId: Long): User?

    fun findAllByKakaoIdInAndStatus(kakaoIds: Collection<Long>, status: UserStatus): List<User>

    fun findAllByIdInAndStatus(userIds: Collection<Long>, status: UserStatus): List<User>

    fun findAllByEmailAndStatus(email: String, status: UserStatus): List<User>

    @Query(
        value = """
            SELECT id AS userId, profile_image_url AS profileImageUrl
            FROM users
            WHERE id IN (:userIds)
        """,
        nativeQuery = true,
    )
    fun findProfileImageProjectionsByIdIn(
        @Param("userIds") userIds: Collection<Long>,
    ): List<UserProfileImageProjection>

    fun findByWishProfileKey(wishProfileKey: String): User?

    @Query("SELECT u.status FROM User u WHERE u.id = :userId")
    fun findStatusById(@Param("userId") userId: Long): UserStatus?

    @Query("SELECT u.kakaoId FROM User u WHERE u.id = :userId")
    fun findKakaoIdById(@Param("userId") userId: Long): Long?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :userId")
    fun findByIdForUpdate(@Param("userId") userId: Long): User?

    @Modifying(flushAutomatically = true)
    @Query(
        value = """
            UPDATE users
            SET wish_profile_key = :wishProfileKey
            WHERE id = :userId AND wish_profile_key IS NULL
        """,
        nativeQuery = true,
    )
    fun updateWishProfileKeyIfNull(
        @Param("userId") userId: Long,
        @Param("wishProfileKey") wishProfileKey: String,
    ): Int

    @Query(
        value = "SELECT wish_profile_key FROM users WHERE id = :userId FOR UPDATE",
        nativeQuery = true,
    )
    fun findWishProfileKeyForUpdate(@Param("userId") userId: Long): String?
}
