package com.exam.service;

import com.exam.common.exception.BusinessException;
import lombok.Data;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.xwpf.usermodel.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.w3c.dom.Element;

import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses a deliberately small, reviewable DOCX exam format without writing data. */
@Service
public class WordExamParser {
    private static final long MAX_FILE = 5L * 1024 * 1024;
    private static final int MAX_TEXT = 300_000;
    private static final int MAX_PARAGRAPHS = 5000;
    private static final int MAX_QUESTIONS = 500;
    private static final Pattern QUESTION = Pattern.compile("^\\s*(\\d{1,3})[.．、)）]\\s*(.*)$");
    private static final Pattern OPTION = Pattern.compile("(?:^|\\s+)([A-Ha-h])[.．、:：)）]\\s*");
    private static final Pattern ANSWER = Pattern.compile("^\\s*(?:【|\\[)?(?:参考)?答案(?:】|\\])?\\s*[:：]\\s*(.*)$");
    private static final Pattern ANALYSIS = Pattern.compile("^\\s*(?:【|\\[)?(?:解析|解答)(?:】|\\])?\\s*[:：]\\s*(.*)$");
    private static final Pattern SCORE = Pattern.compile("^\\s*(?:本题)?分值\\s*[:：]\\s*(\\d+)\\s*分?\\s*$");
    private static final Pattern SECTION = Pattern.compile("^\\s*(?:[一二三四五六七八九十]+[、.．\\s]*)?(单项选择题|单选题|单项选择|单选|多项选择题|多选题|多项选择|多选|判断题|判断|填空题|填空|简答题|简答)(?:[（(].*)?\\s*$");
    private static final Pattern SECTION_SCORE = Pattern.compile("每(?:小)?题\\s*(\\d+)\\s*分");
    private static final Pattern META = Pattern.compile("^\\s*(试卷名称|试卷标题|标题|考试时长|考试时间|及格分)\\s*[:：]\\s*(.*?)\\s*$");
    private static final Pattern ANSWER_ENTRY = Pattern.compile("(\\d{1,3})[.．、)）:：]\\s*([^\\s，,；;]+)");
    private static final String MATH_NS = "http://schemas.openxmlformats.org/officeDocument/2006/math";

    static { ZipSecureFile.setMaxEntrySize(16L * 1024 * 1024); }

    @Data public static class Question {
        private Integer number;
        private Integer type;
        private Integer score;
        private String content = "";
        private Map<String, String> options = new LinkedHashMap<>();
        private String answer = "";
        private String analysis = "";
        private String source = "";
    }
    @Data public static class ParsedPaper {
        private String title = "";
        private Integer duration;
        private Integer passScore;
        private List<Question> questions = new ArrayList<>();
        private List<String> warnings = new ArrayList<>();
        private String sourceText = "";
    }

    public ParsedPaper parse(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new BusinessException(400, "请选择 Word 文件");
        String name = file.getOriginalFilename();
        if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".docx"))
            throw new BusinessException(400, "请上传 .docx 文件；旧版 .doc 请先另存为 .docx");
        if (file.getSize() > MAX_FILE) throw new BusinessException(400, "Word 文件不能超过 5 MB");
        try (XWPFDocument doc = new XWPFDocument(file.getInputStream())) {
            List<String> lines = new ArrayList<>();
            List<String> extractionWarnings = new ArrayList<>();
            collect(doc.getBodyElements(), lines, extractionWarnings);
            ParsedPaper result = parseLines(lines);
            result.warnings.addAll(extractionWarnings);
            if (result.title.isBlank()) {
                String base = name.replaceFirst("(?i)\\.docx$", "").replaceAll("^.*[/\\\\]", "").trim();
                result.title = base;
                result.warnings.add("未识别到试卷标题，已使用文件名，请核对。");
            }
            return result;
        } catch (BusinessException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new BusinessException(400, "无法读取 Word 文件，请确认它是完整的 .docx 文件");
        }
    }

    private void collect(List<IBodyElement> elements, List<String> lines, List<String> warnings) {
        for (IBodyElement element : elements) {
            if (element instanceof XWPFParagraph p) {
                Element xml = (Element) p.getCTP().getDomNode();
                if (p.getNumID() != null)
                    throw new BusinessException(400, "文档包含 Word 自动编号。请将题号改成手动输入的 1.、2. 后重试。");
                if (xml.getElementsByTagNameNS(MATH_NS, "oMath").getLength() > 0
                        || xml.getElementsByTagNameNS("*", "drawing").getLength() > 0
                        || xml.getElementsByTagNameNS("*", "pict").getLength() > 0
                        || xml.getElementsByTagNameNS("*", "object").getLength() > 0)
                    throw new BusinessException(400, "文档包含 Word 公式、图片或嵌入对象，当前无法完整识别。请先转换为文字或 LaTeX，核对后再上传。");
                String text = p.getText();
                if (text != null) for (String part : text.split("\\R", -1)) lines.add(part);
            } else if (element instanceof XWPFTable table) {
                String warning = "文档包含表格，已按行和单元格顺序提取，请重点核对题目和选项的对应关系。";
                if (!warnings.contains(warning)) warnings.add(warning);
                for (XWPFTableRow row : table.getRows()) for (XWPFTableCell cell : row.getTableCells())
                    collect(cell.getBodyElements(), lines, warnings);
            }
            if (lines.size() > MAX_PARAGRAPHS) throw new BusinessException(400, "Word 段落过多，请拆分为多份试卷");
        }
    }

    ParsedPaper parseLines(List<String> lines) {
        ParsedPaper out = new ParsedPaper();
        out.sourceText = String.join("\n", lines);
        if (out.sourceText.length() > MAX_TEXT) throw new BusinessException(400, "Word 文本过长，请拆分为多份试卷");
        Integer sectionType = null, sectionScore = null;
        Question current = null;
        String field = "content", lastOption = null;
        boolean answerSection = false;
        Map<Integer, String> answerKey = new LinkedHashMap<>();
        Set<Integer> numbers = new HashSet<>();
        Set<Integer> duplicates = new HashSet<>();
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index).trim();
            if (line.isEmpty()) continue;
            Matcher section = SECTION.matcher(line);
            if (section.matches()) {
                sectionType = sectionType(section.group(1));
                Matcher scoreMatcher = SECTION_SCORE.matcher(line);
                sectionScore = scoreMatcher.find() ? parseInt(scoreMatcher.group(1)) : null;
                current = null; field = "content"; answerSection = false; continue;
            }
            Matcher meta = META.matcher(line);
            if (meta.matches() && current == null && !answerSection) {
                String value = meta.group(2).trim();
                switch (meta.group(1)) {
                    case "试卷名称", "试卷标题", "标题" -> out.title = value;
                    case "考试时长", "考试时间" -> out.duration = firstNumber(value);
                    case "及格分" -> out.passScore = firstNumber(value);
                }
                continue;
            }
            if (line.matches("^(参考答案|答案汇总|答案及解析)\\s*[:：]?$") && !out.questions.isEmpty()) {
                answerSection = true; current = null; continue;
            }
            if (answerSection) {
                Matcher answers = ANSWER_ENTRY.matcher(line);
                boolean found = false;
                while (answers.find()) {
                    found = true;
                    Integer n = parseInt(answers.group(1));
                    if (answerKey.put(n, answers.group(2)) != null)
                        out.warnings.add("答案区题号 " + n + " 重复，请核对。");
                }
                if (!found) out.warnings.add("第 " + (index + 1) + " 行答案区内容未自动识别，请对照原文核对。");
                continue;
            }
            Matcher q = QUESTION.matcher(line);
            if (q.matches()) {
                if (out.questions.size() >= MAX_QUESTIONS) throw new BusinessException(400, "每份试卷最多支持 500 题");
                current = new Question();
                current.number = parseInt(q.group(1));
                if (!numbers.add(current.number)) {
                    duplicates.add(current.number);
                    out.warnings.add("题号 " + current.number + " 重复，请核对答案与题目对应关系。");
                }
                current.type = sectionType;
                current.score = sectionScore;
                current.content = q.group(2).trim();
                current.source = line;
                out.questions.add(current);
                field = "content"; lastOption = null;
                Matcher inline = OPTION.matcher(current.content);
                if (inline.find() && inline.start() > 0) {
                    String optionText = current.content.substring(inline.start()).trim();
                    current.content = current.content.substring(0, inline.start()).trim();
                    lastOption = readOptions(current, optionText);
                    field = "option";
                }
                continue;
            }
            if (current == null) {
                if (out.title.isBlank() && !line.contains("：") && !line.contains(":")) out.title = line;
                else out.warnings.add("第 " + (index + 1) + " 行未识别为试卷信息，请对照原文核对。");
                continue;
            }
            current.source += "\n" + line;
            Matcher answer = ANSWER.matcher(line), analysis = ANALYSIS.matcher(line), score = SCORE.matcher(line);
            if (answer.matches()) { current.answer = answer.group(1).trim(); field = "answer"; continue; }
            if (analysis.matches()) { current.analysis = analysis.group(1).trim(); field = "analysis"; continue; }
            if (score.matches()) { current.score = parseInt(score.group(1)); continue; }
            Matcher opt = OPTION.matcher(line);
            if (opt.find() && opt.start() == 0) {
                lastOption = readOptions(current, line); field = "option"; continue;
            }
            switch (field) {
                case "answer" -> current.answer = join(current.answer, line);
                case "analysis" -> current.analysis = join(current.analysis, line);
                case "option" -> { if (lastOption != null) current.options.put(lastOption, join(current.options.get(lastOption), line)); }
                default -> current.content = join(current.content, line);
            }
        }
        if (out.questions.isEmpty()) throw new BusinessException(400, "未识别到题目。请使用手动题号，例如 1. 题干，并参考 Word 模板。");
        if (!answerKey.isEmpty()) {
            for (Question item : out.questions) {
                if (answerKey.containsKey(item.number) && !duplicates.contains(item.number)) {
                    if (!item.answer.isBlank() && !item.answer.equals(answerKey.get(item.number)))
                        out.warnings.add("第 " + item.number + " 题的题内答案与答案区不一致，请核对。");
                    else if (item.answer.isBlank()) item.answer = answerKey.get(item.number);
                }
            }
            for (Integer n : duplicates) if (answerKey.containsKey(n))
                out.warnings.add("答案区题号 " + n + " 存在重复题目，未自动匹配，请手动填写。");
            for (Integer n : answerKey.keySet()) if (!numbers.contains(n)) out.warnings.add("答案区题号 " + n + " 没有对应题目，请核对。");
        }
        for (Question item : out.questions) {
            if (item.type != null && item.type == 2) {
                if (Set.of("对", "正确", "√", "✓", "TRUE").contains(item.answer.toUpperCase(Locale.ROOT))) item.answer = "A";
                if (Set.of("错", "错误", "×", "✗", "FALSE").contains(item.answer.toUpperCase(Locale.ROOT))) item.answer = "B";
            } else if (item.type != null && item.type <= 1) {
                String normalized = item.answer.toUpperCase(Locale.ROOT).replaceAll("[\\s,，、;；]+", "");
                if (normalized.matches("[A-H]+")) item.answer = normalized;
            }
        }
        return out;
    }

    private static String readOptions(Question q, String text) {
        Matcher m = OPTION.matcher(text);
        List<Integer> starts = new ArrayList<>(), ends = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        while (m.find()) { starts.add(m.start()); ends.add(m.end()); labels.add(m.group(1).toUpperCase(Locale.ROOT)); }
        for (int i = 0; i < labels.size(); i++) {
            String value = text.substring(ends.get(i), i + 1 < labels.size() ? starts.get(i + 1) : text.length()).trim();
            q.options.put(labels.get(i), value);
        }
        return labels.isEmpty() ? null : labels.get(labels.size() - 1);
    }
    private static String join(String a, String b) { return a == null || a.isBlank() ? b : a + "\n" + b; }
    private static Integer parseInt(String value) { try { return Integer.valueOf(value); } catch (NumberFormatException e) { return null; } }
    private static Integer firstNumber(String value) { Matcher m = Pattern.compile("\\d+").matcher(value); return m.find() ? parseInt(m.group()) : null; }
    private static int sectionType(String value) {
        if (value.contains("多")) return 1;
        if (value.contains("判断")) return 2;
        if (value.contains("填空")) return 3;
        if (value.contains("简答")) return 4;
        return 0;
    }
}
