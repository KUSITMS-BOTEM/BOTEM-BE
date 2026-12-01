package com.botem.global.file

// 응답 DTO에서 S3에 저장된 파일 URL 필드에 붙인다. 직렬화할 때 FileUrlResolver로 전송용 URL로 바뀐다
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
annotation class FileUrl
