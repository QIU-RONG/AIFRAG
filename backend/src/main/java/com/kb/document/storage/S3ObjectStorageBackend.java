package com.kb.document.storage;

import com.kb.config.KbProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * S3-compatible object storage backend (MinIO / AWS S3 / OSS / R2) built on
 * JDK's {@link HttpClient} and {@link AwsV4Signer} with zero extra dependencies.
 */
public class S3ObjectStorageBackend implements ObjectStorageBackend {

    private static final Logger log = LoggerFactory.getLogger(S3ObjectStorageBackend.class);

    private final URI endpoint;
    private final String region;
    private final String bucket;
    private final String accessKey;
    private final String secretKey;
    private final String keyPrefix;
    private final boolean pathStyleAccess;
    private final boolean autoCreateBucket;
    private final Duration requestTimeout;
    private final Path tempDir;
    private final HttpClient httpClient;
    private final AtomicBoolean bucketVerified = new AtomicBoolean(false);

    public S3ObjectStorageBackend(KbProperties.Storage.S3 cfg, Path tempDir) {
        if (cfg.getEndpoint() == null || cfg.getEndpoint().isBlank()) {
            throw new IllegalArgumentException("kb.storage.s3.endpoint must be set when kb.storage.type=s3");
        }
        if (cfg.getBucket() == null || cfg.getBucket().isBlank()) {
            throw new IllegalArgumentException("kb.storage.s3.bucket must be set when kb.storage.type=s3");
        }
        if (cfg.getAccessKey() == null || cfg.getAccessKey().isBlank()
                || cfg.getSecretKey() == null || cfg.getSecretKey().isBlank()) {
            throw new IllegalArgumentException("kb.storage.s3.access-key and secret-key must be set when kb.storage.type=s3");
        }
        this.endpoint = URI.create(stripTrailingSlash(cfg.getEndpoint().trim()));
        this.region = (cfg.getRegion() == null || cfg.getRegion().isBlank()) ? "us-east-1" : cfg.getRegion().trim();
        this.bucket = cfg.getBucket().trim();
        this.accessKey = cfg.getAccessKey().trim();
        this.secretKey = cfg.getSecretKey().trim();
        this.keyPrefix = normalizePrefix(cfg.getKeyPrefix());
        this.pathStyleAccess = cfg.isPathStyleAccess();
        this.autoCreateBucket = cfg.isAutoCreateBucket();
        this.requestTimeout = Duration.ofMillis(Math.max(1000, cfg.getRequestTimeoutMs()));
        this.tempDir = tempDir.toAbsolutePath().normalize();
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(1000, cfg.getConnectTimeoutMs())))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    @Override
    public String type() {
        return "s3";
    }

    @Override
    public void init() {
        try {
            Files.createDirectories(tempDir);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot create S3 scratch temp directory: " + tempDir, e);
        }
        if (autoCreateBucket) {
            try {
                ensureBucketExists();
            } catch (Exception e) {
                log.warn("Deferred S3 bucket check/create for '{}' at {}: {}", bucket, endpoint, e.toString());
            }
        }
    }

    @Override
    public void put(String objectKey, Path sourceFile, String contentType) {
        String normalizedKey = sanitizeKey(objectKey);
        if (autoCreateBucket && !bucketVerified.get()) {
            ensureBucketExists();
        }
        try {
            String payloadSha256 = AwsV4Signer.sha256Hex(sourceFile);
            URI uri = buildObjectUri(normalizedKey);
            Map<String, String> extraHeaders = new LinkedHashMap<>();
            if (contentType != null && !contentType.isBlank()) {
                extraHeaders.put("content-type", contentType);
            }
            HttpRequest request = buildSignedRequest("PUT", uri, extraHeaders, payloadSha256,
                    HttpRequest.BodyPublishers.ofFile(sourceFile));
            HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("S3 PUT failed (" + response.statusCode() + "): "
                        + truncate(response.body()));
            }
            Files.deleteIfExists(sourceFile);
        } catch (IOException e) {
            throw new IllegalStateException("上传文件到对象存储失败: " + normalizedKey, e);
        }
    }

    @Override
    public ReadableObject openForRead(String objectKey) {
        String normalizedKey = sanitizeKey(objectKey);
        Path downloaded = null;
        try {
            Files.createDirectories(tempDir);
            downloaded = Files.createTempFile(tempDir, "s3-read-", ".tmp");
            URI uri = buildObjectUri(normalizedKey);
            HttpRequest request = buildSignedRequest("GET", uri, Map.of(), AwsV4Signer.EMPTY_PAYLOAD_SHA256,
                    HttpRequest.BodyPublishers.noBody());
            HttpResponse<Path> response = send(request, HttpResponse.BodyHandlers.ofFile(downloaded));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                deleteQuietly(downloaded);
                throw new IllegalStateException("S3 GET failed (" + response.statusCode() + ") for key: " + normalizedKey);
            }
            Path finalPath = downloaded;
            return new ReadableObject(finalPath, () -> deleteQuietly(finalPath));
        } catch (IOException e) {
            deleteQuietly(downloaded);
            throw new IllegalStateException("从对象存储下载文件失败: " + normalizedKey, e);
        } catch (RuntimeException e) {
            deleteQuietly(downloaded);
            throw e;
        }
    }

    @Override
    public void delete(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        String normalizedKey = sanitizeKey(objectKey);
        URI uri = buildObjectUri(normalizedKey);
        HttpRequest request = buildSignedRequest("DELETE", uri, Map.of(), AwsV4Signer.EMPTY_PAYLOAD_SHA256,
                HttpRequest.BodyPublishers.noBody());
        HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        int status = response.statusCode();
        if (status == 404 || (status >= 200 && status < 300)) {
            return;
        }
        throw new IllegalStateException("S3 DELETE failed (" + status + "): " + truncate(response.body()));
    }

    void ensureBucketExists() {
        URI bucketUri = buildBucketUri();
        HttpRequest head = buildSignedRequest("HEAD", bucketUri, Map.of(), AwsV4Signer.EMPTY_PAYLOAD_SHA256,
                HttpRequest.BodyPublishers.noBody());
        HttpResponse<Void> headResp = send(head, HttpResponse.BodyHandlers.discarding());
        if (headResp.statusCode() >= 200 && headResp.statusCode() < 300) {
            bucketVerified.set(true);
            return;
        }
        if (headResp.statusCode() != 404) {
            throw new IllegalStateException("S3 HEAD bucket failed (" + headResp.statusCode() + ")");
        }

        byte[] body = "us-east-1".equalsIgnoreCase(region)
                ? new byte[0]
                : ("<CreateBucketConfiguration xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">"
                + "<LocationConstraint>" + region + "</LocationConstraint></CreateBucketConfiguration>")
                .getBytes(StandardCharsets.UTF_8);
        String payloadSha = body.length == 0 ? AwsV4Signer.EMPTY_PAYLOAD_SHA256 : AwsV4Signer.sha256Hex(body);
        Map<String, String> headers = body.length == 0 ? Map.of() : Map.of("content-type", "application/xml");
        HttpRequest create = buildSignedRequest("PUT", bucketUri, headers, payloadSha,
                body.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
        HttpResponse<String> createResp = send(create, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        int code = createResp.statusCode();
        if ((code >= 200 && code < 300) || code == 409) {
            bucketVerified.set(true);
            log.info("S3 bucket '{}' is ready at {}", bucket, endpoint);
            return;
        }
        throw new IllegalStateException("S3 create bucket failed (" + code + "): " + truncate(createResp.body()));
    }

    URI buildBucketUri() {
        if (pathStyleAccess) {
            return URI.create(endpoint + "/" + AwsV4Signer.uriEncode(bucket, true));
        }
        return URI.create(virtualHostBase() + "/");
    }

    URI buildObjectUri(String objectKey) {
        String fullKey = keyPrefix.isEmpty() ? objectKey : keyPrefix + "/" + objectKey;
        String encodedKey = AwsV4Signer.uriEncode(fullKey, false);
        if (pathStyleAccess) {
            return URI.create(endpoint + "/" + AwsV4Signer.uriEncode(bucket, true) + "/" + encodedKey);
        }
        return URI.create(virtualHostBase() + "/" + encodedKey);
    }

    private String virtualHostBase() {
        String scheme = endpoint.getScheme();
        String host = bucket + "." + endpoint.getHost();
        int port = endpoint.getPort();
        String basePath = endpoint.getRawPath() == null ? "" : stripTrailingSlash(endpoint.getRawPath());
        return scheme + "://" + host + (port > 0 ? ":" + port : "") + basePath;
    }

    private HttpRequest buildSignedRequest(String method, URI uri, Map<String, String> extraHeaders,
                                           String payloadSha256, HttpRequest.BodyPublisher bodyPublisher) {
        Map<String, String> signedHeaders = AwsV4Signer.sign(
                method, uri, extraHeaders, payloadSha256, accessKey, secretKey, region, Instant.now());
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(requestTimeout)
                .method(method, bodyPublisher);
        if (extraHeaders != null) {
            extraHeaders.forEach(builder::header);
        }
        signedHeaders.forEach(builder::header);
        return builder.build();
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) {
        try {
            return httpClient.send(request, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("S3 请求被中断", e);
        } catch (IOException e) {
            throw new IllegalStateException("S3 请求失败: " + e.getMessage(), e);
        }
    }

    private String sanitizeKey(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            throw new IllegalArgumentException("objectKey is blank");
        }
        String normalized = objectKey.replace('\\', '/').replaceAll("^/+", "");
        if (normalized.isEmpty() || normalized.contains("..")) {
            throw new IllegalArgumentException("invalid objectKey: " + objectKey);
        }
        return normalized;
    }

    private String normalizePrefix(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return raw.trim().replace('\\', '/').replaceAll("^/+|/+$", "");
    }

    private String stripTrailingSlash(String value) {
        return value.replaceAll("/+$", "");
    }

    private void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
            // best-effort cleanup
        }
    }

    private String truncate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 300 ? s.substring(0, 300) : s;
    }
}
