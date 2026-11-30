package com.exam.learning.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 学习会话（一轮练习）。
 *
 * <p>对应 V5 的 {@code learning_session}。状态只有 ACTIVE → FINISHED / ABANDONED，
 * 结束后题面、作答和规则不可重写。</p>
 *
 * <p>{@code version} 是乐观锁：会话级动作（结束、放弃、汇总分数）用条件更新
 * {@code WHERE id=? AND user_id=? AND version=?} 防并发覆盖。
 * 不接 MyBatis-Plus 的 {@code @Version} 自动锁——项目里没有注册
 * OptimisticLockerInnerInterceptor，写了注解也不会生效，反而让人误以为有保护。</p>
 */
@Data
@TableName("learning_session")
public class LearningSession {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_FINISHED = "FINISHED";
    public static final String STATUS_ABANDONED = "ABANDONED";

    public static final String MODE_FREE = "FREE";
    public static final String MODE_SIMULATION = "SIMULATION";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long bankId;

    /** FREE / SIMULATION */
    private String mode;

    /** RANDOM / RECOMMENDED / PAPER */
    private String strategy;

    private String status;

    /** 创建请求幂等键（前端生成），与 user_id 组成唯一键 */
    private String createRequestId;

    /** 规范化请求体的 SHA-256：同 ID 不同内容必须 409，而不是悄悄返回旧会话 */
    private String createPayloadHash;

    /** 答错扣分比例，0.5 表示 50%；FREE 恒为 0 */
    private BigDecimal penaltyRatio;

    private String scoreRuleVersion;

    private String recommendationRuleVersion;

    /** 选题范围与随机种子的规范 JSON，便于复盘「为什么抽到这些题」 */
    private String filterJson;

    private Integer requestedCount;

    private Integer actualCount;

    private BigDecimal fullScore;

    /** 已确定得分（可负），主观题未评价时不含其分值 */
    private BigDecimal knownScore;

    private Integer pendingCount;

    private Boolean scoreFinalized;

    private Integer durationSeconds;

    private LocalDateTime startedAt;

    private LocalDateTime deadlineAt;

    private LocalDateTime finishedAt;

    private LocalDateTime updatedAt;

    private Long version;

    public boolean active() {
        return STATUS_ACTIVE.equals(status);
    }

    public boolean finished() {
        return STATUS_FINISHED.equals(status);
    }

    public boolean simulation() {
        return MODE_SIMULATION.equals(mode);
    }
}
