package com.kb.document;

import com.kb.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileValidatorTest {

    private final FileValidator validator = new FileValidator();

    @Test
    void normalizesFileNameWithoutTrustingClientPath() {
        assertThat(validator.normalizeFileName("..\\..\\secret\\笔记.md")).isEqualTo("笔记.md");
        assertThat(validator.normalizeFileName("/tmp/readme.txt")).isEqualTo("readme.txt");
        assertThat(validator.normalizeFileName(null)).isEqualTo("unnamed");
        assertThat(validator.requireAllowedExt("a.MD")).isEqualTo("md");
        assertThat(validator.requireAllowedExt("a.markdown")).isEqualTo("markdown");
        assertThat(validator.requireAllowedExt("a.txt")).isEqualTo("txt");
        assertThat(validator.requireAllowedExt("manual.PDF")).isEqualTo("pdf");
        assertThat(validator.requireAllowedExt("spec.Docx")).isEqualTo("docx");
    }

    @Test
    void rejectsUnsupportedExtensions() {
        assertThatThrownBy(() -> validator.requireAllowedExt("run.exe")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.requireAllowedExt("noext")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.requireAllowedExt("legacy.doc"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining(".docx");
    }

    @Test
    void rejectsBinaryOrBlankContentEvenWithTextExtension() {
        assertThatThrownBy(() -> validator.validateTextContent(new byte[]{'a', 0, 'b'}))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.validateTextContent(new byte[]{(byte) 0xff, (byte) 0xfe, 0x00}))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.validateTextContent("   \n".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.validateTextContent(new byte[0])).isInstanceOf(ApiException.class);
    }

    @Test
    void acceptsUtf8Text() {
        validator.validateTextContent("中文内容 with emoji 😀".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void validatesPdfMagicHeader(@TempDir Path tempDir) throws IOException {
        Path validPdf = tempDir.resolve("valid.pdf");
        Files.write(validPdf, "%PDF-1.7\n%fake-body".getBytes(StandardCharsets.US_ASCII));
        validator.validateContent("pdf", validPdf);

        Path spoofedPdf = tempDir.resolve("spoofed.pdf");
        Files.writeString(spoofedPdf, "not a pdf payload", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> validator.validateContent("pdf", spoofedPdf))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("PDF");
    }

    @Test
    void validatesDocxZipStructureAndRejectsSpoofedOrTraversalZip(@TempDir Path tempDir) throws IOException {
        Path validDocx = tempDir.resolve("valid.docx");
        writeZip(validDocx, new String[][]{
                {"[Content_Types].xml", "<Types/>"},
                {"word/document.xml", "<w:document/>"}
        });
        validator.validateContent("docx", validDocx);

        Path plainZip = tempDir.resolve("plain.docx");
        writeZip(plainZip, new String[][]{
                {"hello.txt", "just a normal zip"}
        });
        assertThatThrownBy(() -> validator.validateContent("docx", plainZip))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Word (.docx)");

        Path traversalZip = tempDir.resolve("evil.docx");
        writeZip(traversalZip, new String[][]{
                {"[Content_Types].xml", "<Types/>"},
                {"../escape.xml", "bad"}
        });
        assertThatThrownBy(() -> validator.validateContent("docx", traversalZip))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("非法路径");

        Path notZip = tempDir.resolve("raw.docx");
        Files.writeString(notZip, "plain text pretending to be docx", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> validator.validateContent("docx", notZip))
                .isInstanceOf(ApiException.class);
    }

    private void writeZip(Path path, String[][] entries) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(path))) {
            for (String[] pair : entries) {
                zos.putNextEntry(new ZipEntry(pair[0]));
                zos.write(pair[1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
    }
}
