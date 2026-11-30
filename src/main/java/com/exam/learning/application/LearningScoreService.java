package com.exam.learning.application;

import com.exam.learning.config.LearningProperties;
import com.exam.learning.domain.PracticeScorePolicy;
import com.exam.learning.persistence.entity.LearningSessionItem;
import com.exam.learning.support.LearningErrors;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 计分口径的唯一入口。
 *
 * <p>所有算分都走 {@link PracticeScorePolicy}，本类只负责三件政策之外的事：
 * 输入规范化（字符串 → 定点小数）、把 item 行翻译成 policy 的入参、以及把「未评价」
 * 与「零分」区分开。</p>
 *
 * <p><b>为什么不在这里自己乘一遍</b>：正式考试有 {@code GradingEngine}，学习模块有
 * {@code PracticeScorePolicy}，两套规则各自成立；如果在服务层再写一遍
 * 「答错扣 50%」，一旦 policy 改了舍入方式，两处就会漂移，
 * 而计分漂移是用户最不能接受的一类 bug。</p>
 */
@Service
public class LearningScoreService {

    private static final BigDecimal ZERO = new BigDecimal("0.00");

    private final PracticeScorePolicy policy = new PracticeScorePolicy();
    private final LearningProperties properties;

    public LearningScoreService(LearningProperties properties) {
        this.properties = properties;
    }

    /**
     * 解析扣分比例。
     *
     * <p>FREE 只允许 0：自由练题「答错不扣分」，这是产品定义，不是默认值，
     * 所以传 0.5 直接 400，而不是悄悄改成 0 —— 悄悄改会让人以为扣分生效了。</p>
     */
    public BigDecimal parsePenaltyRatio(String raw, String mode) {
        boolean free = "FREE".equals(mode);
        BigDecimal ratio;
        if (raw == null || raw.isBlank()) {
            ratio = free ? ZERO : properties.getDefaultPenaltyRatio();
        } else {
            try {
                ratio = new BigDecimal(raw.trim());
            } catch (NumberFormatException e) {
                throw LearningErrors.badRequest("VALIDATION", "penaltyRatio 必须是 0～1 的小数");
            }
            if (ratio.scale() > 4) {
                throw LearningErrors.badRequest("VALIDATION", "penaltyRatio 最多 4 位小数");
            }
        }
        if (ratio.compareTo(BigDecimal.ZERO) < 0 || ratio.compareTo(BigDecimal.ONE) > 0) {
            throw LearningErrors.badRequest("VALIDATION", "penaltyRatio 必须在 0 与 1 之间");
        }
        if (free && ratio.signum() != 0) {
            throw LearningErrors.badRequest("VALIDATION", "自由练题不允许设置扣分比例");
        }
        return ratio.setScale(4, RoundingMode.UNNECESSARY);
    }

    /** 自评分：0～满分，最多两位小数。越界或精度不符直接 400，不静默取整。 */
    public BigDecimal parseAwardedScore(String raw, BigDecimal fullScore) {
        if (raw == null || raw.isBlank()) {
            throw LearningErrors.badRequest("VALIDATION", "awardedScore 不能为空");
        }
        BigDecimal value;
        try {
            value = new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            throw LearningErrors.badRequest("VALIDATION", "awardedScore 必须是数字");
        }
        if (value.scale() > 2) {
            throw LearningErrors.badRequest("VALIDATION", "awardedScore 最多两位小数");
        }
        if (value.signum() < 0 || value.compareTo(fullScore) > 0) {
            throw LearningErrors.badRequest("VALIDATION", "awardedScore 必须在 0 与本题满分之间");
        }
        return value.setScale(2, RoundingMode.UNNECESSARY);
    }

    /** 满分校验：正数且不超过 10000（V1 约定）。 */
    public BigDecimal validateFullScore(BigDecimal fullScore) {
        if (fullScore == null || fullScore.signum() <= 0) {
            return null;
        }
        if (fullScore.compareTo(properties.getMaxQuestionScore()) > 0) {
            return null;
        }
        return fullScore.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 判一道客观题。
     *
     * <p>比较用 {@code GradingEngine.normalize}（由调用方传入规范化后的结果），
     * 保证「练习里算对、考试里算错」这种最无法解释的不一致不会出现。</p>
     */
    public PracticeScorePolicy.ItemScore score(PracticeScorePolicy.Mode mode, BigDecimal ratio,
                                                BigDecimal fullScore, PracticeScorePolicy.Verdict verdict,
                                                BigDecimal awarded) {
        return policy.score(mode, ratio, fullScore, verdict, awarded);
    }

    /**
     * 汇总会话分数。
     *
     * <p>口径：<b>未提交</b>的题不计入、也不算待评价（自由练题没做就是没做，不制造证据）；
     * <b>PENDING</b> 的题计入待评价数量且不贡献分数；其余按 signedScore 累加，允许为负。</p>
     */
    public PracticeScorePolicy.Total total(List<LearningSessionItem> items) {
        List<PracticeScorePolicy.ItemScore> scores = new ArrayList<>(items.size());
        for (LearningSessionItem item : items) {
            if (item.getVerdict() == null) {
                continue;
            }
            if ("PENDING".equals(item.getVerdict()) || item.getSignedScore() == null) {
                scores.add(new PracticeScorePolicy.ItemScore(null, false));
            } else {
                scores.add(new PracticeScorePolicy.ItemScore(item.getSignedScore(), true));
            }
        }
        return policy.total(scores);
    }
}
