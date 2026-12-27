package com.kb.document;

import com.kb.common.ApiException;
import com.kb.config.KbProperties;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class FileStorageService {

    private final Path root;
    private final Path tempDir;
    private final long maxFileBytes;

    public FileStorageService(KbProperties props) {
        this.root = Path.of(props.getStorage().getRoot()).toAbsolutePath().normalize();
        this.tempDir = root.resolve("tmp");
        this.maxFileBytes = props.getStorage().getMaxFileBytes();
    }

    @PostConstruct
    public void init() {
        try {
            Files.createDirectories(tempDir);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create storage directory: " + tempDir, e);
        }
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
     * Atomically moves a temp file into its final, server-generated location.
     */
    public String persist(TempFile temp, Long kbId, String ext) {
        try {
            Path dir = root.resolve("kb-" + kbId).normalize();
            ensureUnderRoot(dir);
            Files.createDirectories(dir);
            String finalName = UUID.randomUUID().toString().replace("-", "") + "." + ext;
            Path target = dir.resolve(finalName).normalize();
            ensureUnderRoot(target);
            try {
                Files.move(temp.path(), target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp.path(), target, StandardCopyOption.REPLACE_EXISTING);
            }
            return root.relativize(target).toString().replace('\\', '/');
        } catch (IOException e) {
            throw new IllegalStateException("保存文件失败", e);
        }
    }

    public String readText(String relativePath) {
        Path path = resolve(relativePath);
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取文档文件失败: " + relativePath, e);
        }
    }

    public void delete(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(resolve(relativePath));
        } catch (IOException e) {
            throw new IllegalStateException("删除文档文件失败: " + relativePath, e);
        }
    }

    public void deleteQuietly(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(resolve(relativePath));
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
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("storage path is blank");
        }
        Path path = root.resolve(relativePath).normalize();
        ensureUnderRoot(path);
        return path;
    }

    public Path getRoot() {
        return root;
    }

    private void ensureUnderRoot(Path path) {
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("storage path escapes root");
        }
    }

    public record TempFile(Path path, long size, String md5) {
    }
}
