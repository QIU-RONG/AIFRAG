package com.kb.document.storage;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Local filesystem implementation of {@link ObjectStorageBackend}.
 */
public class LocalObjectStorageBackend implements ObjectStorageBackend {

    private final Path root;

    public LocalObjectStorageBackend(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public String type() {
        return "local";
    }

    @Override
    public void init() {
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create local storage directory: " + root, e);
        }
    }

    @Override
    public void put(String objectKey, Path sourceFile, String contentType) {
        try {
            Path target = resolve(objectKey);
            Path parent = target.getParent();
            if (parent != null) {
                ensureUnderRoot(parent);
                Files.createDirectories(parent);
            }
            try {
                Files.move(sourceFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(sourceFile, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new IllegalStateException("保存文件失败: " + objectKey, e);
        }
    }

    @Override
    public ReadableObject openForRead(String objectKey) {
        Path path = resolve(objectKey);
        return new ReadableObject(path, () -> {});
    }

    @Override
    public void delete(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(resolve(objectKey));
        } catch (IOException e) {
            throw new IllegalStateException("删除文档文件失败: " + objectKey, e);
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

    private void ensureUnderRoot(Path path) {
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("storage path escapes root");
        }
    }
}
