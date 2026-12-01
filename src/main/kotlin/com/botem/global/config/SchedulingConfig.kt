package com.botem.global.config

import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

// Outbox 발행·정리(OutboxRelay)를 주기적으로 실행한다
@Configuration
@EnableScheduling
class SchedulingConfig
