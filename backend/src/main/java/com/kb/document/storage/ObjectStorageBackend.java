package com.kb.document.storage;

import java.nio.file.Path;

/**
 * Pluggable object storage backend for uploaded knowledge base documents.
 */
public interface ObjectStorageBackend {

    String type();

    default void init() {
    }

    /**
     * Stores {@code sourceFile} under {@code objectKey}. Implementations may move or
     * upload the temp file and are responsible for cleaning up {@code sourceFile} on success.
     */
    void put(String objectKey, Path sourceFile, String contentType);

    /**
     * Returns a readable local path handle. For remote backends (S3/MinIO), the object
     * is downloaded to a temporary file that is deleted when {@link ReadableObject#close()} runs.
     */
    ReadableObject openForRead(String objectKey);

    /**
     * Deletes the object if present. Missing objects are treated as a no-op.
     */
    void delete(String objectKey);

    record ReadableObject(Path path, Runnable closer) implements AutoCloseable {
        @Override
        public void close() {
            if (closer != null) {
                closer.run();
            }
        }
    }
}
