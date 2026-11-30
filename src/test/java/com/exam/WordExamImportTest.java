package com.exam;

import com.exam.common.exception.BusinessException;
import com.exam.common.utils.JwtUtil;
import com.exam.service.WordExamParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.poi.xwpf.usermodel.Document;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.math.BigInteger;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@AutoConfigureMockMvc
class WordExamImportTest extends BaseIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JwtUtil jwt;
    @Autowired WordExamParser parser;

    private String token(com.exam.entity.User user) {
        return "Bearer " + jwt.generateAccessToken(user.getId(), user.getUsername(), user.getRole());
    }
    private MockMultipartFile docx(String... lines) throws Exception {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String line : lines) doc.createParagraph().createRun().setText(line);
            doc.write(out);
            return new MockMultipartFile("file", "试卷.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", out.toByteArray());
        }
    }

    @Test void templateParsesAndImportsAsDraft() throws Exception {
        byte[] bytes = mvc.perform(get("/api/exams/word/template").header("Authorization", token(teacher)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        MockMultipartFile file = new MockMultipartFile("file", "template.docx", "application/octet-stream", bytes);
        String json = mvc.perform(multipart("/api/exams/word/parse").file(file).header("Authorization", token(teacher)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.questions.length()").value(5))
                .andExpect(jsonPath("$.data.questions[0].options.B").value("2"))
                .andExpect(jsonPath("$.data.questions[2].answer").value("A"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode parsed = mapper.readTree(json).path("data");
        ObjectNode payload = mapper.createObjectNode();
        payload.put("bankId", bank.getId()); payload.put("title", parsed.path("title").asText());
        payload.put("duration", parsed.path("duration").asInt()); payload.put("passScore", parsed.path("passScore").asInt());
        ArrayNode questions = payload.putArray("questions");
        for (JsonNode q : parsed.path("questions")) {
            ObjectNode item = questions.addObject();
            for (String key : new String[]{"type", "score", "content", "options", "answer", "analysis"}) item.set(key, q.get(key));
        }
        mvc.perform(post("/api/exams/import").header("Authorization", token(teacher)).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(payload)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.createdQuestions").value(5))
                .andExpect(jsonPath("$.data.exams[0].status").value(0))
                .andExpect(jsonPath("$.data.exams[0].totalScore").value(100));
    }

    @Test void parsesAnswerSectionAndInlineOptionsWithoutInventingMissingAnswer() throws Exception {
        var paper = parser.parse(docx("试卷名称：基础卷", "考试时长：60分钟", "一、单选题（每题5分）",
                "1. 计算： A. 1 B. 2 C. 3", "2. 第二题", "A.甲", "B.乙", "参考答案", "1.B"));
        assertThat(paper.getQuestions()).hasSize(2);
        assertThat(paper.getQuestions().get(0).getContent()).isEqualTo("计算：");
        assertThat(paper.getQuestions().get(0).getOptions()).containsEntry("B", "2");
        assertThat(paper.getQuestions().get(0).getAnswer()).isEqualTo("B");
        assertThat(paper.getQuestions().get(1).getAnswer()).isEmpty();
        assertThat(paper.getQuestions().get(1).getScore()).isEqualTo(5);
    }

    @Test void refusesImagesInsteadOfSilentlyLosingQuestionContent() throws Exception {
        byte[] png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZ0AAAAASUVORK5CYII=");
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var run = doc.createParagraph().createRun(); run.setText("1. 图片题");
            run.addPicture(new ByteArrayInputStream(png), Document.PICTURE_TYPE_PNG, "p.png", 10000, 10000);
            doc.write(out);
            var file = new MockMultipartFile("file", "image.docx", "application/octet-stream", out.toByteArray());
            assertThatThrownBy(() -> parser.parse(file)).isInstanceOf(BusinessException.class).hasMessageContaining("图片");
        }
    }

    @Test void duplicateNumbersDoNotReceiveAmbiguousAnswers() throws Exception {
        var paper = parser.parse(docx("一、单选题（每题5分）", "1. 第一题", "A.甲", "B.乙",
                "二、单选题（每题5分）", "1. 第二题", "A.丙", "B.丁", "参考答案", "1.B"));
        assertThat(paper.getQuestions()).allMatch(q -> q.getAnswer().isEmpty());
        assertThat(paper.getWarnings()).anyMatch(w -> w.contains("未自动匹配"));
    }

    @Test void tableExtractionIncludesReviewWarning() throws Exception {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            doc.createParagraph().createRun().setText("一、单选题（每题5分）");
            var table = doc.createTable(1, 2);
            table.getRow(0).getCell(0).setText("1. 表格中的题目");
            table.getRow(0).getCell(1).setText("A.选项");
            doc.write(out);
            var file = new MockMultipartFile("file", "table.docx", "application/octet-stream", out.toByteArray());
            assertThat(parser.parse(file).getWarnings()).anyMatch(w -> w.contains("表格"));
        }
    }

    @Test void studentCannotParseOrDownloadTemplate() throws Exception {
        mvc.perform(multipart("/api/exams/word/parse").file(docx("1. 题目"))
                .header("Authorization", token(student))).andExpect(status().isForbidden());
        mvc.perform(get("/api/exams/word/template").header("Authorization", token(student))).andExpect(status().isForbidden());
    }

    @Test void invalidFileIsRejected() {
        var file = new MockMultipartFile("file", "bad.docx", "application/octet-stream", "not a word file".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> parser.parse(file)).isInstanceOf(BusinessException.class).hasMessageContaining("无法读取");
    }

    @Test void refusesAutomaticNumberingAndNativeWordEquations() throws Exception {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var paragraph = doc.createParagraph();
            paragraph.setNumID(BigInteger.ONE);
            paragraph.createRun().setText("自动题号");
            doc.write(out);
            var file = new MockMultipartFile("file", "numbering.docx", "application/octet-stream", out.toByteArray());
            assertThatThrownBy(() -> parser.parse(file)).isInstanceOf(BusinessException.class).hasMessageContaining("自动编号");
        }
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var paragraph = doc.createParagraph();
            paragraph.createRun().setText("1. 公式题");
            paragraph.getCTP().addNewOMath();
            doc.write(out);
            var file = new MockMultipartFile("file", "math.docx", "application/octet-stream", out.toByteArray());
            assertThatThrownBy(() -> parser.parse(file)).isInstanceOf(BusinessException.class).hasMessageContaining("公式");
        }
    }
}
