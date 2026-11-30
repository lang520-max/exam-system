package com.exam.learning.application;

import com.exam.learning.domain.PracticeScorePolicy;
import com.exam.learning.support.LearningSnapshot;
import com.exam.common.constant.QuestionType;
import com.exam.service.GradingEngine;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把「一道题 + 一个答案」判成 verdict 与分数。
 *
 * <p>FREE 的逐题提交与 SIMULATION 的交卷判分共用这一段逻辑 —— 两处各写一遍，
 * 迟早出现「练习里空题算 0 分、模拟里空题算待评价」这类不一致。</p>
 *
 * <p>判分只读快照：{@code fullScore} 来自会话创建时冻结的分值，不信任浏览器传来的分值，
 * 也不在判分时回查题库 —— 源题改过分或下架，历史会话的判分不能跟着变。</p>
 */
@Service
public class LearningItemGrader {

    private final LearningScoreService scoreService;

    public LearningItemGrader(LearningScoreService scoreService) {
        this.scoreService = scoreService;
    }

    /** 判分结果：verdict + 两个分数（PENDING 时分数为 null）。 */
    public record Result(PracticeScorePolicy.Verdict verdict, BigDecimal awardedScore, BigDecimal signedScore) {

        public boolean pending() {
            return verdict == PracticeScorePolicy.Verdict.PENDING;
        }

        public String gradingSource() {
            return switch (verdict) {
                case PENDING -> null;
                case PARTIAL -> "SELF";
                default -> "AUTO";
            };
        }
    }

    /**
     * 判一道题。
     *
     * @param mode       FREE / SIMULATION（决定是否扣分）
     * @param ratio      扣分比例（FREE 恒为 0）
     * @param snapshot   会话快照
     * @param answer     学生答案，可能为 null
     */
    public Result grade(PracticeScorePolicy.Mode mode, BigDecimal ratio,
                        LearningSnapshot snapshot, String answer) {
        PracticeScorePolicy.Verdict verdict = verdictOf(snapshot, answer);
        PracticeScorePolicy.ItemScore itemScore =
                scoreService.score(mode, ratio, snapshot.fullScore(), verdict, null);
        BigDecimal awarded = switch (verdict) {
            case PENDING -> null;
            case CORRECT -> snapshot.fullScore();
            case WRONG, UNANSWERED -> new BigDecimal("0.00");
            case PARTIAL -> itemScore.value();
        };
        return new Result(verdict, awarded, itemScore.value());
    }

    /**
     * 判定 verdict。
     *
     * <p>主观题（填空/简答）非空一律 PENDING：没有可靠自动判据，硬给 0 分
     * 会把「没评价」装成「答错」。空答案对任何题型都是 UNANSWERED（0 分），
     * 因为「什么都没写」是确定的事实，不需要评分。</p>
     */
    public PracticeScorePolicy.Verdict verdictOf(LearningSnapshot snapshot, String answer) {
        if (answer == null || answer.isBlank()) {
            return PracticeScorePolicy.Verdict.UNANSWERED;
        }
        if (!QuestionType.isObjective(snapshot.type())) {
            return PracticeScorePolicy.Verdict.PENDING;
        }
        String expected = GradingEngine.normalize(snapshot.type(), snapshot.answer());
        String actual = GradingEngine.normalize(snapshot.type(), answer);
        return expected != null && expected.equals(actual)
                ? PracticeScorePolicy.Verdict.CORRECT
                : PracticeScorePolicy.Verdict.WRONG;
    }

    /** 主观题自评：0 → WRONG，满分 → CORRECT，中间 → PARTIAL。 */
    public Result selfGrade(PracticeScorePolicy.Mode mode, BigDecimal ratio,
                            LearningSnapshot snapshot, BigDecimal awarded) {
        PracticeScorePolicy.Verdict verdict;
        if (awarded.signum() == 0) {
            verdict = PracticeScorePolicy.Verdict.WRONG;
        } else if (awarded.compareTo(snapshot.fullScore()) == 0) {
            verdict = PracticeScorePolicy.Verdict.CORRECT;
        } else {
            verdict = PracticeScorePolicy.Verdict.PARTIAL;
        }
        PracticeScorePolicy.ItemScore itemScore = scoreService.score(mode, ratio, snapshot.fullScore(),
                verdict, verdict == PracticeScorePolicy.Verdict.PARTIAL ? awarded : null);
        BigDecimal awardedScore = verdict == PracticeScorePolicy.Verdict.WRONG
                ? new BigDecimal("0.00") : awarded;
        return new Result(verdict, awardedScore, itemScore.value());
    }

    /** 逐题提交的幂等指纹：同一 requestId 换了答案必须被识别出来。 */
    public String payloadHash(String answer, String confidence) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("answer", answer == null ? null : answer);
        payload.put("confidence", confidence == null ? null : confidence);
        return com.exam.learning.support.CanonicalJson.sha256(
                com.exam.learning.support.CanonicalJson.write(payload));
    }

    /** 便于在 DTO 里输出的两位小数字符串；null 透传（表示「未评价」）。 */
    public static String format(BigDecimal value) {
        return value == null ? null : value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }
}
