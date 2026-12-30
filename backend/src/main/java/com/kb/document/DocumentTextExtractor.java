package com.kb.document;

import com.kb.config.KbProperties;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFStyle;
import org.apache.poi.xwpf.usermodel.XWPFStyles;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts structure-aware sections from supported document formats:
 * Markdown, plain text, text-based PDF (per-page heading path) and DOCX
 * (Word heading hierarchy + tables).
 */
@Component
public class DocumentTextExtractor {

    private static final Pattern HEADING_STYLE = Pattern.compile("(?i)^(?:heading|标题|h)\\s*([1-6])$");
    private static final Pattern MULTI_BLANK_LINES = Pattern.compile("\\n{3,}");

    private final DocumentChunker chunker;
    private final KbProperties props;

    public DocumentTextExtractor(DocumentChunker chunker, KbProperties props) {
        this.chunker = chunker;
        this.props = props;
    }

    public List<DocumentChunker.Section> extract(String fileExt, Path filePath) {
        String ext = fileExt == null ? "" : fileExt.toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "md", "markdown", "txt" -> extractPlainOrMarkdown(ext, filePath);
            case "pdf" -> extractPdf(filePath);
            case "docx" -> extractDocx(filePath);
            default -> throw new IllegalStateException("不支持解析的文件类型: " + fileExt);
        };
    }

    private List<DocumentChunker.Section> extractPlainOrMarkdown(String ext, Path filePath) {
        try {
            String text = Files.readString(filePath, StandardCharsets.UTF_8);
            return chunker.parseToSections(ext, text);
        } catch (IOException e) {
            throw new IllegalStateException("读取文档文件失败: " + filePath.getFileName(), e);
        }
    }

    private List<DocumentChunker.Section> extractPdf(Path filePath) {
        int maxPages = Math.max(1, props.getDocument().getMaxPdfPages());
        try (PDDocument pdf = Loader.loadPDF(filePath.toFile())) {
            int totalPages = pdf.getNumberOfPages();
            if (totalPages <= 0) {
                throw new IllegalStateException("PDF 文件不包含任何页面");
            }
            if (totalPages > maxPages) {
                throw new IllegalStateException("PDF 页数超过限制（最多 " + maxPages + " 页，当前 " + totalPages + " 页）");
            }
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            List<DocumentChunker.Section> sections = new ArrayList<>();
            for (int page = 1; page <= totalPages; page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = sanitizeText(stripper.getText(pdf));
                if (!text.isBlank()) {
                    sections.add(new DocumentChunker.Section(List.of("第 " + page + " 页"), text));
                }
            }
            if (sections.isEmpty()) {
                throw new IllegalStateException("PDF 未提取到可用文本（可能是纯图片扫描件）");
            }
            return sections;
        } catch (InvalidPasswordException e) {
            throw new IllegalStateException("PDF 文件已加密，暂不支持解析受密码保护的 PDF", e);
        } catch (IllegalStateException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalStateException("解析 PDF 文档失败: " + e.getMessage(), e);
        }
    }

    private List<DocumentChunker.Section> extractDocx(Path filePath) {
        try (InputStream in = Files.newInputStream(filePath);
             XWPFDocument doc = new XWPFDocument(in)) {
            List<DocumentChunker.Section> sections = new ArrayList<>();
            Deque<Heading> stack = new ArrayDeque<>();
            StringBuilder body = new StringBuilder();
            XWPFStyles styles = doc.getStyles();

            for (IBodyElement element : doc.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String text = sanitizeInlineOrMultiline(paragraph.getText());
                    if (text.isBlank()) {
                        continue;
                    }
                    int level = detectHeadingLevel(paragraph, styles);
                    if (level > 0) {
                        flushSection(sections, stack, body);
                        while (!stack.isEmpty() && stack.peekLast().level() >= level) {
                            stack.removeLast();
                        }
                        String headingTitle = text.replace('\n', ' ').trim();
                        stack.addLast(new Heading(level, headingTitle));
                    } else {
                        appendParagraph(body, text);
                    }
                } else if (element instanceof XWPFTable table) {
                    String tableText = extractTable(table);
                    if (!tableText.isBlank()) {
                        appendParagraph(body, tableText);
                    }
                }
            }
            flushSection(sections, stack, body);
            if (sections.isEmpty()) {
                throw new IllegalStateException("Word 文档未提取到可用文本内容");
            }
            return sections;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("解析 Word (.docx) 文档失败: " + e.getMessage(), e);
        }
    }

    private int detectHeadingLevel(XWPFParagraph paragraph, XWPFStyles styles) {
        String styleId = paragraph.getStyle();
        int fromId = parseHeadingStyle(styleId);
        if (fromId > 0) {
            return fromId;
        }
        if (styleId != null && styles != null) {
            XWPFStyle style = styles.getStyle(styleId);
            if (style != null) {
                int fromName = parseHeadingStyle(style.getName());
                if (fromName > 0) {
                    return fromName;
                }
            }
        }
        if (paragraph.getCTP() != null && paragraph.getCTP().getPPr() != null
                && paragraph.getCTP().getPPr().isSetOutlineLvl()
                && paragraph.getCTP().getPPr().getOutlineLvl().getVal() != null) {
            int outline = paragraph.getCTP().getPPr().getOutlineLvl().getVal().intValue();
            if (outline >= 0 && outline <= 5) {
                return outline + 1;
            }
        }
        return 0;
    }

    private int parseHeadingStyle(String style) {
        if (style == null || style.isBlank()) {
            return 0;
        }
        String trimmed = style.trim();
        if ("title".equalsIgnoreCase(trimmed) || "标题".equals(trimmed)) {
            return 1;
        }
        Matcher matcher = HEADING_STYLE.matcher(trimmed);
        if (matcher.matches()) {
            return Integer.parseInt(matcher.group(1));
        }
        return 0;
    }

    private String extractTable(XWPFTable table) {
        StringBuilder sb = new StringBuilder();
        for (XWPFTableRow row : table.getRows()) {
            List<String> cells = new ArrayList<>();
            boolean hasText = false;
            for (XWPFTableCell cell : row.getTableCells()) {
                String cellText = extractCellText(cell);
                if (!cellText.isEmpty()) {
                    hasText = true;
                }
                cells.add(cellText);
            }
            if (hasText) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(String.join(" | ", cells));
            }
        }
        return sb.toString();
    }

    private String extractCellText(XWPFTableCell cell) {
        List<String> parts = new ArrayList<>();
        for (XWPFParagraph p : cell.getParagraphs()) {
            String text = sanitizeInlineOrMultiline(p.getText()).replace('\n', ' ').trim();
            if (!text.isEmpty()) {
                parts.add(text);
            }
        }
        return String.join(" ", parts);
    }

    private void appendParagraph(StringBuilder body, String paragraph) {
        if (!body.isEmpty()) {
            body.append("\n\n");
        }
        body.append(paragraph);
    }

    private void flushSection(List<DocumentChunker.Section> sections, Deque<Heading> stack, StringBuilder body) {
        String trimmed = sanitizeText(body.toString());
        body.setLength(0);
        if (!trimmed.isEmpty()) {
            List<String> path = stack.stream().map(Heading::title).toList();
            sections.add(new DocumentChunker.Section(path, trimmed));
        }
    }

    private String sanitizeInlineOrMultiline(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        return sanitizeText(raw);
    }

    static String sanitizeText(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder cleaned = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            // Strip NUL and C0 control chars (PostgreSQL TEXT rejects 0x00).
            if (c == '\n' || c == '\t' || c >= 0x20) {
                cleaned.append(c);
            }
        }
        String[] lines = cleaned.toString().split("\n", -1);
        StringBuilder out = new StringBuilder(cleaned.length());
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) {
                out.append('\n');
            }
            out.append(lines[i].stripTrailing());
        }
        return MULTI_BLANK_LINES.matcher(out.toString()).replaceAll("\n\n").trim();
    }

    private record Heading(int level, String title) {
    }
}
