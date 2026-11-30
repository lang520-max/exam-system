package com.exam.learning.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 个人刷题模块配置。
 *
 * <p><b>默认全部关闭</b>：学习模块是新增入口，生产只有在后端（任务 A）与前端（任务 B）
 * 的完整闭环验收通过后才由环境变量 {@code LEARNING_ENABLED=true} 打开。
 * 开关关闭时 {@code /api/learning/**} 根本不会注册控制器，请求得到 404，
 * 而不是「接口在、但返回一个空壳」—— 后者会让前端误以为可以进入半成品流程。</p>
 *
 * <p>{@code scheduling-enabled} 与 {@code enabled} 分开：测试档需要「接口开、定时任务关」，
 * 否则刚建好的会话可能被定时任务扫成超时，测试变成跟时钟赛跑。</p>
 */
@Data
@Component
@ConfigurationProperties(prefix = "learning")
public class LearningProperties {

    /** 学习模块总开关（关闭时所有学习接口 404） */
    private boolean enabled = false;

    /** 过期会话清理定时任务开关（测试档关闭） */
    private boolean schedulingEnabled = true;

    /** 模拟练习默认扣分比例：0.5 表示答错扣「题目分值 × 50%」 */
    private BigDecimal defaultPenaltyRatio = new BigDecimal("0.5000");

    /** 随机 / 推荐抽题的单轮上限 */
    private int maxRandomCount = 50;

    /** 按完整卷练习的单轮上限 */
    private int maxPaperCount = 200;

    /** 过期扫描间隔（毫秒），架构约定每 30 秒一批 */
    private long expireSweepIntervalMs = 30_000;

    /** 单批最多处理的过期会话数，避免一次长事务 */
    private int expireBatchSize = 50;

    /** 答案最大字符数；超长返回 413 而不是静默截断 */
    private int maxAnswerChars = 10_000;

    /** 单题分值上限（V1 约定正数且不超过 10000） */
    private BigDecimal maxQuestionScore = new BigDecimal("10000");

    /** 模拟练习时长范围（秒） */
    private int minDurationSeconds = 300;
    private int maxDurationSeconds = 10_800;

    /** 模拟练习默认时长（秒） */
    private int defaultDurationSeconds = 5_400;
}
