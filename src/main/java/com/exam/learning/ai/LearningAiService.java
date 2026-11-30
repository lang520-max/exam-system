package com.exam.learning.ai;

import com.exam.learning.dto.response.ExplanationVO;
import com.exam.learning.dto.request.ExplanationRequest;
import com.exam.learning.persistence.LearningAiRequestMapper;
import com.exam.learning.persistence.LearningSessionItemMapper;
import com.exam.learning.persistence.LearningSessionMapper;
import com.exam.learning.persistence.entity.LearningSession;
import com.exam.learning.persistence.entity.LearningSessionItem;
import com.exam.learning.support.CanonicalJson;
import com.exam.learning.support.LearningErrors;
import com.exam.learning.support.LearningSnapshot;
import com.exam.learning.support.LearningTime;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 单题 AI 讲解的入口。
 *
 * <p>职责边界：<b>只做讲解</b>。不判分、不改题库答案、不参与掌握程度计算；
 * 失败时参考答案与题库解析照常可用（它们本来就在会话快照里，与 AI 无关）。</p>
 *
 * <p>费用控制的三道闸门：缓存（同用户同输入不重复计费）、额度（日限/分钟限/未完成任务）、
 * 幂等（同 requestId 同输入只产生一个任务）。任何一道都不允许「重试即免费」。</p>
 */
@Slf4j
@Service
public class LearningAiService {

    private static final String DEFAULT_MESSAGE = "请简短讲解本题并指出我的作答问题";

    private final LearningAiProperties properties;
    private final LearningAiStore store;
    private final LearningAiRequestMapper requestMapper;
    private final LearningSessionItemMapper itemMapper;
    private final LearningSessionMapper sessionMapper;
    private final ObjectProvider<LearningAiRunner> runnerProvider;
    private final LearningTime time;

    public LearningAiService(LearningAiProperties properties,
                             LearningAiStore store,
                             LearningAiRequestMapper requestMapper,
                             LearningSessionItemMapper itemMapper,
                             LearningSessionMapper sessionMapper,
                             ObjectProvider<LearningAiRunner> runnerProvider,
                             LearningTime time) {
        this.properties = properties;
        this.store = store;
        this.requestMapper = requestMapper;
        this.itemMapper = itemMapper;
        this.sessionMapper = sessionMapper;
        this.runnerProvider = runnerProvider;
        this.time = time;
    }

    public boolean enabled() {
        return properties.isEnabled();
    }

    /**
     * 创建讲解任务（或命中缓存 / 复用进行中的任务）。
     *
     * <p>事务边界：校验 + 额度 + 插入在同一个短事务里；真正的 HTTP 调用在事务提交后
     * 交给执行器，绝不在持有数据库连接时等外部服务。</p>
     */
    @Transactional
    public ExplanationVO create(Long userId, Long itemId, ExplanationRequest request) {
        if (!properties.isEnabled()) {
            throw LearningErrors.unavailable("AI_UNAVAILABLE", "AI 讲解未开启");
        }
        if (!properties.callable()) {
            // 开关打开但缺 base-url / model / 密钥：属于部署问题，明确告诉调用方
            throw LearningErrors.unavailable("AI_UNAVAILABLE", "AI 讲解缺少必要配置");
        }
        // Quota is the per-user admission lock. All dedup reads happen AFTER this lock,
        // including cache hits, so concurrent first requests cannot race admission.
        store.lockForRequest(userId);
        LearningSessionItem item = itemMapper.selectByIdAndUser(itemId, userId);
        if (item == null) {
            throw LearningErrors.notFound("题目不存在");
        }
        LearningSession session = sessionMapper.selectByIdAndUser(item.getSessionId(), userId);
        if (session == null) {
            throw LearningErrors.notFound("练习会话不存在");
        }
        if (session.simulation() && !session.finished()) {
            throw LearningErrors.conflict("MODE_NOT_ALLOWED", "模拟练习交卷后才能请求讲解");
        }
        if (!item.submitted()) {
            throw LearningErrors.conflict("NOT_SUBMITTED", "请先提交作答，再请求讲解");
        }
        if (item.getSubmittedAnswer() == null || item.getSubmittedAnswer().isBlank()) {
            throw LearningErrors.badRequest("VALIDATION", "空白作答没有可讲解的内容");
        }

        item = itemMapper.selectForUpdate(itemId, session.getId(), userId);

        String message = normalizeMessage(request == null ? null : request.getMessage());
        LearningAiRequest parent = resolveParent(userId, itemId, request == null ? null : request.getParentRequestId());

        LearningSnapshot snapshot = LearningSnapshot.parse(item.getSnapshotJson());
        List<String> context = buildContext(userId, itemId, parent);
        String userPrompt = LearningAiPrompts.user(snapshot.content(), renderOptions(snapshot),
                snapshot.answer(), snapshot.analysis(), item.getSubmittedAnswer(), message, context);
        String systemPrompt = LearningAiPrompts.system();

        int totalChars = systemPrompt.length() + userPrompt.length();
        if (totalChars > properties.getMaxInputChars()) {
            throw LearningErrors.tooLarge("题目与追问合计超过 " + properties.getMaxInputChars()
                    + " 字符，请缩短追问内容");
        }

        String inputHash = inputHash(userId, itemId, item.getQuestionVersionHash(),
                item.getSubmittedAnswer(), message, context);
        String requestId = request == null ? null : trimToNull(request.getRequestId());
        if (requestId == null) {
            throw LearningErrors.badRequest("VALIDATION", "requestId 不能为空");
        }
        if (requestId.length() > 36) {
            throw LearningErrors.badRequest("VALIDATION", "requestId 最长 36 个字符");
        }

        // ① 同 requestId：同内容返回原任务，换内容 409
        LearningAiRequest existing = requestMapper.selectBoundRequest(userId, requestId);
        if (existing != null) {
            if (!inputHash.equals(existing.getInputHash())) {
                throw LearningErrors.conflict("IDEMPOTENCY_CONFLICT", "相同 requestId 的讲解请求内容不一致");
            }
            return toVO(existing, false);
        }

        // ② 缓存：同用户同输入已成功过，直接复用，不扣次数
        LearningAiRequest cached = requestMapper.selectCached(userId, inputHash);
        if (cached != null) {
            requestMapper.bindRequest(userId, requestId, cached.getId());
            return toVO(cached, true);
        }

        // ③ 同输入正在生成：返回已有任务，避免并发重复调用
        LearningAiRequest unfinished = requestMapper.selectUnfinishedByHash(userId, inputHash);
        if (unfinished != null) {
            requestMapper.bindRequest(userId, requestId, unfinished.getId());
            return toVO(unfinished, false);
        }

        LearningAiRequest job = new LearningAiRequest();
        job.setUserId(userId);
        job.setItemId(itemId);
        job.setParentRequestId(parent == null ? null : parent.getId());
        job.setRequestId(requestId);
        job.setUserMessage(message);
        job.setInputHash(inputHash);
        job.setModel(properties.getModel());
        job.setPromptVersion(properties.getPromptVersion());
        Long jobId = store.createJob(job);
        requestMapper.bindRequest(userId, requestId, jobId);

        LearningAiClient.Prompt prompt = new LearningAiClient.Prompt(
                systemPrompt, userPrompt, properties.getModel(), properties.getMaxOutputTokens());
        dispatchAfterCommit(jobId, userId, prompt);
        return new ExplanationVO(jobId, LearningAiStatus.PENDING, false, null, null, null);
    }

    public ExplanationVO get(Long userId, Long jobId) {
        if (!properties.isEnabled()) {
            throw LearningErrors.unavailable("AI_UNAVAILABLE", "AI 讲解未开启");
        }
        LearningAiRequest job = requestMapper.selectByIdAndUser(jobId, userId);
        if (job == null) {
            throw LearningErrors.notFound("讲解任务不存在");
        }
        return toVO(job, false);
    }

    /* ------------------------------------------------------------------ */

    private void dispatchAfterCommit(Long jobId, Long userId, LearningAiClient.Prompt prompt) {
        Runnable task = () -> {
            LearningAiRunner runner = runnerProvider.getIfAvailable();
            if (runner == null) {
                store.fail(jobId, LearningAiStatus.FAILED, "AI_UNAVAILABLE");
                return;
            }
            if (!runner.submit(jobId, userId, prompt)) {
                // 队列满了：立刻失败并说明原因，不能永远停在 PENDING
                store.reject(jobId);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    private String normalizeMessage(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) {
            return DEFAULT_MESSAGE;
        }
        if (value.length() > properties.getMaxMessageChars()) {
            throw LearningErrors.badRequest("VALIDATION",
                    "追问最多 " + properties.getMaxMessageChars() + " 个字符");
        }
        return value;
    }

    private LearningAiRequest resolveParent(Long userId, Long itemId, Long parentId) {
        if (parentId == null) {
            return null;
        }
        LearningAiRequest parent = requestMapper.selectByIdAndUser(parentId, userId);
        if (parent == null || !itemId.equals(parent.getItemId())
                || !LearningAiStatus.SUCCEEDED.equals(parent.getStatus())) {
            throw LearningErrors.badRequest("VALIDATION", "只能基于本题已成功的讲解继续追问");
        }
        return parent;
    }

    /**
     * 追问上下文：沿 {@code parentRequestId} 往上取最多两轮成功问答。
     *
     * <p>为什么不用「最近两次成功问答」那种查询：那样算出来的上下文会随着任务完成而变化，
     * 于是同一个 requestId 的重试会得到不同的 inputHash，被误判成「换了内容」而 409。
     * 沿父链取则只由 (parentRequestId, message) 决定，重试天然一致。</p>
     */
    private List<String> buildContext(Long userId, Long itemId, LearningAiRequest parent) {
        List<String[]> rounds = new ArrayList<>();
        LearningAiRequest cursor = parent;
        while (cursor != null && rounds.size() < 2) {
            if (cursor.getResponseJson() != null && !cursor.getResponseJson().isBlank()) {
                rounds.add(0, new String[]{
                        "问：" + cursor.getUserMessage(),
                        "答：" + truncate(cursor.getResponseJson(), 600)
                });
            }
            Long nextId = cursor.getParentRequestId();
            cursor = nextId == null ? null : requestMapper.selectByIdAndUser(nextId, userId);
        }
        List<String> context = new ArrayList<>();
        for (String[] round : rounds) {
            context.add(round[0]);
            context.add(round[1]);
        }
        return context;
    }

    /**
     * 输入指纹：包含用户、题目、题目版本、作答、追问、上下文、提示版本与供应商标识；
     * <b>不包含密钥</b>。规范化序列化规则固定，换供应商/模型会让缓存自然失效。
     */
    private String inputHash(Long userId, Long itemId, String questionVersionHash,
                             String submittedAnswer, String message, List<String> context) {
        Map<String, Object> payload = CanonicalJson.object();
        payload.put("userId", userId);
        payload.put("itemId", itemId);
        payload.put("questionVersionHash", questionVersionHash);
        payload.put("submittedAnswer", submittedAnswer);
        payload.put("message", message);
        payload.put("context", String.join("\n", context));
        payload.put("promptVersion", properties.getPromptVersion());
        payload.put("provider", properties.providerFingerprint());
        return CanonicalJson.sha256(CanonicalJson.write(payload));
    }

    private String renderOptions(LearningSnapshot snapshot) {
        if (snapshot.options() == null || snapshot.options().isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (LearningSnapshot.Option option : snapshot.options()) {
            if (sb.length() > 0) { sb.append('\n'); }
            sb.append(option.label()).append(". ").append(option.content());
        }
        return sb.toString();
    }

    private ExplanationVO toVO(LearningAiRequest job, boolean cached) {
        ExplanationVO.UsageVO usage = (job.getPromptTokens() == null && job.getCompletionTokens() == null)
                ? null
                : new ExplanationVO.UsageVO(job.getPromptTokens(), job.getCompletionTokens());
        String text = LearningAiStatus.SUCCEEDED.equals(job.getStatus()) ? job.getResponseJson() : null;
        return new ExplanationVO(job.getId(), job.getStatus(), cached, text, job.getFailureCode(), usage);
    }

    private static String trimToNull(String value) {
        if (value == null) { return null; }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int max) {
        if (value == null) { return ""; }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }
}
