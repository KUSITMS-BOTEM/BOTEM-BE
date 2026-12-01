package com.botem.domain.product.service

import com.botem.domain.funding.entity.FundingStatus
import com.botem.domain.funding.repository.FundingRepository
import com.botem.domain.product.dto.request.CreateRecommendedProductRequest
import com.botem.domain.product.dto.response.RecommendedProductPageResponse
import com.botem.domain.product.dto.response.RecommendedProductResponse
import com.botem.domain.product.entity.ProductCategory
import com.botem.domain.product.entity.RecommendedProduct
import com.botem.domain.product.entity.RecommendedProductStatus
import com.botem.domain.product.exception.ProductErrorCode
import com.botem.domain.product.repository.RecommendedProductRepository
import com.botem.domain.wish.repository.WishRepository
import com.botem.global.exception.BusinessException
import com.botem.global.exception.CommonErrorCode
import org.springframework.data.domain.PageRequest
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.LocalDateTime

@Service
class RecommendedProductService(
    private val recommendedProductRepository: RecommendedProductRepository,
    private val wishRepository: WishRepository,
    private val fundingRepository: FundingRepository,
    private val clock: Clock,
) {

    // 판매 종료 상품은 목록에서 숨기고, 공유 링크나 담긴 위시로 들어온 상세 조회에서만 상태와 함께 노출
    @Transactional(readOnly = true)
    fun getRecommendedProducts(
        userId: Long,
        category: ProductCategory?,
        page: Int,
        size: Int,
    ): RecommendedProductPageResponse {
        validatePageRequest(page, size)

        val pageable = PageRequest.of(page, size)
        val products = if (category == null) {
            recommendedProductRepository.findAllByStatusOrderByDisplayOrderAscIdAsc(RecommendedProductStatus.ON_SALE, pageable)
        } else {
            recommendedProductRepository.findAllByStatusAndCategoryOrderByDisplayOrderAscIdAsc(
                RecommendedProductStatus.ON_SALE,
                category,
                pageable,
            )
        }

        return RecommendedProductPageResponse.of(products, toResponses(userId, products.content))
    }

    @Transactional
    fun createRecommendedProduct(request: CreateRecommendedProductRequest): RecommendedProductResponse {
        val product = RecommendedProduct(
            name = request.name,
            imageUrl = request.imageUrl,
            price = request.price,
            sellerName = request.sellerName,
            productUrl = request.productUrl,
            category = request.category,
            displayOrder = request.displayOrder,
        )

        return RecommendedProductResponse.from(recommendedProductRepository.save(product))
    }

    @Transactional(readOnly = true)
    fun getRecommendedProduct(userId: Long, productId: Long): RecommendedProductResponse =
        toResponses(userId, listOf(findProduct(productId))).single()

    @Transactional(readOnly = true)
    fun getOnSaleProduct(productId: Long): RecommendedProduct {
        val product = findProduct(productId)
        if (product.status == RecommendedProductStatus.DISCONTINUED) {
            throw BusinessException(ProductErrorCode.RECOMMENDED_PRODUCT_DISCONTINUED)
        }

        return product
    }

    @Transactional(readOnly = true)
    fun findDiscontinuedProductIds(productIds: Collection<Long>): Set<Long> =
        recommendedProductRepository.findAllById(productIds)
            .filter { it.status == RecommendedProductStatus.DISCONTINUED }
            .mapTo(mutableSetOf()) { it.id }

    // 친구가 내 위시로 연 서프라이즈가 드러나지 않도록 위시 API와 같이 내가 연 펀딩만 반영
    private fun toResponses(userId: Long, products: List<RecommendedProduct>): List<RecommendedProductResponse> {
        if (products.isEmpty()) return emptyList()

        val wishIdByProductId = wishRepository
            .findAllByUserIdAndRecommendedProductIdIn(userId, products.map { it.id })
            .associate { it.recommendedProductId to it.id }
        val fundingByWishId = if (wishIdByProductId.isEmpty()) {
            emptyMap()
        } else {
            fundingRepository
                .findAllByOwnerIdAndProductSourceWishIdInAndStatusNotIn(
                    userId,
                    wishIdByProductId.values,
                    ENDED_FUNDING_STATUSES,
                )
                .associateBy { it.product.sourceWishId }
        }
        val now = LocalDateTime.now(clock)

        return products.map { product ->
            val wishId = wishIdByProductId[product.id]
            val funding = wishId?.let(fundingByWishId::get)
            RecommendedProductResponse.from(product, wishId, funding?.id, funding?.isInProgress(now) == true, funding?.deadline)
        }
    }

    private fun validatePageRequest(page: Int, size: Int) {
        if (page < 0 || size !in 1..MAX_PAGE_SIZE) {
            throw BusinessException(
                CommonErrorCode.INVALID_INPUT_VALUE,
                "page는 0 이상, size는 1 이상 ${MAX_PAGE_SIZE} 이하여야 합니다.",
            )
        }
    }

    private fun findProduct(productId: Long): RecommendedProduct =
        recommendedProductRepository.findByIdOrNull(productId)
            ?: throw BusinessException(ProductErrorCode.RECOMMENDED_PRODUCT_NOT_FOUND)

    companion object {
        private const val MAX_PAGE_SIZE = 20
        private val ENDED_FUNDING_STATUSES = setOf(FundingStatus.COMPLETED, FundingStatus.CANCELLED)
    }
}
