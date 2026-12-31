package com.kb.document.storage;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AwsV4SignerTest {

    /**
     * Matches the official AWS S3 SigV4 "GET Object" reference test vector:
     * https://docs.aws.amazon.com/AmazonS3/latest/API/sig-v4-header-based-auth.html
     */
    @Test
    void matchesOfficialAwsS3GetObjectTestVector() {
        URI uri = URI.create("https://examplebucket.s3.amazonaws.com/test.txt");
        Map<String, String> headers = AwsV4Signer.sign(
                "GET",
                uri,
                Map.of("Range", "bytes=0-9"),
                AwsV4Signer.EMPTY_PAYLOAD_SHA256,
                "AKIAIOSFODNN7EXAMPLE",
                "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
                "us-east-1",
                Instant.parse("2013-05-24T00:00:00Z"));

        assertThat(headers.get("x-amz-date")).isEqualTo("20130524T000000Z");
        assertThat(headers.get("x-amz-content-sha256")).isEqualTo(AwsV4Signer.EMPTY_PAYLOAD_SHA256);
        assertThat(headers.get("Authorization")).isEqualTo(
                "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, "
                        + "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, "
                        + "Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41");
    }

    @Test
    void matchesOfficialAwsS3PutObjectTestVector() {
        URI uri = URI.create("https://examplebucket.s3.amazonaws.com/test%24file.text");
        String payloadSha = AwsV4Signer.sha256Hex("Welcome to Amazon S3.".getBytes(StandardCharsets.UTF_8));
        Map<String, String> headers = AwsV4Signer.sign(
                "PUT",
                uri,
                Map.of(
                        "Date", "Fri, 24 May 2013 00:00:00 GMT",
                        "x-amz-storage-class", "REDUCED_REDUNDANCY"),
                payloadSha,
                "AKIAIOSFODNN7EXAMPLE",
                "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
                "us-east-1",
                Instant.parse("2013-05-24T00:00:00Z"));

        assertThat(headers.get("Authorization")).isEqualTo(
                "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, "
                        + "SignedHeaders=date;host;x-amz-content-sha256;x-amz-date;x-amz-storage-class, "
                        + "Signature=98ad721746da40c64f1a55b78f14c238d841ea1380cd77a1b5971af0ece108bd");
    }

    @Test
    void uriEncodesSpecialCharsWhilePreservingSlashesWhenRequested() {
        assertThat(AwsV4Signer.uriEncode("kb-1/hello world+测试.md", false))
                .isEqualTo("kb-1/hello%20world%2B%E6%B5%8B%E8%AF%95.md");
        assertThat(AwsV4Signer.uriEncode("a/b", true)).isEqualTo("a%2Fb");
    }
}
