package com.kb.rag.model;

import java.util.List;

public record ContextPassage(int index, Long docId, String docName, List<String> headingPath,
                             String content, int tokenCount) {
}
