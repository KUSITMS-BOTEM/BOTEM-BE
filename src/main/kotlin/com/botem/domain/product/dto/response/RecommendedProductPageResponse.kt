package com.botem.domain.product.dto.response

import org.springframework.data.domain.Page

data class RecommendedProductPageResponse(
    val content: List<RecommendedProductResponse>,
    val page: Int,
    val size: Int,
    val totalElements: Long,
    val hasNext: Boolean,
) {
    companion object {
        fun of(page: Page<*>, content: List<RecommendedProductResponse>): RecommendedProductPageResponse =
            RecommendedProductPageResponse(
                content = content,
                page = page.number,
                size = page.size,
                totalElements = page.totalElements,
                hasNext = page.hasNext(),
            )
    }
}
