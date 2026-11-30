package com.exam.learning.persistence;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.exam.learning.persistence.entity.LearningSessionItem;
import com.exam.learning.persistence.row.AggregateRow;
import com.exam.learning.persistence.row.EvidenceRow;
import com.exam.learning.persistence.row.LatestAttemptRow;
import com.exam.learning.persistence.row.SubjectiveStatRow;
import org.apache.ibatis.annotations.Param;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 会话题目 Mapper。
 *
 * <p>item 的所有条件更新都同时带 {@code session_id} 和 {@code user_id}：
 * 只按 {@code itemId} 更新，会让「把 A 会话的题目 ID 塞进 B 会话 URL」这种请求
 * 直接改到别人的数据。URL 里的 sid 必须与 item 的真实归属一致。</p>
 */
public interface LearningSessionItemMapper extends BaseMapper<LearningSessionItem> {

    List<com.exam.learning.persistence.row.ReviewAttemptRow> selectReviewPage(
            @Param("userId") Long userId, @Param("bankId") Long bankId, @Param("now") LocalDateTime now,
            @Param("afterAt") LocalDateTime afterAt, @Param("afterId") long afterId, @Param("limit") int limit);

    /** 只按 id + 所有者读取（AI 讲解校验用：URL 里只有 itemId）。 */
    LearningSessionItem selectByIdAndUser(@Param("itemId") Long itemId, @Param("userId") Long userId);

    LearningSessionItem selectByIdInSession(@Param("itemId") Long itemId,
                                            @Param("sessionId") Long sessionId,
                                            @Param("userId") Long userId);

    LearningSessionItem selectForUpdate(@Param("itemId") Long itemId,
                                        @Param("sessionId") Long sessionId,
                                        @Param("userId") Long userId);

    List<LearningSessionItem> selectBySession(@Param("sessionId") Long sessionId,
                                              @Param("userId") Long userId);

    /** 交卷时锁住整轮题目，防止「结束」与「暂存」同时到达时改到已判分的行。 */
    List<LearningSessionItem> lockBySession(@Param("sessionId") Long sessionId,
                                            @Param("userId") Long userId);

    int updateDraft(@Param("itemId") Long itemId,
                    @Param("sessionId") Long sessionId,
                    @Param("userId") Long userId,
                    @Param("answer") String answer,
                    @Param("expectedVersion") long expectedVersion,
                    @Param("updatedAt") LocalDateTime updatedAt);

    /** 逐题提交（FREE）：一次条件更新同时写入答案、幂等键与判分结果。 */
    int updateSubmission(@Param("itemId") Long itemId,
                         @Param("sessionId") Long sessionId,
                         @Param("userId") Long userId,
                         @Param("answer") String answer,
                         @Param("requestId") String requestId,
                         @Param("payloadHash") String payloadHash,
                         @Param("confidence") String confidence,
                         @Param("verdict") String verdict,
                         @Param("gradingSource") String gradingSource,
                         @Param("awardedScore") BigDecimal awardedScore,
                         @Param("signedScore") BigDecimal signedScore,
                         @Param("submittedAt") LocalDateTime submittedAt,
                         @Param("evaluatedAt") LocalDateTime evaluatedAt,
                         @Param("expectedVersion") long expectedVersion,
                         @Param("updatedAt") LocalDateTime updatedAt);

    /** 模拟练习交卷：把草稿转成提交，不改幂等键（模拟练习没有逐题提交）。 */
    int updateSubmissionOnFinish(@Param("itemId") Long itemId,
                                 @Param("sessionId") Long sessionId,
                                 @Param("userId") Long userId,
                                 @Param("answer") String answer,
                                 @Param("verdict") String verdict,
                                 @Param("gradingSource") String gradingSource,
                                 @Param("awardedScore") BigDecimal awardedScore,
                                 @Param("signedScore") BigDecimal signedScore,
                                 @Param("submittedAt") LocalDateTime submittedAt,
                                 @Param("evaluatedAt") LocalDateTime evaluatedAt,
                                 @Param("expectedVersion") long expectedVersion,
                                 @Param("updatedAt") LocalDateTime updatedAt);

    int updateConfidence(@Param("itemId") Long itemId,
                         @Param("sessionId") Long sessionId,
                         @Param("userId") Long userId,
                         @Param("confidence") String confidence,
                         @Param("expectedVersion") long expectedVersion,
                         @Param("updatedAt") LocalDateTime updatedAt);

    /** 主观题自评：重算而不是累加，重复自评不会把分数越叠越高。 */
    int updateSelfGrade(@Param("itemId") Long itemId,
                        @Param("sessionId") Long sessionId,
                        @Param("userId") Long userId,
                        @Param("verdict") String verdict,
                        @Param("awardedScore") BigDecimal awardedScore,
                        @Param("signedScore") BigDecimal signedScore,
                        @Param("evaluatedAt") LocalDateTime evaluatedAt,
                        @Param("expectedVersion") long expectedVersion,
                        @Param("updatedAt") LocalDateTime updatedAt);

    /** 本轮已确定得分与待评价数量（自评后由数据库重新聚合，不做增量相加）。 */
    AggregateRow aggregate(@Param("sessionId") Long sessionId);

    /**
     * 客观题证据（keyset 分页，按 submitted_at, id 升序）。
     *
     * <p>不设「全库前 N 条」的截断：高频用户在一个知识点上刷得多，会把其它知识点的记录挤出窗口，
     * 甚至丢掉某道题「窗口前一条」的冷却边界。这里改成按时间游标翻页，
     * 服务层边读边算，内存只保留「每题每版本一条」的状态。</p>
     *
     * @param from    起点（30 天窗口再往前留 48 小时，用来提供「独立作答」的冷却边界）
     * @param now     截止时间，避免读到未来时间
     * @param afterAt 上一页最后一条的 submitted_at（第一页传 null）
     * @param afterId 上一页最后一条的 id（第一页传 0）
     */
    List<EvidenceRow> selectEvidencePage(@Param("userId") Long userId,
                                         @Param("bankId") Long bankId,
                                         @Param("from") LocalDateTime from,
                                         @Param("now") LocalDateTime now,
                                         @Param("afterAt") LocalDateTime afterAt,
                                         @Param("afterId") long afterId,
                                         @Param("limit") int limit);

    /** 每道题最近一次真实作答（lifetime），用于 UNSEEN 判定与 DUE_REVIEW 信号。 */
    List<LatestAttemptRow> selectLatestAttempts(@Param("userId") Long userId,
                                                @Param("bankId") Long bankId);

    List<SubjectiveStatRow> selectSubjectiveStats(@Param("userId") Long userId,
                                                  @Param("bankId") Long bankId);
}
