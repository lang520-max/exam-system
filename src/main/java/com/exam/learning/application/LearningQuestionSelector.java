package com.exam.learning.application;

import com.exam.auth.JwtUser;
import com.exam.entity.Exam;
import com.exam.entity.Question;
import com.exam.learning.config.LearningProperties;
import com.exam.learning.domain.PracticeRecommendationPolicy;
import com.exam.learning.support.LearningErrors;
import com.exam.mapper.QuestionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 选题：把「用户选的范围」变成一组确定的题目与分值。
 *
 * <p>三种策略的差别只在「候选怎么来」，之后的快照、满分、判分完全一致：</p>
 * <ul>
 *   <li>RANDOM：按题库/知识点/题型/难度随机，<b>不套推荐冷却</b> —— 用户主动要重练就该给；</li>
 *   <li>RECOMMENDED：候选交给 policy 分配配额，原因（到期复习/薄弱/未练）落库；</li>
 *   <li>PAPER：按原卷快照顺序与卷面分，只允许模拟练习。</li>
 * </ul>
 *
 * <p>任何一道题的分值不合法（≤0 或超过 10000）都会被跳过而不是修正：
 * 用 1 分兜底会让「卷面 100 分」变成「卷面 30 分」，学生看到的总分对不上试卷。</p>
 */
@Slf4j
@Service
public class LearningQuestionSelector {

    /** 一道被选中的题：实体 + 本轮的满分 + 推荐原因。 */
    public record Selected(Question question, BigDecimal fullScore, String reason) {
    }

    /**
     * 一次选题的结果。
     *
     * <p>{@code bankId} 单独返回，因为完整卷的题库归属来自试卷（exam.bank_id），
     * 而不是「第一道题的 bank_id」—— 后者在数据不一致时会静默把会话挂到错的题库上，
     * 之后的知识点统计和推荐范围都会跟着错。</p>
     */
    public record Selection(Long bankId, List<Selected> items, Integer requestedCount) {
        public Selection(Long bankId,List<Selected> items) { this(bankId,items,null); }
        public Selection {
            items = List.copyOf(items);
        }
    }

    private final QuestionMapper questionMapper;
    private final LearningExamAccess examAccess;
    private final LearningRecommendationService recommendationService;
    private final LearningScoreService scoreService;
    private final LearningProperties properties;
    private final LearningDailyService dailyService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public LearningQuestionSelector(QuestionMapper questionMapper,
                                    LearningExamAccess examAccess,
                                    LearningRecommendationService recommendationService,
                                    LearningScoreService scoreService,
                                    LearningProperties properties, LearningDailyService dailyService) {
        this.questionMapper = questionMapper;
        this.examAccess = examAccess;
        this.recommendationService = recommendationService;
        this.scoreService = scoreService;
        this.properties = properties;
        this.dailyService = dailyService;
    }

    public Selection select(JwtUser user, LearningCreateCommand command, LocalDateTime now) {
        return command.paper() ? paper(user, command) : bank(user, command, now);
    }

    private Selection bank(JwtUser user, LearningCreateCommand command, LocalDateTime now) {
        if ("DAILY".equals(command.strategy())) {
            var plan=dailyService.plan(user.getId(),command,command.seed());
            if (plan.view().goalReached()) throw LearningErrors.conflict("DAILY_GOAL_REACHED", "今日范围内的作答目标已完成，可以复盘或主动随机练习");
            return new Selection(command.bankId(), plan.picks().stream()
                    .map(p -> new Selected(p.question(),p.score(),p.reason())).toList(),plan.view().remainingCount());
        }
        List<Selected> items = command.recommended()
                ? recommended(user, command, now)
                : random(command);
        return new Selection(command.bankId(), items);
    }

    /** 随机：只按用户筛选去重，不看历史、不设冷却。 */
    private List<Selected> random(LearningCreateCommand command) {
        List<Question> questions = questionMapper.selectRandomForPractice(
                command.bankId(), command.type(), command.difficulty(), command.category(), command.count());
        List<Selected> selected = new ArrayList<>();
        for (Question question : nullSafe(questions)) {
            BigDecimal fullScore = scoreService.validateFullScore(question.getScore());
            if (fullScore == null) {
                log.warn("跳过分值不合法的题目：questionId={}, score={}", question.getId(), question.getScore());
                continue;
            }
            selected.add(new Selected(question, fullScore, "RANDOM"));
        }
        return selected;
    }

    private List<Selected> recommended(JwtUser user, LearningCreateCommand command, LocalDateTime now) {
        PracticeRecommendationPolicy.Scope scope = new PracticeRecommendationPolicy.Scope(
                command.bankId(), command.category(), command.type(), command.difficulty());
        List<PracticeRecommendationPolicy.Candidate> candidates =
                recommendationService.candidates(user.getId(), command.bankId(), now);
        PracticeRecommendationPolicy.Plan plan = recommendationService.plan(
                scope, candidates, command.count(), command.seed(), now);
        if (plan.questions().isEmpty()) {
            return List.of();
        }
        Map<Long, PracticeRecommendationPolicy.Bucket> reasons = new LinkedHashMap<>();
        List<Long> ids = new ArrayList<>();
        for (PracticeRecommendationPolicy.Selected item : plan.questions()) {
            ids.add(item.questionId());
            reasons.put(item.questionId(), item.reason());
        }
        Map<Long, Question> loaded = new LinkedHashMap<>();
        for (Question question : nullSafe(questionMapper.selectBatchIds(ids))) {
            loaded.put(question.getId(), question);
        }
        List<Selected> selected = new ArrayList<>();
        for (Long id : ids) {
            Question question = loaded.get(id);
            if (question == null || questionMapper.countRestrictions(id) > 0) {
                continue;
            }
            BigDecimal fullScore = scoreService.validateFullScore(question.getScore());
            if (fullScore == null) {
                log.warn("跳过分值不合法的题目：questionId={}, score={}", question.getId(), question.getScore());
                continue;
            }
            selected.add(new Selected(question, fullScore,
                    LearningRecommendationService.reasonOf(reasons.get(id))));
        }
        return selected;
    }

    /**
     * 完整卷：按原卷快照的题目顺序与卷面分值，<b>全量校验，任何一处不合格就 409</b>。
     *
     * <p>这里刻意不做「跳过坏题继续建」：一张 20 题的卷子少 3 道，学生看到的是一份
     * 更短的卷子，却仍然被告知「不缺题」—— 分数、时间、复盘全部对不上原卷，
     * 而这种偏差在界面上完全看不出来。宁可创建失败并说清哪一题有问题。</p>
     *
     * <p>校验项：题目 ID 非法/重复、题目不存在、不属于本卷题库、已停用、卷面分值缺失或越界、
     * 题量超过上限。卷面分用 {@link JsonNode#decimalValue()} 精确读取，不经过 double。</p>
     */
    private Selection paper(JwtUser user, LearningCreateCommand command) {
        Exam exam = examAccess.requireReadableExam(user, command.examId());
        List<JsonNode> snapshot = parseExamSnapshot(exam.getQuestionSnapshot());
        if (snapshot.isEmpty()) {
            throw LearningErrors.conflict("POOL_EMPTY", "该试卷没有可练习的题目");
        }
        if (snapshot.size() > properties.getMaxPaperCount()) {
            throw LearningErrors.conflict("PAPER_INVALID",
                    "试卷题量超过上限 " + properties.getMaxPaperCount() + " 题");
        }
        Set<Long> seen = new HashSet<>();
        List<Selected> selected = new ArrayList<>();
        for (int index = 0; index < snapshot.size(); index++) {
            int no = index + 1;
            JsonNode node = snapshot.get(index);
            if (node == null || !node.isObject()) {
                throw invalidPaper(no, "题目快照格式错误");
            }
            JsonNode idNode = node.get("questionId");
            if (idNode == null || !idNode.canConvertToLong() || idNode.asLong() <= 0) {
                throw invalidPaper(no, "题目 ID 非法");
            }
            long questionId = idNode.asLong();
            if (!seen.add(questionId)) {
                throw invalidPaper(no, "题目重复（questionId=" + questionId + "）");
            }
            JsonNode scoreNode = node.get("score");
            if (scoreNode == null || !scoreNode.isNumber()) {
                throw invalidPaper(no, "缺少合法的卷面分值");
            }
            BigDecimal paperScore = scoreNode.decimalValue();
            if (paperScore.scale() > 2) {
                throw invalidPaper(no, "卷面分值最多两位小数");
            }
            BigDecimal fullScore = scoreService.validateFullScore(paperScore);
            if (fullScore == null) {
                throw invalidPaper(no, "卷面分值必须在 0 与 "
                        + properties.getMaxQuestionScore().toPlainString() + " 之间");
            }
            Question question = questionMapper.selectById(questionId);
            if (question == null) {
                throw invalidPaper(no, "题目已不存在（questionId=" + questionId + "）");
            }
            if (!Objects.equals(question.getBankId(), exam.getBankId())) {
                throw invalidPaper(no, "题目不属于本卷题库");
            }
            if (question.getStatus() == null || question.getStatus() != 1 || questionMapper.countRestrictions(questionId) > 0) {
                throw invalidPaper(no, "题目已停用");
            }
            selected.add(new Selected(question, fullScore, "PAPER"));
        }
        // 题库归属以试卷为准：会话挂在试卷所属题库上，知识点统计才与「这份卷考什么」一致
        return new Selection(exam.getBankId(), selected);
    }

    private static com.exam.common.exception.BusinessException invalidPaper(int position, String reason) {
        return LearningErrors.conflict("PAPER_INVALID", "试卷第 " + position + " 题无法使用：" + reason);
    }

    private List<JsonNode> parseExamSnapshot(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = objectMapper.readTree(raw);
            if (!node.isArray()) {
                return List.of();
            }
            List<JsonNode> list = new ArrayList<>();
            node.forEach(list::add);
            return list;
        } catch (Exception e) {
            log.warn("试卷快照解析失败：{}", e.getMessage());
            return List.of();
        }
    }


    private static <T> List<T> nullSafe(List<T> list) {
        return list == null ? List.of() : list;
    }
}
