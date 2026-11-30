package com.exam.learning.support;

import com.exam.common.constant.QuestionType;
import com.exam.entity.Question;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 题目快照：会话一旦创建，题面、选项、答案、解析、满分就与源题解耦。
 *
 * <p>架构文档 §2 的两条硬约束：</p>
 * <ul>
 *   <li>{@code snapshot_hash} = 完整快照规范 JSON 的 SHA-256（含 bankId/subject/category/分值）；</li>
 *   <li>{@code question_version_hash} 只哈希 type/content/options/answer/analysis，
 *       排除分值、知识点、时间等元数据 —— 所以「只调分值」不会让同一版本的题目变成两个版本，
 *       48 小时冷却与「每题每版本保留最近独立表现」的判定才不会被一次改分打乱。</li>
 * </ul>
 *
 * <p>两种哈希不可混用：前者回答「这一轮拿到的题是不是同一份」，后者回答「题目内容是否变过」。</p>
 */
public record LearningSnapshot(
        long questionId,
        long bankId,
        String subject,
        String category,
        int type,
        int difficulty,
        String content,
        List<Option> options,
        String answer,
        String analysis,
        BigDecimal fullScore,
        String snapshotJson,
        String snapshotHash,
        String questionVersionHash) {

    /** 选项：标签 + 内容。序列化时按标签排序。 */
    public record Option(String label, String content) {
    }

    private static final ObjectMapper READER = new ObjectMapper();

    /**
     * 从源题生成快照。
     *
     * @param subject   题库的科目（bank.subject），不是题目的
     * @param fullScore 本题在该会话中的满分：题库分或原卷分值，由服务端决定
     */
    public static LearningSnapshot from(Question question, String subject, BigDecimal fullScore) {
        int type = normalizeType(question.getType());
        List<Option> options = parseOptions(question.getOptions());
        BigDecimal score = fullScore.setScale(2, RoundingMode.UNNECESSARY);

        Map<String, Object> full = CanonicalJson.object();
        full.put("bankId", question.getBankId());
        full.put("subject", subject);
        full.put("category", blankToNull(question.getCategory()));
        full.put("questionId", question.getId());
        full.put("type", type);
        full.put("difficulty", normalizeDifficulty(question.getDifficulty()));
        full.put("content", nullToEmpty(question.getContent()));
        full.put("options", optionMaps(options));
        full.put("answer", nullToEmpty(question.getAnswer()));
        full.put("analysis", question.getAnalysis());
        full.put("fullScore", score.toPlainString());

        // 版本哈希只含题目内容，分值/知识点/科目都排除（改分值不算新版本）。
        Map<String, Object> version = CanonicalJson.object();
        version.put("type", type);
        version.put("content", nullToEmpty(question.getContent()));
        version.put("options", optionMaps(options));
        version.put("answer", nullToEmpty(question.getAnswer()));
        version.put("analysis", question.getAnalysis());

        String snapshotJson = CanonicalJson.write(full);
        String versionJson = CanonicalJson.write(version);
        return new LearningSnapshot(
                question.getId(),
                question.getBankId(),
                subject,
                blankToNull(question.getCategory()),
                type,
                normalizeDifficulty(question.getDifficulty()),
                nullToEmpty(question.getContent()),
                options,
                nullToEmpty(question.getAnswer()),
                question.getAnalysis(),
                score,
                snapshotJson,
                CanonicalJson.sha256(snapshotJson),
                CanonicalJson.sha256(versionJson));
    }

    /** 读回库里的快照。历史判分只依赖它，不再回查题库。 */
    public static LearningSnapshot parse(String snapshotJson) {
        try {
            JsonNode node = READER.readTree(snapshotJson);
            List<Option> options = new ArrayList<>();
            JsonNode optionNode = node.get("options");
            if (optionNode != null && optionNode.isArray()) {
                for (JsonNode item : optionNode) {
                    options.add(new Option(text(item, "label"), text(item, "content")));
                }
            }
            JsonNode score = node.get("fullScore");
            return new LearningSnapshot(
                    node.path("questionId").asLong(),
                    node.path("bankId").asLong(),
                    text(node, "subject"),
                    text(node, "category"),
                    node.path("type").asInt(),
                    node.path("difficulty").asInt(2),
                    text(node, "content"),
                    options.isEmpty() ? null : List.copyOf(options),
                    text(node, "answer"),
                    text(node, "analysis"),
                    score == null || score.isNull() ? null : new BigDecimal(score.asText()),
                    snapshotJson,
                    null,
                    null);
        } catch (Exception e) {
            throw new IllegalStateException("快照解析失败", e);
        }
    }

    public boolean objective() {
        return QuestionType.isObjective(type);
    }

    /** 选项 JSON 数组 → 列表；解析失败按「无选项」处理，不让一道脏数据卡住整轮练习。 */
    public static List<Option> parseOptions(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            JsonNode node = READER.readTree(raw);
            if (!node.isArray()) {
                return List.of();
            }
            List<Option> options = new ArrayList<>();
            for (JsonNode item : node) {
                String label = text(item, "label");
                String content = text(item, "content");
                if (label == null && content == null) {
                    continue;
                }
                options.add(new Option(label == null ? "" : label, content == null ? "" : content));
            }
            // 按标签排序：题库里 A/B/C/D 的顺序不总是稳定，哈希必须与顺序无关。
            options.sort(Comparator.comparing(Option::label));
            return List.copyOf(options);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static List<Map<String, Object>> optionMaps(List<Option> options) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Option option : options) {
            Map<String, Object> map = CanonicalJson.object();
            map.put("label", option.label());
            map.put("content", option.content());
            list.add(map);
        }
        return list;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** 题型越界按单选处理：domain policy 与数据库 CHECK 都只接受 0..4。 */
    public static int normalizeType(Integer type) {
        return type == null || type < 0 || type > 4 ? QuestionType.SINGLE : type;
    }

    /** 难度越界按「中等」处理，与 question 表默认值一致。 */
    public static int normalizeDifficulty(Integer difficulty) {
        return difficulty == null || difficulty < 1 || difficulty > 3 ? 2 : difficulty;
    }
}
