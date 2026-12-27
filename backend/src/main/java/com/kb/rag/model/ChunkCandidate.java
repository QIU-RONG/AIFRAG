package com.kb.rag.model;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.Data;

@Data
public class ChunkCandidate {
    @JsonSerialize(using = ToStringSerializer.class)
    private Long chunkId;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long kbId;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long docId;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long parentChunkId;
    private String content;
    private JsonNode metadata;
    private Double vecScore;
    private Double kwScore;
    private Double rrfScore;
    private Double rerankScore;
    private Integer rerankRank;
    private Integer vecRank;
    private Integer kwRank;
}
