package com.kb.document;

import com.kb.common.ApiException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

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
    }

    @Test
    void rejectsUnsupportedExtensions() {
        assertThatThrownBy(() -> validator.requireAllowedExt("run.exe")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> validator.requireAllowedExt("noext")).isInstanceOf(ApiException.class);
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
}
