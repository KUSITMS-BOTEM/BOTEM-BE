package com.botem.global.file

import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import tools.jackson.databind.json.JsonMapper
import java.security.KeyPairGenerator
import java.util.Base64
import kotlin.test.assertTrue

// 애플리케이션이 쓰는 JsonMapper(HTTP 응답 변환기와 같은 빈)에 @FileUrl 처리가 등록되는지 확인한다
@SpringBootTest
class FileUrlJacksonIntegrationTest {

    @Autowired
    private lateinit var jsonMapper: JsonMapper

    @Test
    fun `애플리케이션 JsonMapper는 @FileUrl 필드를 전송용 URL로 바꾼다`() {
        val json = jsonMapper.writeValueAsString(
            FileUrlResolverTest.SampleResponse(
                photoUrl = "https://botem-local.s3.ap-northeast-2.amazonaws.com/rolling-paper/1/photo/a.jpg",
                voiceUrl = null,
                profileImageUrl = null,
                originalUrl = "unchanged",
            ),
        )

        assertTrue(json.contains("https://files.botem.test/rolling-paper/1/photo/a.jpg?Expires="))
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun fileDeliveryProperties(registry: DynamicPropertyRegistry) {
            val privateKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
            registry.add("s3.bucket") { "botem-local" }
            registry.add("s3.region") { "ap-northeast-2" }
            registry.add("file-delivery.mode") { "cloudfront" }
            registry.add("file-delivery.cloudfront.domain") { "files.botem.test" }
            registry.add("file-delivery.cloudfront.key-pair-id") { "K123TEST" }
            registry.add("file-delivery.cloudfront.private-key") { Base64.getEncoder().encodeToString(privateKey.encoded) }
        }
    }
}
