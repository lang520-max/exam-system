package com.exam.learning.controller;

import com.exam.auth.JwtUser;
import com.exam.common.result.Result;
import com.exam.learning.application.LearningCreateNormalizer;
import com.exam.learning.application.LearningDailyService;
import com.exam.learning.dto.request.CreateSessionRequest;
import com.exam.learning.dto.response.DailyPlanVO;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/learning")
@ConditionalOnProperty(name="learning.enabled",havingValue="true")
public class LearningDailyController {
    private final LearningDailyService service;
    private final LearningCreateNormalizer normalizer;
    public LearningDailyController(LearningDailyService service,LearningCreateNormalizer normalizer) {
        this.service=service; this.normalizer=normalizer;
    }
    @GetMapping("/daily")
    public Result<DailyPlanVO> daily(@RequestParam Long bankId,@RequestParam(required=false) String category,
            @RequestParam(required=false) Integer type,@RequestParam(required=false) Integer difficulty,
            @RequestParam(defaultValue="20") Integer count,@AuthenticationPrincipal JwtUser user) {
        CreateSessionRequest request=new CreateSessionRequest();
        request.setRequestId("daily-preview"); request.setMode("FREE"); request.setStrategy("DAILY"); request.setCount(count);
        var source=new CreateSessionRequest.Source();
        source.setKind("BANK"); source.setBankId(bankId); source.setCategory(category); source.setType(type); source.setDifficulty(difficulty);
        request.setSource(source);
        return Result.success(service.plan(user.getId(),normalizer.normalize(request),user.getId()).view());
    }
}
