package com.exam.learning.support;

import com.exam.learning.config.LearningModuleConfig;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 学习模块的时间口径。
 *
 * <p>约定（见架构文档 §2）：</p>
 * <ul>
 *   <li>数据库里的新时间列统一存 {@link LocalDateTime}（Asia/Shanghai）；</li>
 *   <li>API 返回 {@link OffsetDateTime}，序列化成带 {@code +08:00} 的 ISO8601；</li>
 *   <li>调用 domain policy 时显式转 {@link Instant}。</li>
 * </ul>
 *
 * <p>存 LocalDateTime 而不是 Instant，是为了与既有 MySQL 列（DATETIME）和
 * {@code serverTimezone=Asia/Shanghai} 的连接串保持一致；转换只在边界处发生一次。</p>
 */
@Component
public class LearningTime {

    private final Clock clock;

    public LearningTime(Clock clock) {
        this.clock = clock;
    }

    /**
     * 当前时间（秒级截断）。
     *
     * <p>截断到秒是刻意的：会话的 {@code started_at} 会作为「同一秒内重复创建」的判据之一，
     * 毫秒噪声会让本应相同的两次调用产生不同快照时间。</p>
     */
    public LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.SECONDS),
                LearningModuleConfig.STUDY_ZONE);
    }

    public Instant nowInstant() {
        return clock.instant();
    }

    /** 数据库 LocalDateTime → API 的 +08:00 时间；null 透传。 */
    public static OffsetDateTime toApi(LocalDateTime value) {
        return value == null ? null : value.atZone(LearningModuleConfig.STUDY_ZONE).toOffsetDateTime();
    }

    /** 数据库 LocalDateTime → policy 需要的 Instant；null 透传。 */
    public static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.atZone(LearningModuleConfig.STUDY_ZONE).toInstant();
    }
}
