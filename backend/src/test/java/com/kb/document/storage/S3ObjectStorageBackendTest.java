package com.kb.document.storage;

import com.kb.config.KbProperties;
import com.kb.document.FileStorageService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class S3ObjectStorageBackendTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private final Set<String> buckets = ConcurrentHashMap.newKeySet();
    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private final AtomicReference<String> lastAuthHeader = new AtomicReference<>();
    private final AtomicReference<String> lastContentType = new AtomicReference<>();
    private String endpoint;

    @BeforeEach
    void startFakeS3() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopFakeS3() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth != null) {
                lastAuthHeader.set(auth);
            }
            if (auth == null || !auth.startsWith("AWS4-HMAC-SHA256 ")) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            String trimmed = path.replaceAll("^/+|/+$", "");
            int slash = trimmed.indexOf('/');
            if (slash < 0) {
                // Bucket operation: HEAD or PUT /{bucket}
                if ("HEAD".equals(method)) {
                    exchange.sendResponseHeaders(buckets.contains(trimmed) ? 200 : 404, -1);
                } else if ("PUT".equals(method)) {
                    exchange.getRequestBody().readAllBytes();
                    buckets.add(trimmed);
                    exchange.sendResponseHeaders(200, -1);
                } else {
                    exchange.sendResponseHeaders(405, -1);
                }
                return;
            }
            String bucket = trimmed.substring(0, slash);
            if (!buckets.contains(bucket)) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if ("PUT".equals(method)) {
                byte[] body = exchange.getRequestBody().readAllBytes();
                lastContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
                objects.put(trimmed, body);
                exchange.sendResponseHeaders(200, -1);
            } else if ("GET".equals(method)) {
                byte[] body = objects.get(trimmed);
                if (body == null) {
                    exchange.sendResponseHeaders(404, -1);
                    return;
                }
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } else if ("DELETE".equals(method)) {
                objects.remove(trimmed);
                exchange.sendResponseHeaders(204, -1);
            } else {
                exchange.sendResponseHeaders(405, -1);
            }
        }
    }

    @Test
    void fullLifecycleWithAutoBucketCreationUploadReadTempCleanupAndIdempotentDelete() throws Exception {
        KbProperties props = new KbProperties();
        props.getStorage().setType("s3");
        props.getStorage().setRoot(tempDir.toString());
        props.getStorage().getS3().setEndpoint(endpoint);
        props.getStorage().getS3().setBucket("aifrag-test");
        props.getStorage().getS3().setRegion("us-east-1");
        props.getStorage().getS3().setAccessKey("minio-ak");
        props.getStorage().getS3().setSecretKey("minio-sk");
        props.getStorage().getS3().setKeyPrefix("docs");
        props.getStorage().getS3().setPathStyleAccess(true);
        props.getStorage().getS3().setAutoCreateBucket(true);

        FileStorageService service = new FileStorageService(props);
        service.init();

        assertThat(service.getBackendType()).isEqualTo("s3");
        assertThat(buckets).contains("aifrag-test");

        byte[] content = "# 标题\n\n测试对象存储 S3 内容".getBytes(StandardCharsets.UTF_8);
        FileStorageService.TempFile temp = service.writeTemp(new ByteArrayInputStream(content));
        Path uploadTempPath = temp.path();

        String key = service.persist(temp, 7L, "md", "text/markdown; charset=utf-8");
        assertThat(key).startsWith("kb-7/").endsWith(".md");
        assertThat(Files.exists(uploadTempPath)).isFalse();
        assertThat(objects).containsKey("aifrag-test/docs/" + key);
        assertThat(lastContentType.get()).isEqualTo("text/markdown; charset=utf-8");
        assertThat(lastAuthHeader.get()).contains("Credential=minio-ak/");

        // Reading downloads to a managed temp file and deletes it on close
        Path downloadedPath;
        try (ObjectStorageBackend.ReadableObject readable = service.openForRead(key)) {
            downloadedPath = readable.path();
            assertThat(Files.exists(downloadedPath)).isTrue();
            assertThat(Files.readString(downloadedPath, StandardCharsets.UTF_8)).contains("测试对象存储 S3 内容");
        }
        assertThat(Files.exists(downloadedPath)).isFalse();

        // readText also works transparently over S3
        assertThat(service.readText(key)).contains("测试对象存储 S3 内容");

        // Deleting removes object and repeated delete is idempotent
        service.delete(key);
        assertThat(objects).doesNotContainKey("aifrag-test/docs/" + key);
        service.delete(key);
    }

    @Test
    void supportsVirtualHostStyleUrisAndRejectsTraversalKeys() {
        KbProperties.Storage.S3 cfg = new KbProperties.Storage.S3();
        cfg.setEndpoint("https://oss-cn-hangzhou.aliyuncs.com");
        cfg.setBucket("my-kb-bucket");
        cfg.setRegion("cn-hangzhou");
        cfg.setAccessKey("ak");
        cfg.setSecretKey("sk");
        cfg.setKeyPrefix("/prod/aifrag/");
        cfg.setPathStyleAccess(false);

        S3ObjectStorageBackend backend = new S3ObjectStorageBackend(cfg, tempDir);
        assertThat(backend.buildBucketUri().toString()).isEqualTo("https://my-kb-bucket.oss-cn-hangzhou.aliyuncs.com/");
        assertThat(backend.buildObjectUri("kb-1/abc.pdf").toString())
                .isEqualTo("https://my-kb-bucket.oss-cn-hangzhou.aliyuncs.com/prod/aifrag/kb-1/abc.pdf");

        assertThatThrownBy(() -> backend.openForRead("../secret.txt"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
