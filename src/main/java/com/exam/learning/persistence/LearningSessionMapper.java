package com.exam.learning.persistence;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.exam.learning.persistence.entity.LearningSession;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 学习会话 Mapper。
 *
 * <p>所有按 ID 的读写都带 {@code user_id}：<b>不同用户资源统一 404</b>，
 * 而不是 403 —— 403 等于告诉对方「这条记录确实存在」。</p>
 */
public interface LearningSessionMapper extends BaseMapper<LearningSession> {

    LearningSession selectByIdAndUser(@Param("id") Long id, @Param("userId") Long userId);

    /** 行锁：会话级动作（提交、结束、放弃）先锁会话，再锁题目，避免交叉死锁。 */
    LearningSession selectForUpdate(@Param("id") Long id, @Param("userId") Long userId);

    LearningSession selectByRequestId(@Param("userId") Long userId, @Param("requestId") String requestId);

    /** 汇总分数与待评价数量；finished 时同步 score_finalized。 */
    int updateAggregate(@Param("id") Long id,
                        @Param("userId") Long userId,
                        @Param("knownScore") java.math.BigDecimal knownScore,
                        @Param("pendingCount") int pendingCount,
                        @Param("scoreFinalized") boolean scoreFinalized,
                        @Param("updatedAt") LocalDateTime updatedAt);

    /** ACTIVE → FINISHED，条件更新保证只结束一次。 */
    int markFinished(@Param("id") Long id,
                     @Param("userId") Long userId,
                     @Param("finishedAt") LocalDateTime finishedAt,
                     @Param("knownScore") java.math.BigDecimal knownScore,
                     @Param("pendingCount") int pendingCount,
                     @Param("scoreFinalized") boolean scoreFinalized,
                     @Param("updatedAt") LocalDateTime updatedAt);

    /** ACTIVE → ABANDONED，幂等。 */
    int markAbandoned(@Param("id") Long id,
                      @Param("userId") Long userId,
                      @Param("updatedAt") LocalDateTime updatedAt);

    /** 定时任务用：已过截止时间但仍 ACTIVE 的会话 ID。 */
    List<Long> selectExpiredIds(@Param("now") LocalDateTime now, @Param("limit") int limit);

    List<LearningSession> selectPage(@Param("userId") Long userId,
                                     @Param("bankId") Long bankId,
                                     @Param("status") String status,
                                     @Param("offset") int offset,
                                     @Param("size") int size);

    long countPage(@Param("userId") Long userId,
                   @Param("bankId") Long bankId,
                   @Param("status") String status);
}
