package com.kb.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * All tunable knobs of the system. Every threshold in here is an evaluation
 * parameter, not a universal truth.
 */
@Data
@ConfigurationProperties(prefix = "kb")
public class KbProperties {

    private Auth auth = new Auth();
    private Storage storage = new Storage();
    private Ai ai = new Ai();
    private Document document = new Document();
    private Rag rag = new Rag();
    private Chat chat = new Chat();
    private Cors cors = new Cors();
    private Eval eval = new Eval();
    private Security security = new Security();

    @Data
    public static class Auth {
        private String jwtSecret = "";
        private long tokenTtlHours = 24;
        private String issuer = "aifrag";
    }

    @Data
    public static class Storage {
        /** local | s3 */
        private String type = "local";
        private String root = "./data/files";
        private long maxFileBytes = 10L * 1024 * 1024;
        private S3 s3 = new S3();

        @Data
        public static class S3 {
            private String endpoint = "";
            private String region = "us-east-1";
            private String bucket = "aifrag";
            private String accessKey = "";
            private String secretKey = "";
            private String keyPrefix = "";
            private boolean pathStyleAccess = true;
            private boolean autoCreateBucket = true;
            private int connectTimeoutMs = 10000;
            private int requestTimeoutMs = 60000;
        }
    }

    @Data
    public static class Ai {
        private String chatBaseUrl = "http://127.0.0.1:11434";
        private String chatApiKey = "ollama";
        private String chatModel = "qwen3.5:9b";
        private String embeddingBaseUrl = "http://127.0.0.1:11434";
        private String embeddingApiKey = "ollama";
        private String embeddingModel = "bge-m3:latest";
        private int embeddingDim = 1024;
        /**
         * Passed as OpenAI-compatible "reasoning_effort". "none" disables thinking
         * for Qwen/Ollama models; leave blank for providers that reject the field.
         */
        private String chatReasoningEffort = "none";
        private int connectTimeoutMs = 10000;
        private int chatReadTimeoutMs = 180000;
        private int embeddingReadTimeoutMs = 60000;
    }

    @Data
    public static class Document {
        private int maxRetries = 3;
        private int staleTaskTimeoutSeconds = 300;
        private int retryBackoffSeconds = 30;
        private int retryScanIntervalMs = 15000;
        private int workerCoreSize = 2;
        private int workerMaxSize = 2;
        private int workerQueueCapacity = 50;
        private int workerTimeoutSeconds = 600;
        private int pendingResubmitDelaySeconds = 10;
        private int maxPdfPages = 500;
        /** Set to false during multi-instance rolling restarts to avoid failing active peer streams. */
        private boolean startupFailGeneratingMessages = true;
        private Embedding embedding = new Embedding();
        private Chunk chunk = new Chunk();

        @Data
        public static class Embedding {
            private int batchSize = 32;
            private int maxBatchTokens = 6000;
            private int maxAttempts = 4;
            private long backoffMillis = 1000;
        }

        @Data
        public static class Chunk {
            private int parentTargetTokens = 1000;
            private int parentMaxTokens = 1200;
            private int childTargetTokens = 280;
            private int childMaxTokens = 350;
            private double childOverlapRatio = 0.12;
        }
    }

    @Data
    public static class Rag {
        private String retrievalMode = "hybrid";
        private boolean rewriteEnabled = true;
        private boolean keywordExtractionEnabled = true;
        private String keywordExtractionMode = "heuristic";
        private int vectorTopK = 20;
        private int keywordTopK = 20;
        private int fusionTopK = 15;
        private int hnswEfSearch = 100;
        private double pgTrgmThreshold = 0.30;
        private double vectorMinScore = 0.0;
        private Rerank rerank = new Rerank();
        private Evidence evidence = new Evidence();
        private int maxParents = 4;
        private int contextTokenBudget = 4000;
        private int promptTokenBudget = 6000;
        private int citationExcerptChars = 260;
        private String refusalText = "根据当前知识库中的资料，没有找到足够的相关依据来回答这个问题。";

        @Data
        public static class Rerank {
            private String url = "";
            private String apiKey = "";
            private String model = "";
            private int topN = 15;
            private int timeoutMillis = 10000;
        }

        @Data
        public static class Evidence {
            private String mode = "hybrid";
            private double vectorThreshold = 0.50;
            private double keywordThreshold = 0.50;
            private double rrfThreshold = 0.015;
            private double rerankThreshold = 0.30;
        }
    }

    @Data
    public static class Chat {
        private int windowSize = 12;
        private int maxOutputTokens = 1500;
        private double temperature = 0.2;
        private long sseTimeoutMs = 300000;
        private long heartbeatMs = 15000;
        private int maxQuestionChars = 4000;
        private long memoryTtlHours = 24;
        private boolean summaryEnabled = true;
        private int summaryTriggerMessages = 14;
        private int summaryRefreshInterval = 4;
        private int summaryMaxChars = 600;
    }

    @Data
    public static class Cors {
        private List<String> allowedOrigins = new ArrayList<>(List.of("http://localhost:5173", "http://127.0.0.1:5173"));
    }

    @Data
    public static class Eval {
        private boolean enabled = false;
    }

    @Data
    public static class Security {
        private RateLimit rateLimit = new RateLimit();

        @Data
        public static class RateLimit {
            private boolean enabled = true;
            private boolean trustProxyHeaders = false;
            private int windowSeconds = 60;
            private int authPerMinute = 30;
            private int chatPerMinute = 60;
            private int uploadPerMinute = 30;
            private int generalPerMinute = 300;
        }
    }
}
