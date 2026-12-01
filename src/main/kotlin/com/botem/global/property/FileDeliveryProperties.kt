package com.botem.global.property

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

@ConfigurationProperties(prefix = "file-delivery")
data class FileDeliveryProperties(
    val mode: FileDeliveryMode = FileDeliveryMode.S3,
    // 서명 URL(Presigned GET, CloudFront Signed URL)의 유효 시간
    val signedUrlTtl: Duration = Duration.ofHours(1),
    val cloudfront: CloudFront = CloudFront(),
) {
    init {
        if (mode == FileDeliveryMode.CLOUDFRONT) {
            require(!cloudfront.domain.isNullOrBlank()) { "file-delivery.cloudfront.domain이 필요합니다" }
            require(!cloudfront.keyPairId.isNullOrBlank()) { "file-delivery.cloudfront.key-pair-id가 필요합니다" }
            require(!cloudfront.privateKey.isNullOrBlank()) { "file-delivery.cloudfront.private-key가 필요합니다" }
        }
    }

    data class CloudFront(
        val domain: String? = null,
        val keyPairId: String? = null,
        // PKCS#8 개인 키. 환경 변수로 넘기기 쉽도록 PEM 머리글 없이 Base64 한 줄로도 받는다
        val privateKey: String? = null,
    )
}

enum class FileDeliveryMode {
    // 저장된 공개 S3 URL을 그대로 내려준다. 버킷 공개 읽기를 막기 전에만 쓴다
    S3,

    // 모든 파일을 S3 Presigned GET URL로 내려준다. 버킷 공개를 막은 뒤의 롤백 경로다
    PRESIGNED,

    // 공개 파일은 CloudFront URL, 비공개 파일은 CloudFront Signed URL로 내려준다
    CLOUDFRONT,
}
