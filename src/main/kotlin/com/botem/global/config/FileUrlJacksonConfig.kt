package com.botem.global.config

import com.botem.global.file.FileUrl
import com.botem.global.file.FileUrlResolver
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import tools.jackson.core.JsonGenerator
import tools.jackson.databind.BeanDescription
import tools.jackson.databind.JacksonModule
import tools.jackson.databind.SerializationConfig
import tools.jackson.databind.SerializationContext
import tools.jackson.databind.ValueSerializer
import tools.jackson.databind.module.SimpleModule
import tools.jackson.databind.ser.BeanPropertyWriter
import tools.jackson.databind.ser.ValueSerializerModifier

@Configuration
class FileUrlJacksonConfig {

    // @FileUrl 필드는 응답 직렬화 시점에 전송용 URL로 바꾼다. null은 Jackson이 따로 처리해 이 직렬화기에 오지 않는다
    @Bean
    fun fileUrlModule(fileUrlResolver: FileUrlResolver): JacksonModule {
        val serializer = object : ValueSerializer<Any>() {
            override fun serialize(value: Any, generator: JsonGenerator, context: SerializationContext) {
                generator.writeString(fileUrlResolver.resolve(value as String))
            }
        }

        return SimpleModule("file-url").setSerializerModifier(
            object : ValueSerializerModifier() {
                override fun changeProperties(
                    config: SerializationConfig,
                    beanDesc: BeanDescription.Supplier,
                    beanProperties: MutableList<BeanPropertyWriter>,
                ): MutableList<BeanPropertyWriter> {
                    beanProperties
                        .filter { it.getAnnotation(FileUrl::class.java) != null }
                        .forEach { it.assignSerializer(serializer) }
                    return beanProperties
                }
            },
        )
    }
}
