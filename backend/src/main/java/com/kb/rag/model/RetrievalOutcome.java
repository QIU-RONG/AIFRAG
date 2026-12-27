package com.kb.rag.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

@Data
public class RetrievalOutcome {
    private String originalQuestion;
    private String rewrittenQuery;
    private List<String> keywords = new ArrayList<>();
    private String requestedMode;
    private String effectiveMode;
    private String evidenceMode;
    private boolean rerankApplied;
    private boolean refused;
    private String refusalReason;
    private List<ChunkCandidate> candidates = new ArrayList<>();
    private List<ChunkCandidate> dedupedCandidates = new ArrayList<>();
    private List<ContextPassage> passages = new ArrayList<>();
    private List<Citation> citations = new ArrayList<>();
    private long retrievalMs;
}
