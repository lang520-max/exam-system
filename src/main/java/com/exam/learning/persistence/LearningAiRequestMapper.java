package com.exam.learning.persistence;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.exam.learning.ai.LearningAiRequest;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

/** 讲解任务 Mapper。所有读写都带 user_id：别人的任务一律当作不存在。 */
public interface LearningAiRequestMapper extends BaseMapper<LearningAiRequest> {

    LearningAiRequest selectBoundRequest(@Param("userId") Long userId, @Param("requestId") String requestId);

    int bindRequest(@Param("userId") Long userId, @Param("requestId") String requestId,
                    @Param("jobId") Long jobId);

    LearningAiRequest selectByIdAndUser(@Param("id") Long id, @Param("userId") Long userId);

    LearningAiRequest selectByRequestId(@Param("userId") Long userId, @Param("requestId") String requestId);

    /** 同用户同指纹最近一次成功结果（缓存）。 */
    LearningAiRequest selectCached(@Param("userId") Long userId, @Param("inputHash") String inputHash);

    /** 同用户同指纹、仍在进行中的任务（并发同 hash 只调用一次）。 */
    LearningAiRequest selectUnfinishedByHash(@Param("userId") Long userId, @Param("inputHash") String inputHash);

    int countUnfinished(@Param("userId") Long userId);

    int countCreatedSince(@Param("userId") Long userId, @Param("since") LocalDateTime since);

    /** CAS PENDING → RUNNING：只有一个执行者能真正发出请求。 */
    int markRunning(@Param("id") Long id, @Param("updatedAt") LocalDateTime updatedAt);

    int markSucceeded(@Param("id") Long id,
                      @Param("text") String text,
                      @Param("promptTokens") Long promptTokens,
                      @Param("completionTokens") Long completionTokens,
                      @Param("updatedAt") LocalDateTime updatedAt);

    int markFailed(@Param("id") Long id,
                   @Param("status") String status,
                   @Param("failureCode") String failureCode,
                   @Param("updatedAt") LocalDateTime updatedAt);

    /** 进程重启后，队列里丢掉、且从未派发的 PENDING（早于 before 创建）改 FAILED。 */
    int markStalePending(@Param("status") String status,
                         @Param("failureCode") String failureCode,
                         @Param("before") LocalDateTime before,
                         @Param("updatedAt") LocalDateTime updatedAt);

    /** 进程重启后，残留的 RUNNING 一律改 UNKNOWN（不重发）。 */
    int markRunningAsUnknown(@Param("updatedAt") LocalDateTime updatedAt);

    int addUsage(@Param("id") Long id,
                 @Param("promptTokens") Long promptTokens,
                 @Param("completionTokens") Long completionTokens,
                 @Param("updatedAt") LocalDateTime updatedAt);
}
