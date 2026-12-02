package com.exam;

import com.exam.common.constant.ExamStatus;
import com.exam.common.constant.QuestionType;
import com.exam.common.utils.JwtUtil;
import com.exam.dto.request.ExamGenerateDTO;
import com.exam.dto.request.ExamSubmitDTO;
import com.exam.entity.Exam;
import com.exam.entity.ExamRecord;
import com.exam.entity.Question;
import com.exam.entity.User;
import com.exam.mapper.ExamMapper;
import com.exam.mapper.ExamRecordMapper;
import com.exam.service.AiGradingService;
import com.exam.service.ExamRuleService;
import com.exam.service.ExamService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import static org.mockito.ArgumentMatchers.argThat;
import java.util.Arrays;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class AnswerImageTest extends BaseIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JwtUtil jwtUtil;
    @Autowired private ExamService examService;
    @Autowired private ExamRuleService examRuleService;
    @Autowired private ExamMapper examMapper;
    @Autowired private ExamRecordMapper recordMapper;
    @MockBean private AiGradingService aiGrading;

    @ParameterizedTest
    @ValueSource(strings = {"高等数学", "计算机基础", "英语"})
    void advertisesImagesOnlyForWrittenQuestions(String subject) throws Exception {
        Paper paper = startPaper(subject);
        mvc.perform(get(paper.path() + "/questions").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id == " + paper.writtenId() + ")].imageAnswerEnabled").value(contains(true)))
                .andExpect(jsonPath("$.data[?(@.id == " + paper.choiceId() + ")].imageAnswerEnabled").value(contains(false)));
        mvc.perform(multipart(paper.uploadPath(paper.writtenId())).file(image()).header("Authorization", token(student)))
                .andExpect(status().isOk());
        mvc.perform(multipart(paper.uploadPath(paper.choiceId())).file(image()).header("Authorization", token(student)))
                .andExpect(status().isBadRequest());
    }

    @ParameterizedTest
    @CsvSource({"4,false", "3,false", "3,true"})
    void preservesWrittenAnswerThroughSubmissionAndTeacherReview(int type, boolean withText) throws Exception {
        Paper paper = startPaper("高等数学", type);
        User otherStudent = createUser("image_student_" + unique(), "STUDENT", 2);
        User otherTeacher = createUser("image_teacher_" + unique(), "TEACHER", 1);
        MockMultipartFile image = image();
        String uploadPath = paper.uploadPath(paper.writtenId());

        mvc.perform(multipart(uploadPath).file(image).header("Authorization", token(otherStudent)))
                .andExpect(status().isForbidden());
        String upload = mvc.perform(multipart(uploadPath).file(image).header("Authorization", token(student)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        long imageId = objectMapper.readTree(upload).at("/data/0").asLong();
        String viewPath = paper.path() + "/images/" + imageId;

        mvc.perform(get(paper.path() + "/draft").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.images['" + paper.writtenId() + "'][0]").value((int) imageId));
        mvc.perform(get(viewPath).header("Authorization", token(teacher))).andExpect(status().isForbidden());
        mvc.perform(get(viewPath).header("Authorization", token(otherStudent))).andExpect(status().isForbidden());

        when(aiGrading.isEnabled()).thenReturn(true);
        when(aiGrading.gradeFormal(anyString(), anyString(), nullable(String.class), any(), nullable(String.class), anyList()))
                .thenReturn(new AiGradingService.FormalScore(java.math.BigDecimal.valueOf(4), 2, "步骤正确", "vision-test"));
        ExamSubmitDTO submit = new ExamSubmitDTO();
        submit.setRecordId(paper.recordId());
        submit.setAnswers(withText ? Map.of(paper.choiceId(), "A", paper.writtenId(), "我的计算")
                : Map.of(paper.choiceId(), "A"));
        examService.submitExam(submit, student.getId(), "image-submit-" + unique());
        byte[] original = image.getBytes();
        verify(aiGrading).gradeFormal(anyString(), anyString(), nullable(String.class), any(),
                org.mockito.ArgumentMatchers.eq(withText ? "我的计算" : null),
                argThat(images -> images.size() == 1 && Arrays.equals(images.get(0).getImageData(), original)));
        verify(aiGrading, never()).grade(anyString(), anyString(), anyInt(), nullable(String.class));

        mvc.perform(get(paper.path() + "/result").header("Authorization", token(student)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pendingReviewCount").value(0))
                .andExpect(jsonPath("$.data.answers[?(@.questionId == " + paper.writtenId() + ")].imageIds[0]")
                        .value(contains((int) imageId)));
        mvc.perform(get("/api/exams/{examId}/review", paper.examId()).header("Authorization", token(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].answers[?(@.questionId == " + paper.writtenId() + ")].pendingReview")
                        .value(contains(false)))
                .andExpect(jsonPath("$.data.records[0].answers[?(@.questionId == " + paper.writtenId() + ")].imageIds[0]")
                        .value(contains((int) imageId)));
        mvc.perform(get(viewPath).header("Authorization", token(teacher)))
                .andExpect(status().isOk()).andExpect(content().contentType("image/png"))
                .andExpect(content().bytes(image.getBytes()));
        mvc.perform(get(viewPath).header("Authorization", token(otherTeacher))).andExpect(status().isForbidden());
        mvc.perform(delete(uploadPath + "/" + imageId).header("Authorization", token(student)))
                .andExpect(status().isConflict());
    }

    @Test
    void enforcesFileAndCountLimitsAndAllowsRemovalUntilTheDeadline() throws Exception {
        Paper paper = startPaper("英语");
        String path = paper.uploadPath(paper.writtenId());
        MockMultipartFile invalid = new MockMultipartFile("image", "wrong.png", "image/png",
                "not a PNG".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart(path).file(invalid).header("Authorization", token(student))).andExpect(status().isBadRequest());
        MockMultipartFile oversized = new MockMultipartFile("image", "large.png", "image/png", new byte[5 * 1024 * 1024 + 1]);
        mvc.perform(multipart(path).file(oversized).header("Authorization", token(student))).andExpect(status().isBadRequest());

        MockMultipartFile image = image();
        String response = null;
        for (int i = 0; i < 3; i++) {
            response = mvc.perform(multipart(path).file(image).header("Authorization", token(student)))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        }
        long imageId = objectMapper.readTree(response).at("/data/0").asLong();
        mvc.perform(multipart(path).file(image).header("Authorization", token(student))).andExpect(status().isBadRequest());
        mvc.perform(delete(path + "/" + imageId).header("Authorization", token(student)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        mvc.perform(get(paper.path() + "/images/" + imageId).header("Authorization", token(student)))
                .andExpect(status().isNotFound());

        ExamRecord record = recordMapper.selectById(paper.recordId());
        record.setStartTime(LocalDateTime.now().minusMinutes(31));
        recordMapper.updateById(record);
        mvc.perform(multipart(path).file(image).header("Authorization", token(student))).andExpect(status().isConflict());
    }

    @Test
    void rejectsEssaysInOtherSubjectsAndQuestionsOutsideThePaper() throws Exception {
        Paper otherSubject = startPaper("语文");
        mvc.perform(multipart(otherSubject.uploadPath(otherSubject.writtenId())).file(image())
                        .header("Authorization", token(student))).andExpect(status().isBadRequest());

        Paper english = startPaper("英语");
        Question outside = createQuestion(bank.getId(), QuestionType.ESSAY, 1, "卷外题", "参考答案", 5);
        mvc.perform(multipart(english.uploadPath(outside.getId())).file(image())
                        .header("Authorization", token(student))).andExpect(status().isBadRequest());
    }

    private Paper startPaper(String subject) { return startPaper(subject, QuestionType.ESSAY); }

    private Paper startPaper(String subject, int writtenType) {
        bank.setSubject(subject);
        bankMapper.updateById(bank);
        ExamGenerateDTO form = new ExamGenerateDTO();
        form.setTitle("图片作答测试_" + unique());
        form.setBankId(bank.getId());
        form.setDuration(30);
        form.setPassScore(java.math.BigDecimal.valueOf(5));
        form.setRules(List.of(rule(writtenType), rule(QuestionType.SINGLE)));
        Exam exam = examRuleService.generateExam(form, teacher.getId());
        exam.setStatus(ExamStatus.IN_PROGRESS);
        examMapper.updateById(exam);
        ExamRecord record = examService.startExam(exam.getId(), student.getId(), "127.0.0.1");
        List<Question> questions = examRuleService.getExamQuestions(exam);
        long writtenId = questions.stream().filter(q -> q.getType() == writtenType).findFirst().orElseThrow().getId();
        long choiceId = questions.stream().filter(q -> q.getType() == QuestionType.SINGLE).findFirst().orElseThrow().getId();
        return new Paper(exam.getId(), record.getId(), writtenId, choiceId);
    }

    private ExamGenerateDTO.RuleItem rule(int type) {
        createQuestion(bank.getId(), type, 1, "图片测试题", "A", 5);
        ExamGenerateDTO.RuleItem rule = new ExamGenerateDTO.RuleItem();
        rule.setType(type);
        rule.setCount(1);
        rule.setScore(java.math.BigDecimal.valueOf(5));
        return rule;
    }

    private String token(User user) {
        return "Bearer " + jwtUtil.generateAccessToken(user.getId(), user.getUsername(), user.getRole());
    }

    private MockMultipartFile image() throws Exception {
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", bytes);
        return new MockMultipartFile("image", "answer.png", "image/png", bytes.toByteArray());
    }

    private record Paper(long examId, long recordId, long writtenId, long choiceId) {
        String path() {
            return "/api/exams/records/" + recordId;
        }

        String uploadPath(long questionId) {
            return path() + "/questions/" + questionId + "/images";
        }
    }
}
