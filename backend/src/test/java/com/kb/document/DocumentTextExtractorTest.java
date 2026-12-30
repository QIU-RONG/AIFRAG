package com.kb.document;

import com.kb.config.KbProperties;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentTextExtractorTest {

    private final KbProperties props = new KbProperties();
    private final DocumentChunker chunker = new DocumentChunker(new TokenEstimator(), props);
    private final DocumentTextExtractor extractor = new DocumentTextExtractor(chunker, props);

    @Test
    void extractsMultiPagePdfWithPageHeadingPathsAndSkipsBlankPages(@TempDir Path tempDir) throws IOException {
        Path pdfPath = tempDir.resolve("guide.pdf");
        try (PDDocument doc = new PDDocument()) {
            addTextPage(doc, "Gateway port is 8099 and error code ERR_PDF_1001 means timeout.");
            doc.addPage(new PDPage()); // blank page should be skipped
            addTextPage(doc, "Retry policy uses exponential backoff up to 4 attempts.");
            doc.save(pdfPath.toFile());
        }

        List<DocumentChunker.Section> sections = extractor.extract("pdf", pdfPath);
        assertThat(sections).hasSize(2);
        assertThat(sections.get(0).headingPath()).containsExactly("第 1 页");
        assertThat(sections.get(0).body()).contains("ERR_PDF_1001");
        assertThat(sections.get(1).headingPath()).containsExactly("第 3 页");
        assertThat(sections.get(1).body()).contains("exponential backoff");

        List<DocumentChunker.ParentDraft> chunks = chunker.chunkSections(sections);
        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).headingPath()).containsExactly("第 1 页");
        assertThat(chunks.get(0).children()).isNotEmpty();
    }

    @Test
    void rejectsBlankEncryptedAndOversizedPdf(@TempDir Path tempDir) throws IOException {
        Path blankPdf = tempDir.resolve("blank.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.save(blankPdf.toFile());
        }
        assertThatThrownBy(() -> extractor.extract("pdf", blankPdf))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("扫描件");

        Path encryptedPdf = tempDir.resolve("encrypted.pdf");
        try (PDDocument doc = new PDDocument()) {
            addTextPage(doc, "secret content");
            StandardProtectionPolicy policy = new StandardProtectionPolicy("owner", "user123", new AccessPermission());
            policy.setEncryptionKeyLength(128);
            doc.protect(policy);
            doc.save(encryptedPdf.toFile());
        }
        assertThatThrownBy(() -> extractor.extract("pdf", encryptedPdf))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("已加密");

        KbProperties tight = new KbProperties();
        tight.getDocument().setMaxPdfPages(1);
        DocumentTextExtractor tightExtractor = new DocumentTextExtractor(chunker, tight);
        Path twoPagePdf = tempDir.resolve("two.pdf");
        try (PDDocument doc = new PDDocument()) {
            addTextPage(doc, "Page one");
            addTextPage(doc, "Page two");
            doc.save(twoPagePdf.toFile());
        }
        assertThatThrownBy(() -> tightExtractor.extract("pdf", twoPagePdf))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("页数超过限制");
    }

    @Test
    void extractsDocxHeadingsParagraphsAndTablesWithHierarchy(@TempDir Path tempDir) throws IOException {
        Path docxPath = tempDir.resolve("architecture.docx");
        try (XWPFDocument doc = new XWPFDocument();
             OutputStream out = Files.newOutputStream(docxPath)) {
            XWPFParagraph h1 = doc.createParagraph();
            h1.setStyle("Heading1");
            h1.createRun().setText("系统架构");

            XWPFParagraph intro = doc.createParagraph();
            intro.createRun().setText("本系统基于 Spring AI 与 pgvector 构建。");

            XWPFParagraph h2 = doc.createParagraph();
            h2.getCTP().addNewPPr().addNewOutlineLvl().setVal(BigInteger.ONE); // level 2
            h2.createRun().setText("错误码规范");

            XWPFTable table = doc.createTable(2, 2);
            table.getRow(0).getCell(0).setText("错误码");
            table.getRow(0).getCell(1).setText("说明");
            table.getRow(1).getCell(0).setText("ERR_DOCX_5002");
            table.getRow(1).getCell(1).setText("向量维度不匹配");

            doc.write(out);
        }

        List<DocumentChunker.Section> sections = extractor.extract("docx", docxPath);
        assertThat(sections).hasSize(2);
        assertThat(sections.get(0).headingPath()).containsExactly("系统架构");
        assertThat(sections.get(0).body()).contains("Spring AI");
        assertThat(sections.get(1).headingPath()).containsExactly("系统架构", "错误码规范");
        assertThat(sections.get(1).body()).contains("ERR_DOCX_5002 | 向量维度不匹配");

        List<DocumentChunker.ParentDraft> chunks = chunker.chunkSections(sections);
        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(1).headingPath()).containsExactly("系统架构", "错误码规范");
        assertThat(chunks.get(1).children().get(0).content()).contains("ERR_DOCX_5002");
    }

    @Test
    void sanitizesNulAndControlCharacters() {
        String cleaned = DocumentTextExtractor.sanitizeText("line1\u0000\u0007\r\n\r\n\r\nline2   \n\tindented");
        assertThat(cleaned).isEqualTo("line1\n\nline2\n\tindented");
    }

    private void addTextPage(PDDocument doc, String text) throws IOException {
        PDPage page = new PDPage();
        doc.addPage(page);
        try (PDPageContentStream stream = new PDPageContentStream(doc, page)) {
            stream.beginText();
            stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
            stream.newLineAtOffset(50, 700);
            stream.showText(text);
            stream.endText();
        }
    }
}
