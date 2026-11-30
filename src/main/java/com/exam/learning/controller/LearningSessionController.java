package com.exam.learning.controller;

import com.exam.auth.JwtUser;
import com.exam.common.result.Result;
import com.exam.learning.application.LearningSessionService;
import com.exam.learning.dto.request.ConfidenceRequest;
import com.exam.learning.dto.request.CreateSessionRequest;
import com.exam.learning.dto.request.DraftRequest;
import com.exam.learning.dto.request.SelfGradeRequest;
import com.exam.learning.dto.request.SubmitRequest;
import com.exam.learning.dto.response.ConfidenceVO;
import com.exam.learning.dto.response.DraftVO;
import com.exam.learning.dto.response.SelfGradeVO;
import com.exam.learning.dto.response.SessionDetailVO;
import com.exam.learning.dto.response.SessionPageVO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 练习会话接口：创建、详情、历史、暂存、提交、信心标记、自评、结束、放弃。
 *
 * <p>URL 里同时出现 {@code sessionId} 与 {@code itemId}，是为了让「把 A 会话的题目
 * 塞进 B 会话 URL」这种请求直接失败 —— 服务层每次都会校验 item 归属于该 session
 * 且属于当前用户，两个条件缺一不可。</p>
 */
@RestController
@RequestMapping("/api/learning/sessions")
@ConditionalOnProperty(name = "learning.enabled", havingValue = "true")
public class LearningSessionController {

    private final LearningSessionService sessionService;

    public LearningSessionController(LearningSessionService sessionService) {
        this.sessionService = sessionService;
    }

    /** 创建会话；同 requestId 同内容返回原会话（幂等）。 */
    @PostMapping
    public Result<SessionDetailVO> create(@RequestBody CreateSessionRequest request,
                                          @AuthenticationPrincipal JwtUser user) {
        return Result.success(sessionService.create(user, request));
    }

    /** 历史分页；size 上限 50。摘要不含快照与答案，点开才走详情。 */
    @GetMapping
    public Result<SessionPageVO> page(@RequestParam(defaultValue = "1") int page,
                                      @RequestParam(defaultValue = "20") int size,
                                      @RequestParam(required = false) Long bankId,
                                      @RequestParam(required = false) String status,
                                      @AuthenticationPrincipal JwtUser user) {
        return Result.success(sessionService.page(user.getId(), page, size, bankId, status));
    }

    /** 会话详情（恢复练习 / 复盘都走它）。 */
    @GetMapping("/{sessionId}")
    public Result<SessionDetailVO> detail(@PathVariable Long sessionId,
                                          @AuthenticationPrincipal JwtUser user) {
        return Result.success(sessionService.detail(sessionId, user.getId()));
    }

    /** 暂存：模拟练习期间唯一的作答载体，也用于断线恢复。 */
    @PutMapping("/{sessionId}/items/{itemId}/draft")
    public Result<DraftVO> saveDraft(@PathVariable Long sessionId,
                                     @PathVariable Long itemId,
                                     @RequestBody DraftRequest request,
                                     @AuthenticationPrincipal JwtUser user) {
        return Result.success(sessionService.saveDraft(sessionId, itemId, user.getId(), request));
    }

    /** 自由练题逐题提交：返回本题反馈（正误、得分、参考答案、解析）。 */
    @PostMapping("/{sessionId}/items/{itemId}/submit")
    public Result<SessionDetailVO.ItemVO> submit(@PathVariable Long sessionId,
                                                 @PathVariable Long itemId,
                                                 @RequestBody SubmitRequest request,
                                                 @AuthenticationPrincipal JwtUser user) {
        return Result.success(sessionService.submit(sessionId, itemId, user.getId(), request));
    }

    /** 信心标记：蒙的 / 没把握 / 未标记。不改分数，只改表现权重。 */
    @PatchMapping("/{sessionId}/items/{itemId}/confidence")
    public Result<ConfidenceVO> confidence(@PathVariable Long sessionId,
                                           @PathVariable Long itemId,
                                           @RequestBody ConfidenceRequest request,
                                           @AuthenticationPrincipal JwtUser user) {
        return Result.success(sessionService.setConfidence(sessionId, itemId, user.getId(), request));
    }

    /** 主观题自评：0 → 错，满分 → 对，中间 → 部分分。重复自评重算而不是累加。 */
    @PutMapping("/{sessionId}/items/{itemId}/self-grade")
    public Result<SelfGradeVO> selfGrade(@PathVariable Long sessionId,
                                         @PathVariable Long itemId,
                                         @RequestBody SelfGradeRequest request,
                                         @AuthenticationPrincipal JwtUser user) {
        return Result.success(sessionService.selfGrade(sessionId, itemId, user.getId(), request));
    }

    /** 结束会话（幂等）。模拟练习用库里的最新草稿判分，不接收前端答案。 */
    @PostMapping("/{sessionId}/finish")
    public Result<SessionDetailVO> finish(@PathVariable Long sessionId,
                                          @AuthenticationPrincipal JwtUser user) {
        return Result.success(sessionService.finish(sessionId, user.getId()));
    }

    /** 放弃会话（幂等）。已提交的自由练题结果保留，模拟练习不产生表现证据。 */
    @PostMapping("/{sessionId}/abandon")
    public Result<SessionDetailVO> abandon(@PathVariable Long sessionId,
                                           @AuthenticationPrincipal JwtUser user) {
        return Result.success(sessionService.abandon(sessionId, user.getId()));
    }
}
