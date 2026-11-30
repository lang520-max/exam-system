package com.exam.learning.application;

import com.exam.auth.JwtUser;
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
import com.exam.learning.support.LearningTime;
import org.springframework.stereotype.Service;

/**
 * 会话门面。
 *
 * <p>这一层刻意<b>不加</b> {@code @Transactional}：它的职责是「先协调到期结束，再调用写服务」。
 * 如果把两者放进同一个事务，到期结束会被后面抛出的 409 一起回滚 ——
 * 于是「已经超时的会话」永远结束不掉，只能等定时任务。分开调用则是两次独立事务：
 * 先提交结束，再让写请求得到「会话已结束」。</p>
 */
@Service
public class LearningSessionService {

    private final LearningSessionWriter writer;
    private final LearningSessionReader reader;
    private final LearningViewAssembler assembler;
    private final LearningTime time;

    public LearningSessionService(LearningSessionWriter writer,
                                  LearningSessionReader reader,
                                  LearningViewAssembler assembler,
                                  LearningTime time) {
        this.writer = writer;
        this.reader = reader;
        this.assembler = assembler;
        this.time = time;
    }

    public SessionDetailVO create(JwtUser user, CreateSessionRequest request) {
        Long sessionId = writer.create(user, request);
        return reader.detail(sessionId, user.getId());
    }

    public SessionDetailVO detail(Long sessionId, Long userId) {
        writer.closeIfExpired(sessionId, userId);
        return reader.detail(sessionId, userId);
    }

    public SessionPageVO page(Long userId, int page, int size, Long bankId, String status) {
        return reader.page(userId, page, size, bankId, status);
    }

    public DraftVO saveDraft(Long sessionId, Long itemId, Long userId, DraftRequest request) {
        writer.closeIfExpired(sessionId, userId);
        LearningSessionWriter.ItemMutation mutation = writer.saveDraft(sessionId, itemId, userId, request);
        return new DraftVO(mutation.item().getId(), mutation.item().getVersion(),
                LearningTime.toApi(time.now()));
    }

    public SessionDetailVO.ItemVO submit(Long sessionId, Long itemId, Long userId, SubmitRequest request) {
        writer.closeIfExpired(sessionId, userId);
        LearningSessionWriter.ItemMutation mutation = writer.submit(sessionId, itemId, userId, request);
        return assembler.item(mutation.session(), mutation.item());
    }

    public ConfidenceVO setConfidence(Long sessionId, Long itemId, Long userId, ConfidenceRequest request) {
        writer.closeIfExpired(sessionId, userId);
        LearningSessionWriter.ItemMutation mutation = writer.setConfidence(sessionId, itemId, userId, request);
        return new ConfidenceVO(mutation.item().getId(), mutation.item().getConfidence(),
                mutation.item().getVersion());
    }

    public SelfGradeVO selfGrade(Long sessionId, Long itemId, Long userId, SelfGradeRequest request) {
        LearningSessionWriter.ItemMutation mutation = writer.selfGrade(sessionId, itemId, userId, request);
        SessionDetailVO.ItemVO item = assembler.item(mutation.session(), mutation.item());
        boolean finalized = assembler.finalized(mutation.session());
        SelfGradeVO.TotalsVO totals = new SelfGradeVO.TotalsVO(
                LearningItemGrader.format(mutation.session().getKnownScore()),
                mutation.session().getPendingCount() == null ? 0 : mutation.session().getPendingCount(),
                finalized);
        return new SelfGradeVO(item, totals);
    }

    /** 结束：到期与否都直接结束（用户主动交卷时不该因为「刚刚过点」被拒）。 */
    public SessionDetailVO finish(Long sessionId, Long userId) {
        writer.finish(sessionId, userId);
        return reader.detail(sessionId, userId);
    }

    public SessionDetailVO abandon(Long sessionId, Long userId) {
        // 已到期的会话先按「到期结束」处理：截止时间一过，这轮就已经结束，放弃不再有意义
        writer.closeIfExpired(sessionId, userId);
        writer.abandon(sessionId, userId);
        return reader.detail(sessionId, userId);
    }
}
