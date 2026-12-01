package com.botem.global.file

import com.botem.global.config.FileUrlJacksonConfig
import com.botem.global.property.FileDeliveryMode
import com.botem.global.property.FileDeliveryProperties
import com.botem.global.property.S3Properties
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.presigner.S3Presigner
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.security.KeyPairGenerator
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FileUrlResolverTest {

    private val s3Properties = S3Properties(bucket = "botem-test", region = "ap-northeast-2")
    private val s3Presigner = S3Presigner.builder()
        .region(Region.AP_NORTHEAST_2)
        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test-access", "test-secret")))
        .build()
    private val clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC)
    private val privateKey = Base64.getEncoder().encodeToString(
        KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private.encoded,
    )

    @Test
    fun `s3 모드는 저장된 URL을 그대로 내려준다`() {
        val resolver = resolver(FileDeliveryProperties(mode = FileDeliveryMode.S3))

        assertEquals(ROLLING_PAPER_URL, resolver.resolve(ROLLING_PAPER_URL))
    }

    @Test
    fun `우리 버킷이 아닌 URL은 어떤 모드에서도 바꾸지 않는다`() {
        val resolver = resolver(cloudFrontProperties())
        val kakaoImageUrl = "https://k.kakaocdn.net/dn/profile.jpg"

        assertEquals(kakaoImageUrl, resolver.resolve(kakaoImageUrl))
    }

    @Test
    fun `presigned 모드는 비공개 파일과 프로필 모두 서명된 S3 URL로 내려준다`() {
        val resolver = resolver(FileDeliveryProperties(mode = FileDeliveryMode.PRESIGNED))

        listOf(ROLLING_PAPER_URL, PROFILE_URL).forEach { storedUrl ->
            val resolved = URI(resolver.resolve(storedUrl))

            assertEquals(URI(storedUrl).path, resolved.path)
            assertTrue(resolved.query.contains("X-Amz-Signature="))
            assertTrue(resolved.query.contains("X-Amz-Expires=3600"))
        }
    }

    @Test
    fun `cloudfront 모드는 프로필을 서명 없는 CloudFront URL로 내려준다`() {
        val resolver = resolver(cloudFrontProperties())

        assertEquals("https://files.botem.test/profile/1/$UUID.jpg", resolver.resolve(PROFILE_URL))
    }

    @Test
    fun `cloudfront 모드는 롤링페이퍼와 선물 인증 파일을 만료 시각이 있는 Signed URL로 내려준다`() {
        val resolver = resolver(cloudFrontProperties())
        val expectedExpires = clock.instant().plusSeconds(3600).epochSecond

        listOf(ROLLING_PAPER_URL, GIFT_VERIFICATION_URL).forEach { storedUrl ->
            val resolved = URI(resolver.resolve(storedUrl))

            assertEquals("files.botem.test", resolved.host)
            assertEquals(URI(storedUrl).path, resolved.path)
            assertTrue(resolved.query.contains("Expires=$expectedExpires"))
            assertTrue(resolved.query.contains("Signature="))
            assertTrue(resolved.query.contains("Key-Pair-Id=K123TEST"))
        }
    }

    @Test
    fun `같은 시간대에 만든 Signed URL은 정시로 맞춘 같은 만료 시각을 쓴다`() {
        val at0010 = resolver(cloudFrontProperties(), Clock.fixed(Instant.parse("2026-12-01T00:10:00Z"), ZoneOffset.UTC))
        val at0059 = resolver(cloudFrontProperties(), Clock.fixed(Instant.parse("2026-12-01T00:59:59Z"), ZoneOffset.UTC))
        val expectedExpires = Instant.parse("2026-12-01T02:00:00Z").epochSecond

        val first = at0010.resolve(ROLLING_PAPER_URL)

        assertTrue(first.contains("Expires=$expectedExpires"))
        assertEquals(first, at0059.resolve(ROLLING_PAPER_URL))
    }

    @Test
    fun `조회 응답으로 내려간 URL을 저장 형식으로 되돌린다`() {
        val resolver = resolver(cloudFrontProperties())

        val signed = resolver.resolve(ROLLING_PAPER_URL)
        val presigned = resolver(FileDeliveryProperties(mode = FileDeliveryMode.PRESIGNED)).resolve(ROLLING_PAPER_URL)

        assertEquals(ROLLING_PAPER_URL, resolver.toStoredUrl(signed))
        assertEquals(ROLLING_PAPER_URL, resolver.toStoredUrl(presigned))
        assertEquals(ROLLING_PAPER_URL, resolver.toStoredUrl(ROLLING_PAPER_URL))
        assertEquals("https://evil.example.com/x.jpg?a=1", resolver.toStoredUrl("https://evil.example.com/x.jpg?a=1"))
    }

    @Test
    fun `cloudfront 모드에 필요한 설정이 없으면 시작하지 않는다`() {
        assertThrows<IllegalArgumentException> {
            FileDeliveryProperties(mode = FileDeliveryMode.CLOUDFRONT)
        }
    }

    @Test
    fun `응답 직렬화 시 @FileUrl 필드만 바꾸고 null은 그대로 둔다`() {
        val module = FileUrlJacksonConfig().fileUrlModule(resolver(cloudFrontProperties()))
        val mapper = JsonMapper.builder().addModule(module).build()

        val json = mapper.writeValueAsString(
            SampleResponse(photoUrl = ROLLING_PAPER_URL, voiceUrl = null, profileImageUrl = PROFILE_URL, originalUrl = ROLLING_PAPER_URL),
        )
        val node = mapper.readTree(json)

        assertTrue(node["photoUrl"].asString().contains("Signature="))
        assertTrue(node["voiceUrl"].isNull)
        assertEquals("https://files.botem.test/profile/1/$UUID.jpg", node["profileImageUrl"].asString())
        assertEquals(ROLLING_PAPER_URL, node["originalUrl"].asString())
    }

    private fun resolver(properties: FileDeliveryProperties, clock: Clock = this.clock) =
        FileUrlResolver(s3Properties, properties, s3Presigner, clock)

    private fun cloudFrontProperties() =
        FileDeliveryProperties(
            mode = FileDeliveryMode.CLOUDFRONT,
            cloudfront = FileDeliveryProperties.CloudFront(
                domain = "files.botem.test",
                keyPairId = "K123TEST",
                privateKey = "-----BEGIN PRIVATE KEY-----\n$privateKey\n-----END PRIVATE KEY-----",
            ),
        )

    data class SampleResponse(
        @FileUrl val photoUrl: String?,
        @FileUrl val voiceUrl: String?,
        @FileUrl val profileImageUrl: String?,
        val originalUrl: String,
    )

    companion object {
        private const val UUID = "0b7c9f7e-1c2d-4e5f-8a9b-0c1d2e3f4a5b"
        private const val BASE_URL = "https://botem-test.s3.ap-northeast-2.amazonaws.com"
        private const val ROLLING_PAPER_URL = "$BASE_URL/rolling-paper/10/photo/$UUID.jpg"
        private const val GIFT_VERIFICATION_URL = "$BASE_URL/gift-verification/1/2/$UUID.png"
        private const val PROFILE_URL = "$BASE_URL/profile/1/$UUID.jpg"
    }
}
