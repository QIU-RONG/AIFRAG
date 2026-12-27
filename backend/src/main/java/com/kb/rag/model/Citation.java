package com.kb.rag.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.util.List;

/**
 * Citation snapshot stored on the assistant message. It keeps the matched child
 * excerpt plus the parent location; sourceDeleted is overlaid at read time.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class Citation {
    private int index;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long docId;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long kbId;
    private String docName;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long chunkId;
    @JsonSerialize(using = ToStringSerializer.class)
    private Long parentChunkId;
    private String excerpt;
    private List<String> headingPath;
    private Integer parentTokenCount;
    private Double vecScore;
    private Double kwScore;
    private Double rrfScore;
    private Double rerankScore;
    private Boolean sourceDeleted;
}
