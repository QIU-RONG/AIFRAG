package com.kb.document.storage;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Pure-JDK AWS Signature Version 4 signer for S3-compatible object storage
 * (MinIO, AWS S3, Alibaba Cloud OSS S3 endpoint, Cloudflare R2).
 */
public final class AwsV4Signer {

    public static final String EMPTY_PAYLOAD_SHA256 =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private static final String SERVICE = "s3";
    private static final String ALGORITHM = "AWS4-HMAC-SHA256";
    private static final DateTimeFormatter AMZ_DATE_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter DATE_STAMP_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private AwsV4Signer() {
    }

    public static Map<String, String> sign(String method, URI uri, Map<String, String> extraHeaders,
                                           String payloadSha256, String accessKey, String secretKey,
                                           String region, Instant timestamp) {
        String amzDate = AMZ_DATE_FMT.format(timestamp);
        String dateStamp = DATE_STAMP_FMT.format(timestamp);
        String payloadHash = (payloadSha256 == null || payloadSha256.isBlank())
                ? EMPTY_PAYLOAD_SHA256 : payloadSha256.toLowerCase(Locale.ROOT);

        TreeMap<String, String> canonicalHeaders = new TreeMap<>();
        canonicalHeaders.put("host", formatHostHeader(uri));
        canonicalHeaders.put("x-amz-content-sha256", payloadHash);
        canonicalHeaders.put("x-amz-date", amzDate);
        if (extraHeaders != null) {
            for (Map.Entry<String, String> entry : extraHeaders.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    canonicalHeaders.put(entry.getKey().toLowerCase(Locale.ROOT).trim(),
                            normalizeHeaderValue(entry.getValue()));
                }
            }
        }

        StringBuilder canonicalHeaderStr = new StringBuilder();
        StringBuilder signedHeadersStr = new StringBuilder();
        for (Map.Entry<String, String> entry : canonicalHeaders.entrySet()) {
            canonicalHeaderStr.append(entry.getKey()).append(':').append(entry.getValue()).append('\n');
            if (!signedHeadersStr.isEmpty()) {
                signedHeadersStr.append(';');
            }
            signedHeadersStr.append(entry.getKey());
        }

        String canonicalUri = canonicalizeUri(uri.getRawPath());
        String canonicalQuery = canonicalizeQuery(uri.getRawQuery());
        String canonicalRequest = method.toUpperCase(Locale.ROOT) + '\n'
                + canonicalUri + '\n'
                + canonicalQuery + '\n'
                + canonicalHeaderStr + '\n'
                + signedHeadersStr + '\n'
                + payloadHash;

        String credentialScope = dateStamp + "/" + region + "/" + SERVICE + "/aws4_request";
        String stringToSign = ALGORITHM + '\n'
                + amzDate + '\n'
                + credentialScope + '\n'
                + sha256Hex(canonicalRequest.getBytes(StandardCharsets.UTF_8));

        byte[] signingKey = deriveSigningKey(secretKey, dateStamp, region);
        String signature = HexFormat.of().formatHex(hmacSha256(signingKey, stringToSign));

        String authorization = ALGORITHM
                + " Credential=" + accessKey + "/" + credentialScope
                + ", SignedHeaders=" + signedHeadersStr
                + ", Signature=" + signature;

        Map<String, String> result = new LinkedHashMap<>();
        result.put("x-amz-date", amzDate);
        result.put("x-amz-content-sha256", payloadHash);
        result.put("Authorization", authorization);
        return result;
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String sha256Hex(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            try (InputStream in = Files.newInputStream(file)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    md.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    public static String uriEncode(String value, boolean encodeSlash) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int ch = b & 0xFF;
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-' || ch == '~' || ch == '.') {
                sb.append((char) ch);
            } else if (ch == '/' && !encodeSlash) {
                sb.append('/');
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit((ch >> 4) & 0xF, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(ch & 0xF, 16)));
            }
        }
        return sb.toString();
    }

    static String formatHostHeader(URI uri) {
        String host = uri.getHost();
        int port = uri.getPort();
        if (port == -1
                || ("http".equalsIgnoreCase(uri.getScheme()) && port == 80)
                || ("https".equalsIgnoreCase(uri.getScheme()) && port == 443)) {
            return host;
        }
        return host + ":" + port;
    }

    private static String canonicalizeUri(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "/";
        }
        // Raw path from URI is already percent-encoded; normalize percent-escapes to uppercase.
        StringBuilder sb = new StringBuilder(rawPath.length());
        for (int i = 0; i < rawPath.length(); i++) {
            char c = rawPath.charAt(i);
            if (c == '%' && i + 2 < rawPath.length()) {
                sb.append('%')
                        .append(Character.toUpperCase(rawPath.charAt(i + 1)))
                        .append(Character.toUpperCase(rawPath.charAt(i + 2)));
                i += 2;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String canonicalizeQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) {
            return "";
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq < 0) {
                sorted.put(pair, "");
            } else {
                sorted.put(pair.substring(0, eq), pair.substring(eq + 1));
            }
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sb.toString();
    }

    private static String normalizeHeaderValue(String value) {
        return value.trim().replaceAll("\\s+", " ");
    }

    private static byte[] deriveSigningKey(String secretKey, String dateStamp, String region) {
        byte[] kSecret = ("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8);
        byte[] kDate = hmacSha256(kSecret, dateStamp);
        byte[] kRegion = hmacSha256(kDate, region);
        byte[] kService = hmacSha256(kRegion, SERVICE);
        return hmacSha256(kService, "aws4_request");
    }

    private static byte[] hmacSha256(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }
}
