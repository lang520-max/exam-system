package com.exam.learning.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * 规范 JSON 与摘要。
 *
 * <p>架构文档 §2 要求「JSON 对象键排序、UTF-8 编码、options 按标签排序，确定序列化规则后保持稳定」。
 * 做法是：所有对象先装进 {@link TreeMap}（键天然升序），再用固定配置的 ObjectMapper 输出，
 * 最后对 UTF-8 字节做 SHA-256。这样同一份题目无论 MySQL 返回的列顺序、字段顺序如何，
 * 算出的哈希都一致；反过来，只要哈希相同，就可以认为快照内容相同。</p>
 *
 * <p><b>为什么不直接对实体做 Jackson 序列化</b>：实体字段顺序取决于代码改动，
 * 加一个字段就会让所有历史哈希失效。显式构造 Map 才能保证「哈希口径」是契约而不是实现细节。</p>
 */
public final class CanonicalJson {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private CanonicalJson() {
    }

    /** 按「键升序、UTF-8、无多余空白」输出。 */
    public static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("规范 JSON 序列化失败", e);
        }
    }

    public static String sha256(String canonical) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 新建一个键升序的空对象容器。 */
    public static Map<String, Object> object() {
        return new TreeMap<>();
    }
}
