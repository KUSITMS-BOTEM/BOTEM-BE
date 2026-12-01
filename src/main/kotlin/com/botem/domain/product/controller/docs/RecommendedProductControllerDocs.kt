package com.botem.domain.product.controller.docs

import com.botem.domain.product.dto.response.RecommendedProductPageResponse
import com.botem.domain.product.dto.response.RecommendedProductResponse
import com.botem.domain.product.entity.ProductCategory
import com.botem.global.response.ApiResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.ExampleObject
import io.swagger.v3.oas.annotations.responses.ApiResponse as SwaggerApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag

@Tag(name = "Recommended Product", description = "추천 선물 API")
interface RecommendedProductControllerDocs {

    @Operation(
        summary = "추천 선물 목록 조회",
        description = """
            위시 추가 화면의 추천 선물 카드를 노출 순서대로 페이지 단위로 조회합니다.
            category를 생략하면 전체 카테고리를 조회하며, 판매 종료된 상품은 제외됩니다.
            page는 0부터 시작하며 기본값은 0, size는 기본 10개이고 최대 20개입니다.
            hasNext가 true이면 page를 1 올려 다음 상품을 조회합니다. totalElements는 조건에 맞는 전체 상품 수입니다.
            wishId는 내 위시에 담은 상품이면 그 위시 ID, 아니면 null입니다.
            fundingId는 그 위시로 내가 연 펀딩이 완료·취소 전이면 그 펀딩 ID, 아니면 null입니다.
            친구가 나에게 연 서프라이즈 펀딩은 드러나지 않도록 fundingId에 반영하지 않습니다.
            화면 분기: 위시에 추가한 상품은 wishId != null && fundingId == null, 펀딩중은 fundingInProgress == true입니다.
            fundingInProgress는 마감일 전이고 조기 마감·결과 열기를 하지 않은 펀딩이면 true이며,
            마감 후에도 fundingId는 완료·취소 전까지 유지됩니다.
            deadline은 fundingId 펀딩의 마감 시각(연장 반영)이며 fundingId가 null이면 null입니다. 마감 시각에 맞춰 다시 조회할 때 씁니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [Content(examples = [ExampleObject(value = LIST_RESPONSE_EXAMPLE)])],
        ),
        SwaggerApiResponse(
            responseCode = "400",
            description = "잘못된 카테고리 또는 페이지 요청",
            content = [
                Content(
                    examples = [
                        ExampleObject(name = "잘못된 카테고리", value = INVALID_CATEGORY_EXAMPLE),
                        ExampleObject(name = "잘못된 페이지 요청", value = INVALID_PAGE_EXAMPLE),
                    ],
                ),
            ],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
    )
    fun getRecommendedProducts(
        @Parameter(hidden = true) userId: Long,
        @Parameter(description = "카테고리 (생략 시 전체)") category: ProductCategory?,
        @Parameter(description = "페이지 번호 (0부터 시작)") page: Int,
        @Parameter(description = "페이지 크기 (1~20)") size: Int,
    ): ApiResponse<RecommendedProductPageResponse>

    @Operation(
        summary = "추천 선물 상세 조회",
        description = """
            추천 선물 하나를 조회합니다.
            판매 종료된 상품도 조회되며, status가 DISCONTINUED이면 "지금은 고를 수 없는 선물" 화면을 표시합니다.
            status는 운영자가 정하는 판매 상태이며 내 위시·펀딩 여부와 별개입니다.
            wishId는 내 위시에 담은 상품이면 그 위시 ID, 아니면 null입니다.
            fundingId는 그 위시로 내가 연 펀딩이 완료·취소 전이면 그 펀딩 ID, 아니면 null입니다.
            친구가 나에게 연 서프라이즈 펀딩은 드러나지 않도록 fundingId에 반영하지 않습니다.
            화면 분기: 위시에 추가한 상품은 wishId != null && fundingId == null, 펀딩중은 fundingInProgress == true입니다.
            fundingInProgress는 마감일 전이고 조기 마감·결과 열기를 하지 않은 펀딩이면 true이며,
            마감 후에도 fundingId는 완료·취소 전까지 유지됩니다.
            deadline은 fundingId 펀딩의 마감 시각(연장 반영)이며 fundingId가 null이면 null입니다. 마감 시각에 맞춰 다시 조회할 때 씁니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [Content(examples = [ExampleObject(value = DETAIL_RESPONSE_EXAMPLE)])],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
        SwaggerApiResponse(
            responseCode = "404",
            description = "추천 상품 없음",
            content = [Content(examples = [ExampleObject(value = NOT_FOUND_EXAMPLE)])],
        ),
    )
    fun getRecommendedProduct(
        @Parameter(hidden = true) userId: Long,
        @Parameter(description = "추천 상품 ID") productId: Long,
    ): ApiResponse<RecommendedProductResponse>

    companion object {
        private const val LIST_RESPONSE_EXAMPLE = """
            {
              "success": true,
              "data": {
                "content": [
                  {
                    "id": 1,
                    "name": "에어팟 프로 3",
                    "imageUrl": "https://example.com/airpods.jpg",
                    "price": 350000,
                    "sellerName": "Apple 공식 브랜드관",
                    "productUrl": "https://link.coupang.com/a/example",
                    "category": "EARPHONE_HEADPHONE",
                    "status": "ON_SALE",
                    "wishId": 21,
                    "fundingId": null,
                    "fundingInProgress": false,
                    "deadline": null
                  }
                ],
                "page": 0,
                "size": 10,
                "totalElements": 14,
                "hasNext": true
              },
              "error": null
            }
        """

        private const val DETAIL_RESPONSE_EXAMPLE = """
            {
              "success": true,
              "data": {
                "id": 1,
                "name": "에어팟 프로 3",
                "imageUrl": "https://example.com/airpods.jpg",
                "price": 350000,
                "sellerName": "Apple 공식 브랜드관",
                "productUrl": "https://link.coupang.com/a/example",
                "category": "EARPHONE_HEADPHONE",
                "status": "ON_SALE",
                "wishId": 21,
                "fundingId": 7,
                "fundingInProgress": true,
                "deadline": "2026-12-10T23:59:59"
              },
              "error": null
            }
        """

        private const val INVALID_CATEGORY_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": {
                "code": "COMMON_001",
                "message": "입력값이 올바르지 않습니다.",
                "detail": "category: 올바르지 않은 값입니다"
              }
            }
        """

        private const val INVALID_PAGE_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": {
                "code": "COMMON_001",
                "message": "입력값이 올바르지 않습니다.",
                "detail": "page는 0 이상, size는 1 이상 20 이하여야 합니다."
              }
            }
        """

        private const val NOT_FOUND_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": {
                "code": "PRODUCT_001",
                "message": "추천 상품을 찾을 수 없습니다.",
                "detail": null
              }
            }
        """
    }
}
