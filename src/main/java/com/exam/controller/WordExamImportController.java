package com.exam.controller;

import com.exam.common.result.Result;
import com.exam.service.WordExamParser;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

@RestController
@RequestMapping("/api/exams/word")
@PreAuthorize("hasAnyRole('ADMIN', 'TEACHER')")
public class WordExamImportController {
    private final WordExamParser parser;

    public WordExamImportController(WordExamParser parser) { this.parser = parser; }

    @PostMapping(value = "/parse", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<WordExamParser.ParsedPaper> parse(@RequestParam("file") MultipartFile file) {
        return Result.success(parser.parse(file));
    }

    @GetMapping("/template")
    public ResponseEntity<byte[]> template() throws IOException {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String line : new String[]{
                    "试卷名称：示例试卷", "考试时长：90分钟", "及格分：60",
                    "一、单选题（每题20分）", "1. 1 + 1 等于多少？", "A. 1", "B. 2", "C. 3", "D. 4",
                    "答案：B", "解析：1 加 1 等于 2。",
                    "二、多选题（每题20分）", "2. 下列哪些是偶数？", "A. 2", "B. 3", "C. 4", "D. 5", "答案：AC",
                    "三、判断题（每题20分）", "3. 地球是球体。", "答案：正确",
                    "四、填空题（每题20分）", "4. 水的化学式是______。", "答案：H2O",
                    "五、简答题（每题20分）", "5. 简述学习目标。", "答案：掌握基础知识并能应用。"}) {
                doc.createParagraph().createRun().setText(line);
            }
            doc.write(out);
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document"));
            headers.setContentDisposition(ContentDisposition.attachment().filename("exam-import-template.docx").build());
            return ResponseEntity.ok().headers(headers).body(out.toByteArray());
        }
    }
}
