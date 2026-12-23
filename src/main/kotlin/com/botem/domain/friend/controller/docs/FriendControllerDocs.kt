package com.botem.domain.friend.controller.docs

import com.botem.domain.friend.dto.request.AddFriendRequest
import com.botem.domain.friend.dto.request.KakaoFriendSyncRequest
import com.botem.domain.friend.dto.response.FriendListResponse
import com.botem.domain.friend.dto.response.FriendProfileResponse
import com.botem.domain.friend.dto.response.FriendWishResponse
import com.botem.domain.friend.dto.response.KakaoFriendSyncResponse
import com.botem.global.response.ApiResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.ExampleObject
import io.swagger.v3.oas.annotations.parameters.RequestBody
import io.swagger.v3.oas.annotations.responses.ApiResponse as SwaggerApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag

@Tag(name = "Friend", description = "친구 API")
interface FriendControllerDocs {

    @Operation(
        summary = "친구 맺기",
        description = """
            친구의 위시 프로필(초대 링크)에서 로그인한 회원과 프로필 주인을 서로 친구로 등록합니다. 요청·수락 단계는 없습니다.
            wishProfileKey는 위시 프로필 주소 `/@{wishProfileKey}`의 값입니다.
            이미 친구이거나 내 위시 프로필이면 아무것도 하지 않고 성공을 응답합니다.
        """,
    )
    @RequestBody(
        content = [Content(examples = [ExampleObject(value = """{ "wishProfileKey": "8f0c6d779fae47f3a979302f2782d20f" }""")])],
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "친구 맺기 성공",
            content = [Content(examples = [ExampleObject(value = SUCCESS_EXAMPLE)])],
        ),
        SwaggerApiResponse(responseCode = "400", description = "요청 값 오류"),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
        SwaggerApiResponse(
            responseCode = "404",
            description = "위시 프로필 주인이 없거나 탈퇴함",
            content = [Content(examples = [ExampleObject(value = FRIEND_TARGET_NOT_FOUND_EXAMPLE)])],
        ),
    )
    fun addFriend(
        @Parameter(hidden = true) userId: Long,
        request: AddFriendRequest,
    ): ApiResponse<Nothing>

    @Operation(
        summary = "친구 목록 조회",
        description = """
            내 친구 목록을 조회합니다.
            upcomingBirthdayFriends: 생일이 오늘부터 60일 이내인 친구를 생일이 가까운 순으로 담습니다. 생일이 없는 친구는 제외됩니다.
            friends: 전체 친구를 이름 가나다순으로 담고, totalCount는 전체 친구 수입니다.
            name은 회원 이름이며 온보딩 전이라 이름이 없으면 카카오 닉네임입니다.
            birthdayDday는 다음 생일까지 남은 일수(오늘이 생일이면 0)이며 생일이 없으면 null입니다.
            fundingInProgress는 친구가 연 생일 펀딩이 진행 중이면 true입니다('펀딩 중' 배지).
            surpriseFundingInProgress는 친구가 받는 사람이고 프로필 노출에 동의한 공개 전 서프라이즈가 있으면 true입니다('서프라이즈 펀딩중' 배지).
            두 값은 친구 프로필 조회의 fundings와 같은 기준이며, 친구가 나에게 여는 서프라이즈는 반영하지 않습니다.
            fundingDeadline은 진행 중인 생일 펀딩의 마감 시각(연장 반영, 여러 개면 가장 빠른 것)이며 없으면 null입니다. 마감 시각에 맞춰 다시 조회할 때 씁니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [Content(examples = [ExampleObject(value = FRIEND_LIST_EXAMPLE)])],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
    )
    fun getFriends(
        @Parameter(hidden = true) userId: Long,
    ): ApiResponse<FriendListResponse>

    @Operation(
        summary = "카카오 친구 동기화",
        description = """
            카카오 인가 코드로 최신 카카오 친구 목록을 다시 조회해 활성 보탬 회원만 증분 연결합니다.
            인가 코드의 카카오 계정은 현재 로그인한 회원의 카카오 계정과 같아야 합니다.
            이미 연결된 친구는 유지하고, 본인 또는 상대가 과거에 삭제한 친구는 자동으로 다시 연결하지 않습니다.
            카카오 Access Token은 저장하지 않으며, 기존 보탬 Access Token·Refresh Token도 재발급하지 않습니다.
            카카오 친구 목록이 조회 상한(50페이지)을 초과하면 부분 결과를 저장하지 않고 AUTH_009 오류를 반환합니다.
            카카오 친구 목록 응답에 본문이 없는 경우에도 AUTH_009 오류를 반환합니다.
        """,
    )
    @RequestBody(
        content = [
            Content(
                examples = [
                    ExampleObject(
                        value = """{ "code": "카카오에서 전달받은 인가 코드", "redirectUri": "https://botem.me/auth/callback" }""",
                    ),
                ],
            ),
        ],
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "동기화 성공",
            content = [Content(examples = [ExampleObject(value = KAKAO_FRIEND_SYNC_RESPONSE_EXAMPLE)])],
        ),
        SwaggerApiResponse(
            responseCode = "400",
            description = "인가 코드 누락·만료, 카카오 친구 제공 동의 없음, 허용되지 않은 redirect URI",
            content = [
                Content(
                    examples = [
                        ExampleObject(name = "COMMON_001", summary = "code 누락", value = INVALID_INPUT_EXAMPLE),
                        ExampleObject(name = "AUTH_004", summary = "인가 코드 오류", value = KAKAO_LOGIN_FAILED_EXAMPLE),
                        ExampleObject(name = "AUTH_005", summary = "redirect URI 오류", value = INVALID_REDIRECT_URI_EXAMPLE),
                        ExampleObject(name = "AUTH_008", summary = "카카오 친구 제공 동의 필요", value = KAKAO_FRIENDS_CONSENT_REQUIRED_EXAMPLE),
                    ],
                ),
            ],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
        SwaggerApiResponse(
            responseCode = "403",
            description = "현재 로그인한 회원과 카카오 계정 불일치",
            content = [Content(examples = [ExampleObject(name = "FRIEND_004", value = KAKAO_ACCOUNT_MISMATCH_EXAMPLE)])],
        ),
        SwaggerApiResponse(
            responseCode = "503",
            description = "카카오 로그인 또는 친구 조회 회로가 열려 일시적으로 호출할 수 없음",
            content = [
                Content(
                    examples = [
                        ExampleObject(name = "AUTH_007", summary = "카카오 로그인 장애", value = KAKAO_UNAVAILABLE_EXAMPLE),
                        ExampleObject(name = "AUTH_009", summary = "카카오 친구 목록 조회 장애", value = KAKAO_FRIENDS_UNAVAILABLE_EXAMPLE),
                    ],
                ),
            ],
        ),
    )
    fun syncKakaoFriends(
        @Parameter(hidden = true) userId: Long,
        request: KakaoFriendSyncRequest,
    ): ApiResponse<KakaoFriendSyncResponse>

    @Operation(
        summary = "친구 프로필 조회",
        description = """
            친구 목록에서 들어가는 친구 위시 프로필(FRND-PG-004)을 조회합니다. 서로 친구인 회원만 조회할 수 있습니다.
            fundings는 진행 중인 펀딩을 마감일이 가까운 순서로 반환합니다.
            친구 본인의 생일 펀딩과, 친구가 받는 사람이고 프로필 노출에 동의한 공개 전 서프라이즈를 포함합니다.
            서프라이즈는 받는 사람 본인에게는 반환하지 않습니다.
            firstParticipantName은 가장 먼저 참여한 사람의 이름이며 참여자가 없으면 null입니다.
            confirmedPercentage는 확정 금액 기준 달성률(소수점 버림)입니다.
            wishes는 최근 담은 순서이며, 진행 중인 펀딩에 쓰인 위시는 제외합니다. 친구 프로필에서는 wishesVisible이 항상 true입니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [Content(examples = [ExampleObject(value = FRIEND_PROFILE_EXAMPLE)])],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
        SwaggerApiResponse(
            responseCode = "404",
            description = "친구가 아니거나 탈퇴함",
            content = [Content(examples = [ExampleObject(value = FRIEND_NOT_FOUND_EXAMPLE)])],
        ),
    )
    fun getFriendProfile(
        @Parameter(hidden = true) userId: Long,
        @Parameter(description = "친구 회원 ID") friendId: Long,
    ): ApiResponse<FriendProfileResponse>

    @Operation(
        summary = "친구 위시 상세 조회",
        description = """
            친구 프로필에서 위시를 눌렀을 때의 상세(FRND-PG-006)를 조회합니다. 서로 친구인 회원만 조회할 수 있습니다.
            activeSurpriseFundingId는 이 친구가 받는 사람인 진행 중(공개 전) 서프라이즈의 ID입니다.
            activeSurpriseShareKey는 동일한 진행 중 서프라이즈의 공유 키이며, 값이 있으면 /share/{shareKey}로 이동할 수 있습니다.
            값이 있으면 '같이 보태기', null이면 '친구 몰래 서프라이즈 열기'를 보여줍니다. 친구당 진행 중 서프라이즈는 1개입니다.
        """,
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "조회 성공",
            content = [Content(examples = [ExampleObject(value = FRIEND_WISH_EXAMPLE)])],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
        SwaggerApiResponse(
            responseCode = "404",
            description = "친구가 아니거나 친구의 위시가 아님",
            content = [Content(examples = [ExampleObject(value = FRIEND_NOT_FOUND_EXAMPLE)])],
        ),
    )
    fun getFriendWish(
        @Parameter(hidden = true) userId: Long,
        @Parameter(description = "친구 회원 ID") friendId: Long,
        @Parameter(description = "친구의 위시 ID") wishId: Long,
    ): ApiResponse<FriendWishResponse>

    @Operation(
        summary = "친구 끊기",
        description = "친구 관계를 양쪽 모두에서 삭제합니다.",
    )
    @ApiResponses(
        SwaggerApiResponse(
            responseCode = "200",
            description = "친구 끊기 성공",
            content = [Content(examples = [ExampleObject(value = SUCCESS_EXAMPLE)])],
        ),
        SwaggerApiResponse(responseCode = "401", description = "인증 실패"),
        SwaggerApiResponse(
            responseCode = "404",
            description = "친구가 아님",
            content = [Content(examples = [ExampleObject(value = FRIEND_NOT_FOUND_EXAMPLE)])],
        ),
    )
    fun deleteFriend(
        @Parameter(hidden = true) userId: Long,
        @Parameter(description = "친구 회원 ID") friendId: Long,
    ): ApiResponse<Nothing>

    companion object {
        private const val SUCCESS_EXAMPLE =
            """{ "success": true, "data": null, "error": null }"""

        private const val FRIEND_LIST_EXAMPLE = """
            {
              "success": true,
              "data": {
                "totalCount": 2,
                "upcomingBirthdayFriends": [
                  {
                    "userId": 2,
                    "name": "민지",
                    "profileImageUrl": "https://example.com/minji.jpg",
                    "birthday": "10-24",
                    "birthdayDday": 3,
                    "wishCount": 3,
                    "fundingInProgress": true,
                    "surpriseFundingInProgress": false,
                    "fundingDeadline": "2026-10-30T23:59:59"
                  }
                ],
                "friends": [
                  {
                    "userId": 2,
                    "name": "민지",
                    "profileImageUrl": "https://example.com/minji.jpg",
                    "birthday": "10-24",
                    "birthdayDday": 3,
                    "wishCount": 3,
                    "fundingInProgress": true,
                    "surpriseFundingInProgress": false,
                    "fundingDeadline": "2026-10-30T23:59:59"
                  },
                  {
                    "userId": 3,
                    "name": "서준",
                    "profileImageUrl": null,
                    "birthday": null,
                    "birthdayDday": null,
                    "wishCount": 0,
                    "fundingInProgress": false,
                    "surpriseFundingInProgress": true,
                    "fundingDeadline": null
                  }
                ]
              },
              "error": null
            }
        """

        private const val KAKAO_FRIEND_SYNC_RESPONSE_EXAMPLE = """
            {
              "success": true,
              "data": {
                "syncedAt": "2026-12-17T14:00:00",
                "kakaoFriendCount": 20,
                "activeBotemMemberCount": 8,
                "alreadyConnectedCount": 5,
                "excludedByRemovalCount": 1,
                "newlyConnectedCount": 2
              },
              "error": null
            }
        """

        const val FRIEND_PROFILE_EXAMPLE = """
            {
              "success": true,
              "data": {
                "userId": 2,
                "name": "지유",
                "profileImageUrl": "https://example.com/jiyu.jpg",
                "birthday": "10-24",
                "birthdayDday": 3,
                "fundings": [
                  {
                    "fundingId": 31,
                    "shareKey": "0123456789abcdef0123456789abcdef",
                    "type": "SURPRISE",
                    "productName": "소니 WH-1000XM4",
                    "productImageUrl": "https://image.example.com/product.jpg",
                    "deadline": "2026-10-23T23:59:59.999999",
                    "remainingDays": 2,
                    "participantCount": 7,
                    "firstParticipantName": "민지",
                    "confirmedPercentage": 55
                  }
                ],
                "wishesVisible": true,
                "wishCount": 2,
                "wishes": [
                  {
                    "wishId": 11,
                    "productName": "모자",
                    "productImageUrl": "https://image.example.com/cap.jpg",
                    "price": 429000
                  },
                  {
                    "wishId": 10,
                    "productName": "Matin Kim 지갑",
                    "productImageUrl": "https://image.example.com/wallet.jpg",
                    "price": 327500
                  }
                ]
              },
              "error": null
            }
        """

        private const val FRIEND_WISH_EXAMPLE = """
            {
              "success": true,
              "data": {
                "wishId": 11,
                "productName": "모자",
                "productImageUrl": "https://image.example.com/cap.jpg",
                "price": 429000,
                "productUrl": "https://link.coupang.com/a/example",
                "sellerName": "쿠팡",
                "activeSurpriseFundingId": null,
                "activeSurpriseShareKey": null
              },
              "error": null
            }
        """

        private const val FRIEND_TARGET_NOT_FOUND_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": {
                "code": "FRIEND_001",
                "message": "친구를 맺을 회원을 찾을 수 없습니다.",
                "detail": null
              }
            }
        """

        private const val FRIEND_NOT_FOUND_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": {
                "code": "FRIEND_002",
                "message": "친구가 아닌 회원입니다.",
                "detail": null
              }
            }
        """

        private const val INVALID_INPUT_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": { "code": "COMMON_001", "message": "잘못된 입력값입니다.", "detail": "code: 공백일 수 없습니다" }
            }
        """

        private const val KAKAO_LOGIN_FAILED_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": { "code": "AUTH_004", "message": "카카오 로그인에 실패했습니다.", "detail": null }
            }
        """

        private const val INVALID_REDIRECT_URI_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": { "code": "AUTH_005", "message": "허용되지 않은 redirect URI입니다.", "detail": null }
            }
        """

        private const val KAKAO_UNAVAILABLE_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": { "code": "AUTH_007", "message": "카카오 로그인 서비스를 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요.", "detail": null }
            }
        """

        private const val KAKAO_FRIENDS_CONSENT_REQUIRED_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": { "code": "AUTH_008", "message": "카카오 친구 목록 제공 동의가 필요합니다.", "detail": null }
            }
        """

        private const val KAKAO_FRIENDS_UNAVAILABLE_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": { "code": "AUTH_009", "message": "카카오 친구 목록을 일시적으로 조회할 수 없습니다. 잠시 후 다시 시도해 주세요.", "detail": null }
            }
        """

        private const val KAKAO_ACCOUNT_MISMATCH_EXAMPLE = """
            {
              "success": false,
              "data": null,
              "error": { "code": "FRIEND_004", "message": "현재 로그인한 카카오 계정과 일치하지 않습니다.", "detail": null }
            }
        """
    }
}
