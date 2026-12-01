package com.botem.global.file

import com.botem.global.property.FileDeliveryMode
import com.botem.global.property.FileDeliveryProperties
import com.botem.global.property.S3Properties
import org.springframework.stereotype.Component
import software.amazon.awssdk.services.cloudfront.CloudFrontUtilities
import software.amazon.awssdk.services.cloudfront.model.CannedSignerRequest
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Clock
import java.util.Base64

// DB에는 업로드 때 받은 공개 S3 URL이 저장되어 있다. 응답으로 내보낼 때만 전송 방식에 맞는 URL로 바꾼다
@Component
class FileUrlResolver(
    s3Properties: S3Properties,
    private val properties: FileDeliveryProperties,
    private val s3Presigner: S3Presigner,
    private val clock: Clock,
) {

    private val bucket = s3Properties.bucket
    private val storedUrlPrefix = "${s3Properties.publicBaseUrl}/"
    private val cloudFrontUtilities = CloudFrontUtilities.create()
    private val cloudFrontPrivateKey: PrivateKey? =
        properties.cloudfront.privateKey
            ?.takeIf { properties.mode == FileDeliveryMode.CLOUDFRONT }
            ?.let(::parsePrivateKey)

    // 우리 버킷의 URL이 아니면(카카오 프로필 이미지, 외부 상품 이미지 등) 그대로 둔다
    fun resolve(storedUrl: String): String {
        if (properties.mode == FileDeliveryMode.S3 || !storedUrl.startsWith(storedUrlPrefix)) {
            return storedUrl
        }

        val key = storedUrl.removePrefix(storedUrlPrefix)
        return when (properties.mode) {
            FileDeliveryMode.S3 -> storedUrl
            FileDeliveryMode.PRESIGNED -> presignedGetUrl(key)
            FileDeliveryMode.CLOUDFRONT -> cloudFrontUrl(key)
        }
    }

    private fun presignedGetUrl(key: String): String =
        s3Presigner.presignGetObject(
            GetObjectPresignRequest.builder()
                .signatureDuration(properties.signedUrlTtl)
                .getObjectRequest { it.bucket(bucket).key(key) }
                .build(),
        ).url().toString()

    private fun cloudFrontUrl(key: String): String {
        val url = "https://${properties.cloudfront.domain}/$key"
        if (PUBLIC_KEY_PREFIXES.any(key::startsWith)) {
            return url
        }

        return cloudFrontUtilities.getSignedUrlWithCannedPolicy(
            CannedSignerRequest.builder()
                .resourceUrl(url)
                .keyPairId(properties.cloudfront.keyPairId)
                .privateKey(cloudFrontPrivateKey)
                .expirationDate(clock.instant().plus(properties.signedUrlTtl))
                .build(),
        ).url()
    }

    private fun parsePrivateKey(value: String): PrivateKey {
        val base64 = value
            .replace(Regex("-----(BEGIN|END) PRIVATE KEY-----"), "")
            .replace(Regex("\\s"), "")
        return KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)))
    }

    companion object {
        // 프로필 이미지만 공개. 롤링페이퍼 사진·음성과 선물 인증 사진은 서명 URL로만 연다
        private val PUBLIC_KEY_PREFIXES = listOf("profile/")
    }
}
