package com.exam.learning.ai;

import com.exam.auth.JwtUser;
import com.exam.common.result.Result;
import com.exam.learning.dto.request.ExplanationRequest;
import com.exam.learning.dto.response.ExplanationVO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 单题 AI 讲解接口。
 *
 * <p>只挂在 {@code learning.enabled} 上（不挂 AI 开关）：AI 关闭时这里返回 503
 * {@code [AI_UNAVAILABLE]}，前端据此隐藏按钮；如果整块 404，前端就分不清
 * 「学习模块没开」和「AI 没开」。</p>
 */
@RestController
@RequestMapping("/api/learning")
@ConditionalOnProperty(name = "learning.enabled", havingValue = "true")
public class LearningAiController {

    private final LearningAiService aiService;

    public LearningAiController(LearningAiService aiService) {
        this.aiService = aiService;
    }

    /** 主动请求讲解：首次返回 PENDING，命中缓存直接返回 SUCCEEDED。 */
    @PostMapping("/items/{itemId}/explanations")
    public Result<ExplanationVO> create(@PathVariable Long itemId,
                                        @RequestBody(required = false) ExplanationRequest request,
                                        @AuthenticationPrincipal JwtUser user) {
        return Result.success(aiService.create(user.getId(), itemId, request));
    }

    /** 轮询任务状态；每次查询都校验归属。 */
    @GetMapping("/explanations/{id}")
    public Result<ExplanationVO> get(@PathVariable Long id, @AuthenticationPrincipal JwtUser user) {
        return Result.success(aiService.get(user.getId(), id));
    }
}
