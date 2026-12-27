package com.kb.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kb.config.KbProperties;
import com.kb.rag.model.ChunkCandidate;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RerankServiceTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private int start(String path, int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return server.getAddress().getPort();
    }

    private List<ChunkCandidate> candidates() {
        List<ChunkCandidate> list = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ChunkCandidate c = new ChunkCandidate();
            c.setChunkId((long) i);
            c.setContent("doc" + i);
            c.setRrfScore(0.1 - i * 0.01);
            list.add(c);
        }
        return list;
    }

    @Test
    void reordersCandidatesAndSetsRerankScores() throws Exception {
        int port = start("/rerank", 200,
                "{\"results\":[{\"index\":2,\"relevance_score\":0.9},{\"index\":0,\"relevance_score\":0.4}]}");
        KbProperties props = new KbProperties();
        props.getRag().getRerank().setUrl("http://127.0.0.1:" + port + "/rerank");
        props.getRag().getRerank().setModel("bge-reranker");
        props.getRag().getRerank().setTimeoutMillis(3000);
        RerankService service = new RerankService(props, new ObjectMapper());
        List<ChunkCandidate> list = candidates();
        assertThat(service.isConfigured()).isTrue();
        assertThat(service.apply("query", list)).isTrue();
        assertThat(list).extracting(ChunkCandidate::getChunkId).containsExactly(2L, 0L, 1L);
        assertThat(list.get(0).getRerankScore()).isEqualTo(0.9);
        assertThat(list.get(0).getRerankRank()).isEqualTo(1);
        assertThat(list.get(2).getRerankScore()).isNull();
    }

    @Test
    void failureOrMissingConfigurationKeepsRrfOrder() throws Exception {
        KbProperties props = new KbProperties();
        RerankService unconfigured = new RerankService(props, new ObjectMapper());
        List<ChunkCandidate> list = candidates();
        assertThat(unconfigured.apply("query", list)).isFalse();
        assertThat(list).extracting(ChunkCandidate::getChunkId).containsExactly(0L, 1L, 2L);

        int port = start("/fail", 500, "error");
        props.getRag().getRerank().setUrl("http://127.0.0.1:" + port + "/fail");
        props.getRag().getRerank().setTimeoutMillis(3000);
        RerankService failing = new RerankService(props, new ObjectMapper());
        assertThat(failing.apply("query", list)).isFalse();
        assertThat(list).extracting(ChunkCandidate::getChunkId).containsExactly(0L, 1L, 2L);
    }
}
