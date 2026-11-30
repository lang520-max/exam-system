package com.exam.learning.application;

import com.exam.learning.domain.KnowledgeMasteryPolicy;
import com.exam.learning.domain.KnowledgeMasteryPolicy.Evidence;
import com.exam.learning.domain.KnowledgeMasteryPolicy.QuestionKey;
import com.exam.learning.domain.KnowledgeMasteryPolicy.Summary;
import com.exam.learning.persistence.LearningSessionItemMapper;
import com.exam.learning.persistence.row.EvidenceRow;
import com.exam.learning.support.LearningTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 知识点「近期表现」与「复习信号」的唯一数据来源。
 *
 * <p>只做三件事：分页读证据、按 (题目, 版本) 归并出独立表现、按知识点调用 policy 汇总。
 * 所有阈值、权重、间隔都在 {@link KnowledgeMasteryPolicy} 里，这里不做二次判断 ——
 * 否则「60% / 85%」会在两个地方各有一份，改一个忘一个。</p>
 *
 * <p><b>为什么分页而不是一次查完</b>：一次查全量在重度用户上可能上万行；
 * 一次只查「最近 N 条」又会因为某个知识点刷得多而挤掉别的知识点、丢掉冷却边界。
 * 这里用 (submitted_at, id) 游标翻页，边读边归并：内存里只保留「每题每版本一条」，
 * 既不会漏，也不会爆。</p>
 */
@Slf4j
@Service
public class LearningMasteryService {

    /** 每页读取的证据行数；只是 IO 批大小，不是「最多看多少条」。 */
    private static final int PAGE_SIZE = 500;

    /** 安全阀：正常用户到不了（50 万条提交），只用于防止异常数据把接口拖死。 */


    private final LearningSessionItemMapper itemMapper;
    private final KnowledgeMasteryPolicy policy = new KnowledgeMasteryPolicy();

    public LearningMasteryService(LearningSessionItemMapper itemMapper) {
        this.itemMapper = itemMapper;
    }

    /**
     * 一次装载的结果。
     *
     * @param byCategory                  知识点（未分类用空串）→ 近期表现汇总
     * @param latestIndependentByQuestion 题目 → 最近一次<b>独立</b>客观题表现（复习信号来源）
     */
    public record Snapshot(Map<String, Summary> byCategory,
                           Map<Long, Evidence> latestIndependentByQuestion) {
    }

    public static String key(String category) {
        return category == null ? "" : category;
    }

    public static Summary emptySummary() {
        return new Summary(0, 0, 0, null, null, KnowledgeMasteryPolicy.Level.INSUFFICIENT);
    }

    /** 某题库下全部知识点 + 每道题最近独立表现。 */
    public Snapshot snapshot(Long userId, Long bankId, LocalDateTime now) {
        LocalDateTime windowStart = now.minus(KnowledgeMasteryPolicy.WINDOW);
        // 多读 48 小时：窗口起点之前的那一条记录是「独立作答」的冷却边界
        LocalDateTime from = windowStart.minus(KnowledgeMasteryPolicy.INDEPENDENT_GAP);

        Map<QuestionKey, AttemptState> states = new LinkedHashMap<>();
        LocalDateTime afterAt = null;
        long afterId = 0L;
        while (true) {
            List<EvidenceRow> page = itemMapper.selectEvidencePage(
                    userId, bankId, from, now, afterAt, afterId, PAGE_SIZE);
            if (page == null || page.isEmpty()) {
                break;
            }
            for (EvidenceRow row : page) {
                accumulate(states, row, windowStart);
            }
            EvidenceRow last = page.get(page.size() - 1);
            afterAt = last.getSubmittedAt();
            afterId = last.getItemId() == null ? 0L : last.getItemId();
            if (page.size() < PAGE_SIZE) {
                break;
            }
        }

        Map<String, List<Evidence>> byCategory = new LinkedHashMap<>();
        Map<Long, Evidence> byQuestion = new HashMap<>();
        for (Map.Entry<QuestionKey, AttemptState> entry : states.entrySet()) {
            Evidence independent = entry.getValue().independent;
            if (independent == null) {
                continue;
            }
            byCategory.computeIfAbsent(key(entry.getValue().category), k -> new ArrayList<>()).add(independent);
            Evidence existing = byQuestion.get(entry.getKey().id());
            if (existing == null || independent.submittedAt().isAfter(existing.submittedAt())) {
                byQuestion.put(entry.getKey().id(), independent);
            }
        }

        Map<String, Summary> summaries = new HashMap<>();
        for (Map.Entry<String, List<Evidence>> entry : byCategory.entrySet()) {
            summaries.put(entry.getKey(), policy.summarizeIndependent(entry.getValue()));
        }
        return new Snapshot(summaries, byQuestion);
    }

    public Map<String, Summary> summaries(Long userId, Long bankId, LocalDateTime now) {
        return snapshot(userId, bankId, now).byCategory();
    }

    /**
     * 归并一条证据：按时间升序推进「上一次作答」，只有距上一次 ≥48 小时且落在窗口内的才更新独立表现。
     *
     * <p>与 {@link KnowledgeMasteryPolicy#selectIndependent} 完全同构，只是换成了流式写法 ——
     * 分页读取时不可能把全部证据先攒成一个 List。</p>
     */
    private void accumulate(Map<QuestionKey, AttemptState> states, EvidenceRow row, LocalDateTime windowStart) {
        if (row.getVerdict() == null || row.getSubmittedAt() == null || row.getItemId() == null) {
            return;
        }
        QuestionKey key = new QuestionKey(row.getQuestionId(), row.getQuestionVersionHash());
        AttemptState state = states.computeIfAbsent(key, k -> new AttemptState());
        if (state.category == null) {
            state.category = row.getCategory();
        }
        boolean independent = KnowledgeMasteryPolicy.isIndependent(
                state.previousAt == null ? null : LearningTime.toInstant(state.previousAt),
                LearningTime.toInstant(row.getSubmittedAt()));
        if (independent && !row.getSubmittedAt().isBefore(windowStart)) {
            state.independent = toEvidence(row);
            state.category = row.getCategory();
        }
        state.previousAt = row.getSubmittedAt();
    }

    private Evidence toEvidence(EvidenceRow row) {
        KnowledgeMasteryPolicy.Outcome outcome = switch (row.getVerdict()) {
            case "CORRECT" -> KnowledgeMasteryPolicy.Outcome.CORRECT;
            case "WRONG" -> KnowledgeMasteryPolicy.Outcome.WRONG;
            default -> KnowledgeMasteryPolicy.Outcome.UNANSWERED;
        };
        KnowledgeMasteryPolicy.Confidence confidence;
        try {
            confidence = KnowledgeMasteryPolicy.Confidence.valueOf(
                    row.getConfidence() == null ? "NORMAL" : row.getConfidence());
        } catch (IllegalArgumentException e) {
            confidence = KnowledgeMasteryPolicy.Confidence.NORMAL;
        }
        return new Evidence(row.getItemId(), row.getQuestionId(), row.getQuestionVersionHash(),
                LearningTime.toInstant(row.getSubmittedAt()), outcome, confidence);
    }

    /** 单题的单版本状态：上一次作答时间 + 最近一次独立表现。 */
    private static final class AttemptState {
        private LocalDateTime previousAt;
        private Evidence independent;
        private String category;
    }
}
