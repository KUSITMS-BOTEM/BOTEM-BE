package com.botem.domain.home.dto.response

import com.botem.domain.funding.repository.projection.FundingParticipantPreviewProjection
import com.botem.global.file.FileUrl

data class HomeFundingParticipantPreviewResponse(
    val participantName: String,
    @FileUrl val profileImageUrl: String?,
) {
    companion object {
        fun from(preview: FundingParticipantPreviewProjection): HomeFundingParticipantPreviewResponse =
            HomeFundingParticipantPreviewResponse(
                participantName = preview.participantName,
                profileImageUrl = preview.profileImageUrl,
            )
    }
}
