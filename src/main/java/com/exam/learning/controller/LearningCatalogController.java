package com.exam.learning.controller;

import com.exam.auth.JwtUser;
import com.exam.common.result.Result;
import com.exam.learning.application.LearningCatalogService;
import com.exam.learning.dto.request.PreferenceRequest;
import com.exam.learning.dto.response.BankVO;
import com.exam.learning.dto.response.ConfigVO;
import com.exam.learning.dto.response.KnowledgeVO;
import com.exam.learning.dto.response.PaperVO;
import com.exam.learning.dto.response.PreferenceVO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 学习页的「设置 / 题库 / 试卷 / 知识点」接口。
 *
 * <p><b>开关关闭时整个控制器不注册</b>：请求直接 404，而不是返回一个
 * 「功能未开放」的空壳。空壳会让前端以为接口在、只是没数据，
 * 从而把人带进「能进页面但答完看不到答案」的半成品流程。</p>
 *
 * <p>所有资源归属来自 JWT，请求里不接受 userId；教师/管理员也不能借此查看别人的学习记录。</p>
 */
@RestController
@RequestMapping("/api/learning")
@ConditionalOnProperty(name = "learning.enabled", havingValue = "true")
public class LearningCatalogController {

    private final LearningCatalogService catalogService;

    public LearningCatalogController(LearningCatalogService catalogService) {
        this.catalogService = catalogService;
    }

    /** 前端据此决定是否展示学习入口、默认扣分比例、题量上限与规则版本。 */
    @GetMapping("/config")
    public Result<ConfigVO> config() {
        return Result.success(catalogService.config());
    }

    /** 有启用题目的题库；科目取 bank.subject，不硬编码三科名称或数据库 ID。 */
    @GetMapping("/banks")
    public Result<List<BankVO>> banks() {
        return Result.success(catalogService.banks());
    }

    /** 本人可用的完整卷（只给元信息）。学生看不到草稿卷。 */
    @GetMapping("/papers")
    public Result<List<PaperVO>> papers(@RequestParam(required = false) Long bankId,
                                        @AuthenticationPrincipal JwtUser user) {
        return Result.success(catalogService.papers(user, bankId));
    }

    /** 知识点自评 + 近期客观题表现 + 主观题评价情况。 */
    @GetMapping("/knowledge")
    public Result<KnowledgeVO> knowledge(@RequestParam Long bankId,
                                         @AuthenticationPrincipal JwtUser user) {
        return Result.success(catalogService.knowledge(user.getId(), bankId));
    }

    /** 写入 / 清除知识点自评（selfLevel=UNSET 表示清除）。 */
    @PutMapping("/knowledge/preference")
    public Result<PreferenceVO> savePreference(@RequestBody PreferenceRequest request,
                                               @AuthenticationPrincipal JwtUser user) {
        return Result.success(catalogService.savePreference(user.getId(), request));
    }
}
