package com.exam.learning.ai;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 每日额度行（{@code learning_ai_daily_quota}）。
 *
 * <p>{@code reservedCalls} 在「创建任务」的同一个短事务里 +1，失败也不退还 ——
 * 退还等于给「反复失败重试」开了免费通道，而失败往往已经产生了费用。</p>
 */
@Data
@TableName("learning_ai_daily_quota")
public class LearningAiDailyQuota {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private LocalDate quotaDate;

    private Integer reservedCalls;

    private Long promptTokens;

    private Long completionTokens;

    private LocalDateTime updatedAt;
}
