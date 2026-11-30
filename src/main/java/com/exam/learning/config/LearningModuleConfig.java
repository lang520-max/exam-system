package com.exam.learning.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

/**
 * 学习模块的基础设施 Bean。
 *
 * <p>只提供一个 {@link Clock}：新模块的时间全部走它，服务端决定 started / deadline / submitted /
 * finished，不接受浏览器时间。抽成 Bean 而不是直接 {@code LocalDateTime.now()} 的原因很实际——
 * 过期结束、48 小时冷却这些规则必须能在测试里把时钟拨到「两小时后」验证，
 * 否则只能 sleep，既慢又随机失败。</p>
 */
@Configuration
public class LearningModuleConfig {

    /** 学习模块统一使用东八区；旧模块的全局时区配置不动。 */
    public static final ZoneId STUDY_ZONE = ZoneId.of("Asia/Shanghai");

    @Bean
    public Clock learningClock() {
        return Clock.system(STUDY_ZONE);
    }
}
