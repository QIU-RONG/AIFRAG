package com.kb.document;

import com.kb.common.ApiException;
import com.kb.config.KbProperties;
import com.kb.document.storage.LocalObjectStorageBackend;
import com.kb.document.storage.ObjectStorageBackend;
import com.kb.document.storage.S3ObjectStorageBackend;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Service
public class FileStorageService {

    private static final Logger log = LoggerFactory.getLogger(FileStorageService.class);

    private final Path root;
    private final Path tempDir;
    private final long maxFileBytes;
    private final ObjectStorageBackend backend;

    public FileStorageService(KbProperties props) {
        KbProperties.Storage storage = props.getStorage();
        this.root = Path.of(storage.getRoot()).toAbsolutePath().normalize();
        this.tempDir = root.resolve("tmp");
        this.maxFileBytes = storage.getMaxFileBytes();
        this.backend = createBackend(storage, root, tempDir);
    }

    private static ObjectStorageBackend createBackend(KbProperties.Storage storage, Path root, Path tempDir) {
        String type = storage.getType() == null ? "local" : storage.getType().trim().toLowerCase(Locale.ROOT);
        return switch (type) {
            case "local", "" -> new LocalObjectStorageBackend(root);
            case "s3", "minio", "oss" -> new S3ObjectStorageBackend(storage.getS3(), tempDir);
            default -> throw new IllegalArgumentException("Unsupported kb.storage.type: " + storage.getType());
        };
    }

    @PostConstruct
    public void init() {
        try {
            Files.createDirectories(tempDir);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create storage temp directory: " + tempDir, e);
        }
        backend.init();
        log.info("FileStorageService initialized with backend={}", backend.type());
    }

    public String getBackendType() {
        return backend.type();
    }

    public long getMaxFileBytes() {
        return maxFileBytes;
    }

    /**
     * Streams the upload into a temp file while computing MD5 and enforcing the size limit.
     */
    public TempFile writeTemp(InputStream in) {
        Path temp = null;
        try {
            Files.createDirectories(tempDir);
            temp = Files.createTempFile(tempDir, "upload-", ".tmp");
            MessageDigest digest = MessageDigest.getInstance("MD5");
            long total = 0;
            try (OutputStream out = Files.newOutputStream(temp)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    total += read;
                    if (total > maxFileBytes) {
                        throw new ApiException(org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE,
                                "文件超过大小限制（最大 " + maxFileBytes + " 字节）");
                    }
                    digest.update(buffer, 0, read);
                    out.write(buffer, 0, read);
                }
            }
            if (total == 0) {
                throw ApiException.badRequest("文件不能为空");
            }
            return new TempFile(temp, total, HexFormat.of().formatHex(digest.digest()));
        } catch (ApiException e) {
            deleteQuietly(temp);
            throw e;
        } catch (IOException | NoSuchAlgorithmException e) {
            deleteQuietly(temp);
            throw new IllegalStateException("写入临时文件失败", e);
        }
    }

    /**
     * Persists a temp file into its final, server-generated key using the configured backend.
     */
    public String persist(TempFile temp, Long kbId, String ext) {
        return persist(temp, kbId, ext, "application/octet-stream");
    }

    public String persist(TempFile temp, Long kbId, String ext, String contentType) {
        String key = "kb-" + kbId + "/" + UUID.randomUUID().toString().replace("-", "") + "." + ext;
        backend.put(key, temp.path(), contentType);
        return key;
    }

    public ObjectStorageBackend.ReadableObject openForRead(String storagePath) {
        return backend.openForRead(storagePath);
    }

    public String readText(String relativePath) {
        try (ObjectStorageBackend.ReadableObject readable = openForRead(relativePath)) {
            return Files.readString(readable.path(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取文档文件失败: " + relativePath, e);
        }
    }

    public void delete(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return;
        }
        backend.delete(relativePath);
    }

    public void deleteQuietly(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return;
        }
        try {
            backend.delete(relativePath);
        } catch (Exception ignored) {
            // best-effort cleanup
        }
    }

    public void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
            // best-effort cleanup
        }
    }

    public Path resolve(String relativePath) {
        if (backend instanceof LocalObjectStorageBackend local) {
            return local.resolve(relativePath);
        }
        throw new UnsupportedOperationException("resolve() is only supported for local storage; use openForRead()");
    }

    public Path getRoot() {
        return root;
    }

    public record TempFile(Path path, long size, String md5) {
    }
}
