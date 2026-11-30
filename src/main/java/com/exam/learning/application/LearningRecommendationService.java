package com.exam.learning.application;

import com.exam.learning.domain.KnowledgeMasteryPolicy;
import com.exam.learning.domain.KnowledgeMasteryPolicy.Evidence;
import com.exam.learning.domain.PracticeRecommendationPolicy;
import com.exam.learning.domain.PracticeRecommendationPolicy.Bucket;
import com.exam.learning.domain.PracticeRecommendationPolicy.Candidate;
import com.exam.learning.domain.PracticeRecommendationPolicy.Plan;
import com.exam.learning.domain.PracticeRecommendationPolicy.Scope;
import com.exam.learning.domain.PracticeRecommendationPolicy.SelfLevel;
import com.exam.learning.persistence.LearningCatalogMapper;
import com.exam.learning.persistence.LearningKnowledgePreferenceMapper;
import com.exam.learning.persistence.LearningSessionItemMapper;
import com.exam.learning.persistence.entity.LearningKnowledgePreference;
import com.exam.learning.persistence.row.LatestAttemptRow;
import com.exam.learning.persistence.row.QuestionRow;
import com.exam.learning.support.LearningSnapshot;
import com.exam.learning.support.LearningTime;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 推荐候选聚合：把「题库题目 + 本人历史 + 自评 + 近期表现」拼成 policy 的输入。
 *
 * <p>规则本身在 {@link PracticeRecommendationPolicy}，本类<b>不做任何配额或冷却判断</b>，
 * 只负责把信号查全、查对：</p>
 * <ul>
 *   <li>{@code lastAttemptAt} 用 lifetime 最近一次真实作答（30 天没练 ≠ 从未练过）；</li>
 *   <li>{@code needsReview} 看最近一次作答的结果与信心；</li>
 *   <li>{@code measuredWeak} 用该知识点的近期表现等级（WEAK 才为真）；</li>
 *   <li>{@code selfLevel} 来自用户自评，系统表现不会覆盖它。</li>
 * </ul>
 *
 * <p>四个查询（题目骨架 / 最近作答 / 自评 / 证据）而不是逐题查询，
 * 避免一次「推荐 10 道题」变成几百次数据库往返。</p>
 */
@Service
public class LearningRecommendationService {

    private final LearningCatalogMapper catalogMapper;
    private final LearningSessionItemMapper itemMapper;
    private final LearningKnowledgePreferenceMapper preferenceMapper;
    private final LearningMasteryService masteryService;
    private final PracticeRecommendationPolicy policy = new PracticeRecommendationPolicy();

    public LearningRecommendationService(LearningCatalogMapper catalogMapper,
                                         LearningSessionItemMapper itemMapper,
                                         LearningKnowledgePreferenceMapper preferenceMapper,
                                         LearningMasteryService masteryService) {
        this.catalogMapper = catalogMapper;
        this.itemMapper = itemMapper;
        this.preferenceMapper = preferenceMapper;
        this.masteryService = masteryService;
    }

    public Plan plan(Scope scope, List<Candidate> candidates, int count, long seed, LocalDateTime now) {
        return policy.plan(scope, candidates, count, seed, LearningTime.toInstant(now));
    }

    /** 组装候选。返回的每道题唯一（policy 遇到重复 questionId 会直接抛异常）。 */
    public List<Candidate> candidates(Long userId, Long bankId, LocalDateTime now) {
        List<QuestionRow> questions = catalogMapper.selectEnabledQuestions(bankId);
        if (questions == null || questions.isEmpty()) {
            return List.of();
        }
        Map<Long, LatestAttemptRow> latest = new HashMap<>();
        for (LatestAttemptRow row : nullSafe(itemMapper.selectLatestAttempts(userId, bankId))) {
            latest.put(row.getQuestionId(), row);
        }
        Map<String, SelfLevel> selfLevels = new HashMap<>();
        for (LearningKnowledgePreference preference : nullSafe(preferenceMapper.selectByBank(userId, bankId))) {
            selfLevels.put(LearningMasteryService.key(preference.getCategory()),
                    parseSelfLevel(preference.getSelfLevel()));
        }
        LearningMasteryService.Snapshot snapshot = masteryService.snapshot(userId, bankId, now);
        Map<String, KnowledgeMasteryPolicy.Summary> summaries = snapshot.byCategory();

        List<Candidate> candidates = new ArrayList<>(questions.size());
        for (QuestionRow question : questions) {
            if (question.getId() == null || question.getBankId() == null) {
                continue;
            }
            String category = blankToNull(question.getCategory());
            int type = LearningSnapshot.normalizeType(question.getType());
            LatestAttemptRow attempt = latest.get(question.getId());
            KnowledgeMasteryPolicy.Summary summary = summaries.get(LearningMasteryService.key(category));
            boolean measuredWeak = summary != null && summary.level() == KnowledgeMasteryPolicy.Level.WEAK;
            candidates.add(new Candidate(
                    question.getId(),
                    question.getBankId(),
                    category,
                    type,
                    LearningSnapshot.normalizeDifficulty(question.getDifficulty()),
                    true,
                    selfLevels.getOrDefault(LearningMasteryService.key(category), SelfLevel.UNSET),
                    measuredWeak,
                    needsReview(type, attempt, snapshot.latestIndependentByQuestion().get(question.getId())),
                    // lifetime 最近一次作答：只用于 48 小时冷却与 UNSEEN 判定
                    attempt == null ? null : LearningTime.toInstant(attempt.getSubmittedAt())));
        }
        return candidates;
    }

    /**
     * 是否「该复习了」。
     *
     * <p>客观题看<b>最近一次独立表现</b>，而不是最近一次作答：同一道题错完马上重做一次
     * （还记着答案）就做对了，最近一次作答是 CORRECT，但独立表现仍是那次 WRONG ——
     * 用最近一次作答会把错题信号永久抹掉，48 小时冷却只是推迟出题，不会把它还回来。</p>
     *
     * <p>主观题没有「独立表现」的概念（不进客观证据），仍按最近一次自评是否拿到满分判断。</p>
     */
    private boolean needsReview(int type, LatestAttemptRow attempt, Evidence independent) {
        if (type >= 3) {
            if (attempt == null || attempt.getVerdict() == null || "PENDING".equals(attempt.getVerdict())) {
                return false;
            }
            BigDecimal full = attempt.getFullScore();
            BigDecimal awarded = attempt.getAwardedScore();
            return full != null && awarded != null && awarded.compareTo(full) < 0;
        }
        if (independent == null) {
            return false;
        }
        return switch (independent.outcome()) {
            case WRONG, UNANSWERED -> true;
            // 答对了但自己标了「蒙的 / 没把握」：分数照给，复习优先级提上来
            case CORRECT -> independent.confidence() != KnowledgeMasteryPolicy.Confidence.NORMAL;
        };
    }

    private static SelfLevel parseSelfLevel(String raw) {
        if (raw == null) {
            return SelfLevel.UNSET;
        }
        try {
            return SelfLevel.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return SelfLevel.UNSET;
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }

    /** 推荐原因短码，直接落库到 {@code recommendation_reason}。 */
    public static String reasonOf(Bucket bucket) {
        return bucket == null ? "OTHER" : bucket.name();
    }
}
