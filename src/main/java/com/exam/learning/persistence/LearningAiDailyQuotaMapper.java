package com.exam.learning.persistence;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.exam.learning.ai.LearningAiDailyQuota;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 每日额度 Mapper。行锁 + 唯一键保证并发下不会超额。 */
public interface LearningAiDailyQuotaMapper extends BaseMapper<LearningAiDailyQuota> {

    int ensureRow(@Param("userId") Long userId, @Param("quotaDate") LocalDate quotaDate,
                  @Param("updatedAt") LocalDateTime updatedAt);

    /** 行锁：额度扣减必须串行，否则两个并发请求会同时通过「还剩 1 次」的检查。 */
    LearningAiDailyQuota selectForUpdate(@Param("userId") Long userId, @Param("quotaDate") LocalDate quotaDate);

    LearningAiDailyQuota selectOne(@Param("userId") Long userId, @Param("quotaDate") LocalDate quotaDate);

    int reserveOneCall(@Param("userId") Long userId,
                       @Param("quotaDate") LocalDate quotaDate,
                       @Param("updatedAt") LocalDateTime updatedAt);

    int addUsage(@Param("userId") Long userId,
                 @Param("quotaDate") LocalDate quotaDate,
                 @Param("promptTokens") Long promptTokens,
                 @Param("completionTokens") Long completionTokens,
                 @Param("updatedAt") LocalDateTime updatedAt);
}
