package com.kb.document;

import com.kb.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

@Component
public class FileValidator {

    private static final Set<String> ALLOWED_EXT = Set.of("md", "markdown", "txt");

    public String normalizeFileName(String original) {
        if (original == null) {
            return "unnamed";
        }
        String name = original.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) {
            name = "unnamed";
        }
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }

    public String requireAllowedExt(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            throw ApiException.badRequest("仅支持 Markdown (.md/.markdown) 和纯文本 (.txt) 文件");
        }
        String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!ALLOWED_EXT.contains(ext)) {
            throw ApiException.badRequest("仅支持 Markdown (.md/.markdown) 和纯文本 (.txt) 文件");
        }
        return ext;
    }

    public String contentType(String ext) {
        return "md".equals(ext) || "markdown".equals(ext) ? "text/markdown" : "text/plain";
    }

    /**
     * Rejects binary payloads even if their extension claims to be text.
     */
    public void validateTextContent(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw ApiException.badRequest("文件不能为空");
        }
        for (byte b : bytes) {
            if (b == 0) {
                throw ApiException.badRequest("文件内容不是有效的 UTF-8 文本");
            }
        }
        String text;
        try {
            var decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            text = decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw ApiException.badRequest("文件内容不是有效的 UTF-8 文本");
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 && c != '\n' && c != '\r' && c != '\t' && c != '\f') {
                throw ApiException.badRequest("文件内容不是有效的 UTF-8 文本");
            }
        }
        if (text.isBlank()) {
            throw ApiException.badRequest("文件内容为空");
        }
    }
}
