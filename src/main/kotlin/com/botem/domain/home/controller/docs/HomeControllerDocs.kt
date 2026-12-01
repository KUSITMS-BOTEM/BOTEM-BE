package com.botem.domain.home.controller.docs

import com.botem.domain.home.dto.response.GiftVerificationBannerResponse
import com.botem.domain.home.dto.response.GiftVerificationTargetListResponse
import com.botem.domain.home.dto.response.HomeFundingListResponse
import com.botem.domain.home.dto.response.HomeNoFundingResponse
import com.botem.domain.home.dto.response.SurpriseRevealCardListResponse
import com.botem.global.response.ApiResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.ExampleObject
import io.swagger.v3.oas.annotations.responses.ApiResponse as SwaggerApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag

@Tag(name = "Home", description = "홈 API")
interface HomeControllerDocs {

    @Operation(
        summary = "홈 펀딩 카드 조회",
        description = """
            로그인한 사용자의 마감 후 팡을 열지 않은 펀딩, 결과를 열었지만 선물 인증 전인 생일 펀딩, 진행 중인 펀딩 카드와
            받는 사람으로서 선물 선택 후 인증 전인 서프라이즈 카드를 조회합니다.
            조기 마감한 생일 펀딩은 원래 마감일 전이어도 마감된 펀딩으로 보고, 팡을 열기 전까지 CLOSED_UNOPENED 카드로 반환합니다.
            결과를 연 생일 펀딩은 선물 구매 선택 여부와 관계없이 인증 완료 전까지 OPENED_UNVERIFIED 카드로 반환합니다.
            서프라이즈 펀딩은 받는 사람이 선물을 선택해 인증 대기(WAITING_GIFT_VERIFICATION)가 되면 받는 사람에게 OPENED_UNVERIFIED 카드로 반환합니다.
            주최자의 서프라이즈 카드는 공개 시각이 지나면 반환하지 않습니다. 선물 인증을 완료한 펀딩은 반환하지 않습니다.
            카드는 할 일이 남은 순서로 반환합니다. 첫 번째 카드가 화면의 첫 카드입니다.
            1) 참여자 또는 확인 대기가 있는 CLOSED_UNOPENED 카드와 선물 준비 전(surpriseStage = GIFT_PREPARING) 서프라이즈 카드,
            2) OPENED_UNVERIFIED 카드, 3) 참여자와 확인 대기가 모두 없는 CLOSED_UNOPENED 카드(기간 만료),
            4) 나머지 IN_PROGRESS 카드(선물 준비를 끝낸 서프라이즈 포함) 순서입니다.
            1~3은 마감일(서프라이즈는 공개일)이 빠른 순서, 4는 등록순(fundingId 오름차순)이며, 같으면 fundingId 오름차순입니다.
            목표 금액, 전체 참여자 수, 참여자 미리보기, 확정 및 확인 대기 달성률과 진행 중인 펀딩 개수를 함께 반환합니다.
            참여자 수는 취소된 참여를 제외하며, 로그인 참여자는 계정 기준으로 중복을 제거합니다.
            참여자 미리보기는 참여 시각이 빠른 순서로 카드당 최대 3명까지 반환합니다.
            비로그인 참여자와 프로필 이미지가 없는 회원의 profileImageUrl은 null이며, 기본 이미지는 프론트엔드에서 표시합니다.
            recipientName은 서프라이즈 카드 제목에 쓰는 받는 사람 이름(이름이 없으면 닉네임)이며, 생일 펀딩은 null입니다.
            earlyOpenable은 마감 전이지만 확정 금액이 목표에 닿았고 확인 대기가 0건이라 지금 결과를 열 수 있는 생일 펀딩이면 true입니다.
            true면 '마감일이 아직 안 지났지만 지금 펑! 열까요?' 카드를 보여주고 결과 조회·팡 열기 API를 바로 호출할 수 있습니다.
            surpriseStage는 서프라이즈 카드의 단계로 IN_PROGRESS(진행 중), GIFT_PREPARING(마감·조기 마감 후 선물 준비 전, SUR-PG-007), GIFT_PREPARED(선물 준비 완료, SUR-PG-008)이며 생일 펀딩은 null입니다.
            deadline은 연장이 반영된 펀딩 마감 시각입니다. 화면 표시는 remainingDays·cardType으로 하고, 마감 시각에 맞춰 다시 조회할 때 씁니다.
            주최자의 서프라이즈 카드는 마감 시각에 surpriseStage가 바뀌고, 공개 시각에 홈에서 사라집니다.
            받는 사람의 서프라이즈 카드는 선물을 선택한 뒤 인증을 완료할 때까지 OPENED_UNVERIFIED 카드로 표시됩니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [Content(examples = [ExampleObject(value = SUCCESS_EXAMPLE)])],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
    )
    fun getHomeFundings(
        @Parameter(hidden = true) userId: Long,
    ): ApiResponse<HomeFundingListResponse>

    @Operation(
        summary = "펀딩 없는 홈 상태 조회",
        description = """
            홈에 표시할 펀딩이 없는 사용자의 위시 추천 또는 빈 홈 상태를 조회합니다.
            위시는 최신 등록 순으로 반환하며, 생일이 30일 이내이면 생일 D-day를 함께 반환합니다.
            홈에 표시할 펀딩이 존재하면 state를 HAS_FUNDING으로 반환합니다.
            이때 birthdayDday는 null, wishes는 빈 목록이므로 펀딩 목록(/api/home/fundings)으로 화면을 그립니다.
            펀딩 목록 조회와 동시에 요청할 수 있습니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [
                Content(
                    examples = [
                        ExampleObject(
                            name = "위시 추천 상태",
                            value = WISH_RECOMMENDATION_EXAMPLE,
                        ),
                        ExampleObject(
                            name = "빈 홈 상태",
                            value = EMPTY_HOME_EXAMPLE,
                        ),
                        ExampleObject(
                            name = "펀딩이 있는 상태",
                            value = HAS_FUNDING_EXAMPLE,
                        ),
                    ],
                ),
            ],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
    )
    fun getNoFundingHome(
        @Parameter(hidden = true) userId: Long,
        @Parameter(description = "위시 페이지 번호(0부터 시작)", example = "0") page: Int,
        @Parameter(description = "페이지 크기(1~20)", example = "10") size: Int,
    ): ApiResponse<HomeNoFundingResponse>

    @Operation(
        summary = "선물 인증 대기 배너 조회",
        description = """
            로그인한 사용자가 인증해야 하는 선물(개설한 생일 펀딩, 받는 사람인 서프라이즈 펀딩)의 개수와 홈 배너 노출 여부를 조회합니다.
            인증 대기 건수가 0이면 visible은 false입니다.
            홈의 펀딩 존재 여부와 관계없이 조회할 수 있습니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [
                Content(
                    examples = [
                        ExampleObject(name = "배너 노출", value = GIFT_VERIFICATION_BANNER_VISIBLE_EXAMPLE),
                        ExampleObject(name = "배너 숨김", value = GIFT_VERIFICATION_BANNER_HIDDEN_EXAMPLE),
                    ],
                ),
            ],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
    )
    fun getGiftVerificationBanner(
        @Parameter(hidden = true) userId: Long,
    ): ApiResponse<GiftVerificationBannerResponse>

    @Operation(
        summary = "선물 인증 대상 목록 조회",
        description = """
            로그인한 사용자가 인증해야 하는 선물(개설한 생일 펀딩, 받는 사람인 서프라이즈 펀딩) 목록을 오래된 펀딩 마감 순으로 조회합니다.
            완료된 인증과 취소된 참여는 제외하며, 30일이 지나도 인증 대상을 자동으로 제외하지 않습니다.
            productUrl은 펀딩에서 고른 선물의 구매 링크로, 배너에서 구매 링크를 다시 보여줄 때 사용합니다.
            현재 메시지만 남긴 참여는 참여 인원에 포함합니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [Content(examples = [ExampleObject(value = GIFT_VERIFICATION_TARGETS_EXAMPLE)])],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
    )
    fun getGiftVerificationTargets(
        @Parameter(hidden = true) userId: Long,
    ): ApiResponse<GiftVerificationTargetListResponse>

    @Operation(
        summary = "서프라이즈 공개 카드 조회",
        description = """
            로그인한 사용자가 수령자인 서프라이즈 중 공개 시각이 지난 카드를 조회합니다.
            공개 전 서프라이즈, 선물을 골라 인증 대기로 넘어간 서프라이즈, 완료되거나 취소된 펀딩은 반환하지 않습니다.
            공개 카드는 공개 시각이 오래된 순으로 반환하며 홈에서 다른 카드보다 먼저 표시합니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [
                Content(
                    examples = [
                        ExampleObject(name = "공개 카드 있음", value = SURPRISE_REVEAL_CARDS_EXAMPLE),
                        ExampleObject(name = "공개 카드 없음", value = EMPTY_SURPRISE_REVEAL_CARDS_EXAMPLE),
                    ],
                ),
            ],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
    )
    fun getSurpriseRevealCards(
        @Parameter(hidden = true) userId: Long,
    ): ApiResponse<SurpriseRevealCardListResponse>

    companion object {
        private const val SUCCESS_EXAMPLE = """
            {
              "success": true,
              "data": {
                "fundingCards": [
                  {
                    "fundingId": 12,
                    "shareKey": "0123456789abcdef0123456789abcdef",
                    "cardType": "CLOSED_UNOPENED",
                    "fundingType": "BIRTHDAY",
                    "productName": "다이슨 에어랩",
                    "productImageUrl": "https://image.example.com/product.jpg",
                    "targetAmount": 699000,
                    "participantCount": 8,
                    "participantPreviews": [
                      {
                        "participantName": "민지",
                        "profileImageUrl": "https://image.example.com/profile/minji.jpg"
                      },
                      {
                        "participantName": "준호",
                        "profileImageUrl": null
                      },
                      {
                        "participantName": "보탬친구",
                        "profileImageUrl": null
                      }
                    ],
                    "remainingDays": null,
                    "confirmedPercentage": 100,
                    "pendingPercentage": 0,
                    "pendingContributionCount": 0,
                    "recipientName": null,
                    "earlyOpenable": false,
                    "surpriseStage": null,
                    "deadline": "2026-11-06T23:59:59"
                  },
                  {
                    "fundingId": 13,
                    "shareKey": "fedcba9876543210fedcba9876543210",
                    "cardType": "OPENED_UNVERIFIED",
                    "fundingType": "BIRTHDAY",
                    "productName": "닌텐도 스위치",
                    "productImageUrl": "https://image.example.com/switch.jpg",
                    "targetAmount": 360000,
                    "participantCount": 5,
                    "participantPreviews": [
                      {
                        "participantName": "지수",
                        "profileImageUrl": "https://image.example.com/profile/jisu.jpg"
                      },
                      {
                        "participantName": "도윤",
                        "profileImageUrl": null
                      }
                    ],
                    "remainingDays": null,
                    "confirmedPercentage": 100,
                    "pendingPercentage": 0,
                    "pendingContributionCount": 0,
                    "recipientName": null,
                    "earlyOpenable": false,
                    "surpriseStage": null,
                    "deadline": "2026-11-01T23:59:59"
                  },
                  {
                    "fundingId": 15,
                    "shareKey": "0123456789abcdef0123456789abcdef",
                    "cardType": "IN_PROGRESS",
                    "fundingType": "SURPRISE",
                    "productName": "무선 헤드폰",
                    "productImageUrl": "https://image.example.com/headphone.jpg",
                    "targetAmount": 350000,
                    "participantCount": 6,
                    "participantPreviews": [
                      {
                        "participantName": "수빈",
                        "profileImageUrl": "https://image.example.com/profile/subin.jpg"
                      },
                      {
                        "participantName": "현우",
                        "profileImageUrl": null
                      }
                    ],
                    "remainingDays": 7,
                    "confirmedPercentage": 55,
                    "pendingPercentage": 15,
                    "pendingContributionCount": 2,
                    "recipientName": "서준",
                    "earlyOpenable": false,
                    "surpriseStage": "IN_PROGRESS",
                    "deadline": "2026-11-05T23:59:59"
                  }
                ],
                "activeFundingCount": 1,
                "canOpenFunding": true
              },
              "error": null
            }
        """
        private const val WISH_RECOMMENDATION_EXAMPLE = """
            {
              "success": true,
              "data": {
                "state": "WISH_RECOMMENDATION",
                "nickname": "지유",
                "birthdayDday": 23,
                "wishes": {
                  "content": [
                    {
                      "wishId": 21,
                      "productName": "다이슨 에어랩",
                      "productImageUrl": "https://image.example.com/product.jpg",
                      "price": 699000,
                      "productUrl": "https://shop.example.com/product"
                    }
                  ],
                  "page": 0,
                  "size": 10,
                  "totalElements": 12,
                  "hasNext": true
                }
              },
              "error": null
            }
        """
        private const val EMPTY_HOME_EXAMPLE = """
            {
              "success": true,
              "data": {
                "state": "EMPTY",
                "nickname": "지유",
                "birthdayDday": null,
                "wishes": {
                  "content": [],
                  "page": 0,
                  "size": 10,
                  "totalElements": 0,
                  "hasNext": false
                }
              },
              "error": null
            }
        """
        private const val HAS_FUNDING_EXAMPLE = """
            {
              "success": true,
              "data": {
                "state": "HAS_FUNDING",
                "nickname": "지유",
                "birthdayDday": null,
                "wishes": {
                  "content": [],
                  "page": 0,
                  "size": 10,
                  "totalElements": 0,
                  "hasNext": false
                }
              },
              "error": null
            }
        """
        private const val GIFT_VERIFICATION_BANNER_VISIBLE_EXAMPLE = """
            {
              "success": true,
              "data": {
                "visible": true,
                "pendingCount": 2
              },
              "error": null
            }
        """
        private const val GIFT_VERIFICATION_BANNER_HIDDEN_EXAMPLE = """
            {
              "success": true,
              "data": {
                "visible": false,
                "pendingCount": 0
              },
              "error": null
            }
        """
        private const val GIFT_VERIFICATION_TARGETS_EXAMPLE = """
            {
              "success": true,
              "data": {
                "pendingCount": 1,
                "targets": [
                  {
                    "giftVerificationId": 7,
                    "fundingId": 12,
                    "productName": "다이슨 에어랩",
                    "productImageUrl": "https://image.example.com/product.jpg",
                    "productUrl": "https://www.coupang.com/vp/products/1",
                    "fundingDeadline": "2026-11-01T23:59:59",
                    "participantCount": 6,
                    "replacementProductName": null
                  }
                ]
              },
              "error": null
            }
        """
        private const val SURPRISE_REVEAL_CARDS_EXAMPLE = """
            {
              "success": true,
              "data": {
                "cards": [
                  {
                    "fundingId": 24,
                    "productImageUrl": "https://image.example.com/surprise.jpg",
                    "productName": "무선 헤드폰",
                    "organizerName": "민지",
                    "participantCount": 6,
                    "revealAt": "2026-11-10T00:00:00"
                  }
                ]
              },
              "error": null
            }
        """
        private const val EMPTY_SURPRISE_REVEAL_CARDS_EXAMPLE = """
            {
              "success": true,
              "data": {
                "cards": []
              },
              "error": null
            }
        """
    }
}
