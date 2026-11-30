package com.exam.learning.application;

import com.exam.learning.config.LearningProperties;
import com.exam.learning.dto.request.CreateSessionRequest;
import com.exam.learning.support.CanonicalJson;
import com.exam.learning.support.LearningErrors;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 把外部请求规范成 {@link LearningCreateCommand}。
 *
 * <p>三件事必须在这里做完，不能留给下游：</p>
 * <ol>
 *   <li><b>校验</b>：模式与策略的组合、题量范围、时长范围、比例精度，越界一律 400；</li>
 *   <li><b>补默认值</b>：缺省的 count / penaltyRatio / durationSeconds 先落成确定值，
 *       否则同一意图的两次请求会算出不同的请求哈希；</li>
 *   <li><b>算请求哈希</b>：排除 requestId，包含 mode/source/strategy/count/ratio/duration。</li>
 * </ol>
 *
 * <p>随机种子在服务端生成并写进 filter_json：推荐结果是「同样候选 + 同样时间 + 同样种子」
 * 才可复现，前端不该也不能指定种子（否则可以反复换种子刷出想要的题）。</p>
 */
@Component
public class LearningCreateNormalizer {

    private final LearningProperties properties;
    private final LearningScoreService scoreService;

    public LearningCreateNormalizer(LearningProperties properties, LearningScoreService scoreService) {
        this.properties = properties;
        this.scoreService = scoreService;
    }

    public LearningCreateCommand normalize(CreateSessionRequest request) {
        if (request == null) {
            throw LearningErrors.badRequest("VALIDATION", "请求体不能为空");
        }
        String requestId = requireRequestId(request.getRequestId());
        String mode = upper(request.getMode());
        if (!"FREE".equals(mode) && !"SIMULATION".equals(mode)) {
            throw LearningErrors.badRequest("VALIDATION", "mode 只能是 FREE 或 SIMULATION");
        }
        String strategy = upper(request.getStrategy());
        if (strategy == null) {
            throw LearningErrors.badRequest("VALIDATION", "strategy 不能为空");
        }
        CreateSessionRequest.Source source = request.getSource();
        if (source == null) {
            throw LearningErrors.badRequest("VALIDATION", "source 不能为空");
        }
        String kind = upper(source.getKind());
        if (!"BANK".equals(kind) && !"PAPER".equals(kind)) {
            throw LearningErrors.badRequest("VALIDATION", "source.kind 只能是 BANK 或 PAPER");
        }

        Long bankId = null;
        Long examId = null;
        String category = null;
        Integer type = null;
        Integer difficulty = null;
        int count;

        if ("BANK".equals(kind)) {
            if (!"RANDOM".equals(strategy) && !"RECOMMENDED".equals(strategy) && !"DAILY".equals(strategy)) {
                throw LearningErrors.badRequest("VALIDATION", "题库练习的 strategy 只能是 RANDOM、RECOMMENDED 或 DAILY");
            }
            if ("DAILY".equals(strategy) && !"FREE".equals(mode)) {
                throw LearningErrors.badRequest("VALIDATION", "今日任务只支持 FREE 模式");
            }
            bankId = source.getBankId();
            if (bankId == null || bankId <= 0) {
                throw LearningErrors.badRequest("VALIDATION", "bankId 必须为正整数");
            }
            category = blankToNull(source.getCategory());
            type = source.getType();
            if (type != null && (type < 0 || type > 4)) {
                throw LearningErrors.badRequest("VALIDATION", "type 必须在 0～4 之间");
            }
            difficulty = source.getDifficulty();
            if (difficulty != null && (difficulty < 1 || difficulty > 3)) {
                throw LearningErrors.badRequest("VALIDATION", "difficulty 必须在 1～3 之间");
            }
            count = request.getCount() == null ? 10 : request.getCount();
            if (count < 1 || count > properties.getMaxRandomCount()) {
                throw LearningErrors.badRequest("VALIDATION",
                        "count 必须在 1～" + properties.getMaxRandomCount() + " 之间");
            }
        } else {
            // 完整卷：只支持模拟练习，题量由原卷决定
            if (!"PAPER".equals(strategy)) {
                throw LearningErrors.badRequest("VALIDATION", "完整卷练习的 strategy 必须是 PAPER");
            }
            if (!"SIMULATION".equals(mode)) {
                throw LearningErrors.badRequest("VALIDATION", "完整卷练习只支持 SIMULATION 模式");
            }
            examId = source.getExamId();
            if (examId == null || examId <= 0) {
                throw LearningErrors.badRequest("VALIDATION", "examId 必须为正整数");
            }
            count = 0; // 由服务端按原卷题目数决定
        }

        BigDecimal ratio = scoreService.parsePenaltyRatio(request.getPenaltyRatio(), mode);
        Integer duration = normalizeDuration(mode, request.getDurationSeconds());

        // 规范化后的「意图」——requestId 不在其中：它是幂等键，不是内容。
        Map<String, Object> sourceMap = CanonicalJson.object();
        sourceMap.put("kind", kind);
        sourceMap.put("bankId", bankId);
        sourceMap.put("examId", examId);
        sourceMap.put("category", category);
        sourceMap.put("type", type);
        sourceMap.put("difficulty", difficulty);

        Map<String, Object> payload = CanonicalJson.object();
        payload.put("mode", mode);
        payload.put("strategy", strategy);
        payload.put("source", sourceMap);
        payload.put("count", count);
        payload.put("penaltyRatio", ratio.toPlainString());
        payload.put("durationSeconds", duration);
        String payloadHash = CanonicalJson.sha256(CanonicalJson.write(payload));

        long seed = ThreadLocalRandom.current().nextLong();
        Map<String, Object> filter = CanonicalJson.object();
        filter.put("bankId", bankId);
        filter.put("examId", examId);
        filter.put("category", category);
        filter.put("type", type);
        filter.put("difficulty", difficulty);
        filter.put("strategy", strategy);
        filter.put("seed", seed);

        return new LearningCreateCommand(requestId, mode, strategy, kind, bankId, examId,
                category, type, difficulty, count, ratio, duration,
                payloadHash, CanonicalJson.write(filter), seed);
    }

    private Integer normalizeDuration(String mode, Integer requested) {
        if ("FREE".equals(mode)) {
            if (requested != null) {
                throw LearningErrors.badRequest("VALIDATION", "自由练题不设时限，durationSeconds 必须为空");
            }
            return null;
        }
        int value = requested == null ? properties.getDefaultDurationSeconds() : requested;
        if (value < properties.getMinDurationSeconds() || value > properties.getMaxDurationSeconds()) {
            throw LearningErrors.badRequest("VALIDATION",
                    "durationSeconds 必须在 " + properties.getMinDurationSeconds()
                            + "～" + properties.getMaxDurationSeconds() + " 秒之间");
        }
        return value;
    }

    private String requireRequestId(String raw) {
        String value = raw == null ? null : raw.trim();
        if (value == null || value.isEmpty()) {
            throw LearningErrors.badRequest("VALIDATION", "requestId 不能为空");
        }
        if (value.length() > 36) {
            throw LearningErrors.badRequest("VALIDATION", "requestId 最长 36 个字符");
        }
        if (value.chars().anyMatch(Character::isWhitespace)) {
            throw LearningErrors.badRequest("VALIDATION", "requestId 不能包含空白字符");
        }
        return value;
    }

    private static String upper(String value) {
        String trimmed = value == null ? null : value.trim();
        return trimmed == null || trimmed.isEmpty() ? null : trimmed.toUpperCase(java.util.Locale.ROOT);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
