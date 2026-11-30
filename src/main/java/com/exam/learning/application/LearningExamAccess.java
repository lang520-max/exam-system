package com.exam.learning.application;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.exam.auth.JwtUser;
import com.exam.entity.Exam;
import com.exam.learning.dto.response.PaperVO;
import com.exam.learning.support.LearningErrors;
import com.exam.mapper.ExamMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 完整卷的可见性。
 *
 * <p>沿用既有规则，不另起一套：</p>
 * <ul>
 *   <li>学生：只能看到已发布（status ≥ 1）的卷，草稿对学生等同于不存在；</li>
 *   <li>教师：已发布的卷 + <b>自己创建的</b>草稿；</li>
 *   <li>管理员：全部。</li>
 * </ul>
 *
 * <p>学习模块不能因为「练习不算成绩」就放宽到全部草稿 —— 草稿卷里往往还没定稿，
 * 泄露出去等于把没准备发布的题目给了学生。同理，未发布的卷返回 404 而不是 403：
 * 403 等于确认「这里确实有一份还没公开的卷子」。</p>
 */
@Slf4j
@Component
public class LearningExamAccess {

    private final ExamMapper examMapper;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public LearningExamAccess(ExamMapper examMapper) {
        this.examMapper = examMapper;
    }

    /** 读取一份当前用户可用的试卷；不可见一律 404。 */
    public Exam requireReadableExam(JwtUser user, Long examId) {
        if (examId == null || examId <= 0) {
            throw LearningErrors.notFound("试卷不存在");
        }
        Exam exam = examMapper.selectById(examId);
        if (exam == null || !readable(user, exam)) {
            throw LearningErrors.notFound("试卷不存在");
        }
        return exam;
    }

    /** 某题库下当前用户可用的完整卷（只返回元信息）。 */
    public List<PaperVO> listPapers(JwtUser user, Long bankId) {
        LambdaQueryWrapper<Exam> wrapper = new LambdaQueryWrapper<Exam>()
                .eq(bankId != null, Exam::getBankId, bankId)
                .orderByDesc(Exam::getCreatedAt);
        List<Exam> exams = examMapper.selectList(wrapper);
        List<PaperVO> result = new ArrayList<>();
        for (Exam exam : exams) {
            if (!readable(user, exam)) {
                continue;
            }
            result.add(new PaperVO(
                    exam.getId(),
                    exam.getTitle(),
                    questionCount(exam.getQuestionSnapshot()),
                    exam.getTotalScore(),
                    exam.getDuration()));
        }
        return result;
    }

    private boolean readable(JwtUser user, Exam exam) {
        if (user == null || Boolean.TRUE.equals(exam.getClosedExam()) || hasRetiredQuestion(exam)) {
            return false;
        }
        if (user.isAdmin()) {
            return true;
        }
        if (exam.isPublished()) {
            return true;
        }
        // 草稿：只有创建者本人（教师）能看到
        return user.isTeacher() && exam.getCreatedBy() != null
                && exam.getCreatedBy().equals(user.getId());
    }

    private boolean hasRetiredQuestion(Exam exam) {
        if (!Integer.valueOf(2).equals(exam.getStatus()) || exam.getQuestionSnapshot() == null) {
            return false;
        }
        try {
            for (JsonNode item : objectMapper.readTree(exam.getQuestionSnapshot())) {
                if (item.path("question").path("status").asInt(-1) == 0) { return true; }
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            log.warn("已结束试卷快照无法读取 examId={}", exam.getId());
            return true;
        }
        return false;
    }

    private int questionCount(String snapshotJson) {
        if (snapshotJson == null || snapshotJson.isBlank()) {
            return 0;
        }
        try {
            JsonNode node = objectMapper.readTree(snapshotJson);
            return node.isArray() ? node.size() : 0;
        } catch (Exception e) {
            log.warn("试卷快照解析失败，题数按 0 处理：{}", e.getMessage());
            return 0;
        }
    }
}
