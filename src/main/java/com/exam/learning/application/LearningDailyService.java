package com.exam.learning.application;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.exam.entity.Question;
import com.exam.learning.domain.SpacedReviewPolicy;
import com.exam.learning.dto.response.DailyPlanVO;
import com.exam.learning.persistence.*;
import com.exam.learning.persistence.row.ReviewAttemptRow;
import com.exam.learning.support.LearningErrors;
import com.exam.learning.support.LearningSnapshot;
import com.exam.learning.support.LearningTime;
import com.exam.mapper.QuestionBankMapper;
import com.exam.mapper.QuestionMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/** The saved session is the daily task. Schedules are derived, including later confidence/self-grade edits. */
@Service
public class LearningDailyService {
    public record Pick(Question question, BigDecimal score, String reason) { }
    public record Plan(DailyPlanVO view, List<Pick> picks) { }
    private record Key(long id, String version) { }
    private record Candidate(Question question, BigDecimal score, SpacedReviewPolicy.State state, String bucket) { }
    private final LearningSessionItemMapper items;
    private final LearningDailyMapper dailyMapper;
    private final LearningKnowledgePreferenceMapper preferences;
    private final LearningMasteryService mastery;
    private final QuestionMapper questions;
    private final QuestionBankMapper banks;
    private final LearningScoreService scores;
    private final LearningTime time;
    private final SpacedReviewPolicy policy = new SpacedReviewPolicy();

    public LearningDailyService(LearningSessionItemMapper items, LearningDailyMapper dailyMapper,
            LearningKnowledgePreferenceMapper preferences, LearningMasteryService mastery,
            QuestionMapper questions, QuestionBankMapper banks, LearningScoreService scores, LearningTime time) {
        this.items=items; this.dailyMapper=dailyMapper; this.preferences=preferences; this.mastery=mastery;
        this.questions=questions; this.banks=banks; this.scores=scores; this.time=time;
    }

    @Transactional(readOnly=true)
    public Plan plan(Long userId, LearningCreateCommand scope, long seed) {
        if (banks.selectById(scope.bankId()) == null) throw LearningErrors.notFound("题库不存在");
        LocalDateTime now=time.now();
        Map<Key, SpacedReviewPolicy.State> states=new HashMap<>();
        Set<Key> todayAnswered=new HashSet<>(), todayPending=new HashSet<>();
        LocalDateTime after=null; long afterId=0;
        // Keyset pagination covers lifetime history without a global row cap.
        while (true) {
            List<ReviewAttemptRow> page=items.selectReviewPage(userId, scope.bankId(), now, after, afterId, 500);
            for (ReviewAttemptRow row : page) {
                Key key=new Key(row.getQuestionId(), row.getQuestionVersionHash());
                states.put(key, policy.apply(states.get(key), row.getSubmittedAt(), row.getVerdict(), row.getConfidence()));
                if (!row.getSubmittedAt().toLocalDate().equals(now.toLocalDate())) continue;
                if ("PENDING".equals(row.getVerdict())) todayPending.add(key); else todayAnswered.add(key);
            }
            if (page.size()<500) break;
            ReviewAttemptRow last=page.get(page.size()-1); after=last.getSubmittedAt(); afterId=last.getItemId();
        }
        Set<String> weak=new HashSet<>();
        for (var pref : preferences.selectByBank(userId, scope.bankId())) {
            if (Set.of("UNFAMILIAR","REVIEW").contains(pref.getSelfLevel())) weak.add(pref.getCategory());
        }
        mastery.summaries(userId, scope.bankId(), now).forEach((category, summary) -> {
            if (summary.level()==com.exam.learning.domain.KnowledgeMasteryPolicy.Level.WEAK) weak.add(category);
        });
        List<Candidate> candidates=new ArrayList<>();
        List<DailyPlanVO.ReviewVO> reviews=new ArrayList<>();
        Set<Key> inScope=new HashSet<>();
        int scheduled=0, due=0;
        LocalDateTime next=null;
        for (Question q : questions.selectList(new LambdaQueryWrapper<Question>()
                .eq(Question::getBankId, scope.bankId()).eq(Question::getStatus, 1).orderByAsc(Question::getId))) {
            String cat=q.getCategory()==null || q.getCategory().isBlank() ? null : q.getCategory().trim();
            if ((scope.category()!=null && !scope.category().equals(cat))
                    || (scope.type()!=null && scope.type()!=LearningSnapshot.normalizeType(q.getType()))
                    || (scope.difficulty()!=null && scope.difficulty()!=LearningSnapshot.normalizeDifficulty(q.getDifficulty()))) continue;
            BigDecimal score=scores.validateFullScore(q.getScore());
            if (score==null) continue;
            Key key=new Key(q.getId(), LearningSnapshot.from(q,null,score).questionVersionHash());
            inScope.add(key);
            SpacedReviewPolicy.State state=states.get(key);
            if (state!=null && state.pending()) continue;
            LocalDateTime dueAt=state==null ? null : state.dueAt();
            boolean isDue=dueAt!=null && !dueAt.isAfter(now);
            if (dueAt!=null) {
                scheduled++;
                if (isDue) due++;
                else if (next==null || dueAt.isBefore(next)) next=dueAt;
                reviews.add(new DailyPlanVO.ReviewVO(q.getId(),cat,LearningTime.toApi(dueAt),state.signal(),isDue));
            }
            // Future reviews are never used to silently fill today's quota.
            if (state!=null && !isDue) continue;
            String bucket=isDue ? "DUE_REVIEW" : weak.contains(LearningMasteryService.key(cat)) ? "WEAK" : "UNSEEN";
            candidates.add(new Candidate(q,score,state,bucket));
        }
        Collections.shuffle(candidates,new Random(seed));
        // Retain the shuffled order for ties but serve the oldest due review first.
        candidates.sort(Comparator.comparing(c -> c.state()==null ? LocalDateTime.MAX : c.state().dueAt()));
        List<Pick> picks=new ArrayList<>(); Set<Long> chosen=new HashSet<>();
        todayAnswered.retainAll(inScope); todayPending.retainAll(inScope); todayPending.removeAll(todayAnswered);
        int count=Math.max(0,scope.count()-todayAnswered.size()-todayPending.size());
        int reviewQuota=(count*4+9)/10, weakQuota=count*4/10;
        take(candidates,picks,chosen,"DUE_REVIEW",reviewQuota);
        take(candidates,picks,chosen,"WEAK",weakQuota);
        take(candidates,picks,chosen,"UNSEEN",count-reviewQuota-weakQuota);
        for (String bucket : List.of("DUE_REVIEW","WEAK","UNSEEN")) take(candidates,picks,chosen,bucket,count-picks.size());
        reviews.sort(Comparator.comparing(DailyPlanVO.ReviewVO::dueAt).thenComparingLong(DailyPlanVO.ReviewVO::questionId));
        return new Plan(new DailyPlanVO(now.toLocalDate().toString(),SpacedReviewPolicy.VERSION,scope.count(),picks.size(),count,count==0,picks.size()<count,
                bucketCount(picks,"DUE_REVIEW"),bucketCount(picks,"WEAK"),bucketCount(picks,"UNSEEN"),due,scheduled,
                todayAnswered.size(),todayPending.size(),LearningTime.toApi(next),reviews.stream().limit(8).toList(),
                dailyMapper.selectActiveTasks(userId,scope.bankId())),List.copyOf(picks));
    }

    private static int bucketCount(List<Pick> picks,String reason) { return (int)picks.stream().filter(p -> reason.equals(p.reason())).count(); }
    private static void take(List<Candidate> all,List<Pick> result,Set<Long> chosen,String bucket,int count) {
        if (count<=0) return;
        for (Candidate c : all) if (bucket.equals(c.bucket()) && chosen.add(c.question().getId())) {
            result.add(new Pick(c.question(),c.score(),bucket)); if (--count==0) break;
        }
    }
}
