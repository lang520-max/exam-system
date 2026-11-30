package com.exam.learning.application;

import com.exam.learning.dto.response.SessionDetailVO;
import com.exam.learning.dto.response.SessionSummaryVO;
import com.exam.learning.persistence.entity.LearningSession;
import com.exam.learning.persistence.entity.LearningSessionItem;
import com.exam.learning.support.LearningSnapshot;
import com.exam.learning.support.LearningTime;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 实体 → 接口 DTO。
 *
 * <p>存在的理由就是架构文档那句「禁止直接把 entity 序列化成答题接口响应」：
 * entity 里有 {@code snapshot_json}（含答案与解析）、{@code create_payload_hash} 等
 * 绝不能给前端的东西。集中在这里转换，只有一处需要审阅「什么字段能出去」。</p>
 *
 * <p>是否给反馈字段（verdict / 分数 / 参考答案 / 解析）只由两个事实决定：
 * 本题是否已提交、会话是否已结束。任何「按前端参数决定给不给」的写法都会被绕过。</p>
 */
@Component
public class LearningViewAssembler {

    private final LearningTime time;

    public LearningViewAssembler(LearningTime time) {
        this.time = time;
    }

    public SessionDetailVO detail(LearningSession session, List<LearningSessionItem> items) {
        boolean simulationActive = session.simulation() && session.active();
        List<SessionDetailVO.ItemVO> vos = new ArrayList<>(items.size());
        for (LearningSessionItem item : items) {
            vos.add(item(session, item));
        }
        // 模拟练习进行中不给任何汇总分：knownScore 即使只含客观题，也会泄露「我选对了几道」
        String knownScore = simulationActive ? null : LearningItemGrader.format(session.getKnownScore());
        Integer pendingCount = simulationActive ? null : session.getPendingCount();
        Boolean finalized = simulationActive ? null : finalized(session);
        return new SessionDetailVO(
                session.getId(),
                session.getMode(),
                session.getStrategy(),
                session.getStatus(),
                session.getBankId(),
                session.getPenaltyRatio() == null ? null
                        : session.getPenaltyRatio().setScale(4, java.math.RoundingMode.UNNECESSARY).toPlainString(),
                nz(session.getRequestedCount()),
                nz(session.getActualCount()),
                nz(session.getActualCount()) < nz(session.getRequestedCount()),
                LearningItemGrader.format(session.getFullScore()),
                knownScore,
                pendingCount,
                finalized,
                LearningTime.toApi(time.now()),
                LearningTime.toApi(session.getStartedAt()),
                LearningTime.toApi(session.getDeadlineAt()),
                session.getVersion(),
                vos);
    }

    public SessionDetailVO.ItemVO item(LearningSession session, LearningSessionItem item) {
        LearningSnapshot snapshot = LearningSnapshot.parse(item.getSnapshotJson());
        boolean reveal = item.submitted();
        List<SessionDetailVO.OptionVO> options = snapshot.options() == null ? null
                : snapshot.options().stream()
                        .map(o -> new SessionDetailVO.OptionVO(o.label(), o.content()))
                        .toList();
        return new SessionDetailVO.ItemVO(
                item.getId(),
                nz(item.getPositionNo()),
                item.getQuestionId(),
                snapshot.type(),
                snapshot.difficulty(),
                snapshot.category(),
                snapshot.content(),
                options,
                LearningItemGrader.format(item.getFullScore()),
                item.getRecommendationReason(),
                item.getDraftAnswer(),
                item.getSubmittedAnswer(),
                item.getConfidence(),
                reveal,
                item.getVersion(),
                reveal ? item.getVerdict() : null,
                reveal ? item.getGradingSource() : null,
                reveal ? LearningItemGrader.format(item.getAwardedScore()) : null,
                reveal ? LearningItemGrader.format(item.getSignedScore()) : null,
                reveal ? snapshot.answer() : null,
                reveal ? snapshot.analysis() : null,
                reveal ? LearningTime.toApi(item.getEvaluatedAt()) : null);
    }

    public SessionSummaryVO summary(LearningSession session) {
        boolean simulationActive = session.simulation() && session.active();
        return new SessionSummaryVO(
                session.getId(),
                session.getMode(),
                session.getStrategy(),
                session.getStatus(),
                session.getBankId(),
                nz(session.getActualCount()),
                LearningItemGrader.format(session.getFullScore()),
                simulationActive ? null : LearningItemGrader.format(session.getKnownScore()),
                simulationActive ? null : session.getPendingCount(),
                simulationActive ? null : finalized(session),
                LearningTime.toApi(session.getStartedAt()),
                LearningTime.toApi(session.getDeadlineAt()),
                LearningTime.toApi(session.getFinishedAt()));
    }

    /**
     * 只有「已结束且没有待评价题」才算最终成绩。
     *
     * <p>刻意不照抄 {@code PracticeScorePolicy.Total.finalized}：那个值只说明
     * 「这一批 item 都评完了」，而一个还在进行中的会话同样满足它 ——
     * 直接把空集合的 finalized 当成会话结论，会让「答到一半」显示成「已出分」。</p>
     */
    public boolean finalized(LearningSession session) {
        return session.finished() && nz(session.getPendingCount()) == 0;
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }
}
