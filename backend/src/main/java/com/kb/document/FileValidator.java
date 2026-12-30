package com.kb.document;

import com.kb.common.ApiException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Component
public class FileValidator {

    private static final Set<String> ALLOWED_EXT = Set.of("md", "markdown", "txt", "pdf", "docx");
    private static final int MAX_DOCX_ENTRIES = 5000;
    private static final long MAX_DOCX_UNCOMPRESSED_BYTES = 100L * 1024 * 1024;
    private static final byte[] PDF_MAGIC = "%PDF-".getBytes(StandardCharsets.US_ASCII);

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
            throw ApiException.badRequest("仅支持 Markdown (.md/.markdown)、纯文本 (.txt)、PDF (.pdf) 和 Word (.docx) 文件");
        }
        String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        if ("doc".equals(ext)) {
            throw ApiException.badRequest("暂不支持旧版 Word (.doc) 格式，请另存为 .docx 后上传");
        }
        if (!ALLOWED_EXT.contains(ext)) {
            throw ApiException.badRequest("仅支持 Markdown (.md/.markdown)、纯文本 (.txt)、PDF (.pdf) 和 Word (.docx) 文件");
        }
        return ext;
    }

    public String contentType(String ext) {
        return switch (ext) {
            case "md", "markdown" -> "text/markdown";
            case "pdf" -> "application/pdf";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            default -> "text/plain";
        };
    }

    /**
     * Dispatches format-specific content validation (UTF-8 text check, PDF magic
     * header check, or DOCX ZIP structure and zip-bomb safety check).
     */
    public void validateContent(String ext, Path filePath) throws IOException {
        String normalized = ext == null ? "" : ext.toLowerCase(Locale.ROOT);
        switch (normalized) {
            case "md", "markdown", "txt" -> validateTextContent(Files.readAllBytes(filePath));
            case "pdf" -> validatePdfContent(filePath);
            case "docx" -> validateDocxContent(filePath);
            default -> throw ApiException.badRequest("不支持的文件类型: " + ext);
        }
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

    private void validatePdfContent(Path filePath) throws IOException {
        long size = Files.size(filePath);
        if (size < PDF_MAGIC.length) {
            throw ApiException.badRequest("文件不是有效的 PDF 文档");
        }
        byte[] head = new byte[(int) Math.min(1024, size)];
        int read;
        try (InputStream in = Files.newInputStream(filePath)) {
            read = in.readNBytes(head, 0, head.length);
        }
        if (indexOf(head, read, PDF_MAGIC) < 0) {
            throw ApiException.badRequest("文件不是有效的 PDF 文档");
        }
    }

    private void validateDocxContent(Path filePath) throws IOException {
        long size = Files.size(filePath);
        if (size < 4) {
            throw ApiException.badRequest("文件不是有效的 Word (.docx) 文档");
        }
        byte[] magic = new byte[4];
        try (InputStream in = Files.newInputStream(filePath)) {
            if (in.readNBytes(magic, 0, 4) < 4
                    || magic[0] != 0x50 || magic[1] != 0x4B || magic[2] != 0x03 || magic[3] != 0x04) {
                throw ApiException.badRequest("文件不是有效的 Word (.docx) 文档");
            }
        }
        boolean hasContentTypes = false;
        boolean hasDocumentXml = false;
        int entries = 0;
        long totalUncompressed = 0;
        byte[] buffer = new byte[8192];
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(filePath))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_DOCX_ENTRIES) {
                    throw ApiException.badRequest("DOCX 文件结构异常（条目过多）");
                }
                String name = entry.getName();
                if (name == null || name.isBlank() || name.startsWith("/") || name.startsWith("\\")
                        || name.contains("..")) {
                    throw ApiException.badRequest("DOCX 文件包含非法路径");
                }
                String lower = name.replace('\\', '/').toLowerCase(Locale.ROOT);
                if ("[content_types].xml".equals(lower)) {
                    hasContentTypes = true;
                } else if ("word/document.xml".equals(lower)) {
                    hasDocumentXml = true;
                }
                int n;
                while ((n = zis.read(buffer)) != -1) {
                    totalUncompressed += n;
                    if (totalUncompressed > MAX_DOCX_UNCOMPRESSED_BYTES) {
                        throw ApiException.badRequest("DOCX 解压后体积超过安全上限");
                    }
                }
                zis.closeEntry();
            }
        } catch (ApiException e) {
            throw e;
        } catch (IOException | IllegalArgumentException e) {
            throw ApiException.badRequest("文件不是有效的 Word (.docx) 文档");
        }
        if (!hasContentTypes || !hasDocumentXml) {
            throw ApiException.badRequest("文件不是有效的 Word (.docx) 文档");
        }
    }

    private int indexOf(byte[] haystack, int length, byte[] needle) {
        outer:
        for (int i = 0; i <= length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
