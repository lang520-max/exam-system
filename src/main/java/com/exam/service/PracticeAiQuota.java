package com.exam.service;

import com.exam.common.exception.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Supplier;

@Service
public class PracticeAiQuota {
    private static final int DAILY_LIMIT = 20;
    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>("""
            local used = tonumber(redis.call('GET', KEYS[1]) or '0')
            if used >= tonumber(ARGV[1]) then return 0 end
            redis.call('INCR', KEYS[1])
            if used == 0 then redis.call('EXPIRE', KEYS[1], tonumber(ARGV[2])) end
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public PracticeAiQuota(ObjectProvider<StringRedisTemplate> provider, ObjectMapper json) {
        this.redis = provider.getIfAvailable();
        this.json = json;
    }

    public AiGradingService.AiScore grade(long userId, List<?> input, Supplier<AiGradingService.AiScore> call) {
        if (redis == null) { throw new BusinessException(503, "练习 AI 暂不可用"); }
        String key = "exam:practice-ai:cache:" + userId + ":" + digest(input);
        String lock = key + ":running";
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null) { return json.readValue(cached, AiGradingService.AiScore.class); }
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(lock, "1", Duration.ofSeconds(120)))) {
                throw new BusinessException(429, "相同答案正在评分，请稍后查看");
            }
            try {
                cached = redis.opsForValue().get(key);
                if (cached != null) { return json.readValue(cached, AiGradingService.AiScore.class); }
                ZonedDateTime now = ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai"));
                long seconds = Math.max(1, Duration.between(now,
                        now.toLocalDate().plusDays(1).atStartOfDay(now.getZone())).toSeconds());
                Long accepted = redis.execute(RESERVE, List.of("exam:practice-ai:day:" + userId + ":" + now.toLocalDate()),
                        String.valueOf(DAILY_LIMIT), String.valueOf(seconds));
                if (!Long.valueOf(1).equals(accepted)) {
                    throw new BusinessException(429, "今日练习 AI 评分已达 20 次");
                }
                var result = call.get();
                if (result != null) {
                    redis.opsForValue().set(key, json.writeValueAsString(result), Duration.ofDays(7));
                }
                return result;
            } finally {
                redis.delete(lock);
            }
        } catch (JsonProcessingException | org.springframework.dao.DataAccessException failure) {
            throw new BusinessException(503, "练习 AI 暂不可用，请稍后重试");
        }
    }

    private String digest(List<?> input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(input).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | JsonProcessingException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
