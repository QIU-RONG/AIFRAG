package com.kb.document;

import com.kb.config.KbProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Structure-aware Markdown chunking with parent/child chunks.
 * Markdown headings define sections and heading paths; other formats (and
 * Markdown without headings) degrade to paragraph/sentence splitting.
 */
@Component
public class DocumentChunker {

    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*#*\\s*$");
    private static final Pattern FENCE_OPEN = Pattern.compile("^\\s{0,3}(`{3,}|~{3,}).*$");
    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("\\n\\s*\\n");

    private final TokenEstimator estimator;
    private final KbProperties props;

    public DocumentChunker(TokenEstimator estimator, KbProperties props) {
        this.estimator = estimator;
        this.props = props;
    }

    public List<ParentDraft> chunk(String fileExt, String text) {
        return chunkSections(parseToSections(fileExt, text));
    }

    public List<Section> parseToSections(String fileExt, String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.startsWith("\uFEFF")) {
            normalized = normalized.substring(1);
        }
        boolean markdown = fileExt != null && (fileExt.equalsIgnoreCase("md") || fileExt.equalsIgnoreCase("markdown"));
        return markdown ? parseMarkdown(normalized)
                : List.of(new Section(List.of(), normalized.trim()));
    }

    public List<ParentDraft> chunkSections(List<Section> sections) {
        if (sections == null || sections.isEmpty()) {
            return List.of();
        }

        KbProperties.Document.Chunk chunkCfg = props.getDocument().getChunk();
        int parentTarget = Math.max(100, chunkCfg.getParentTargetTokens());
        int parentMax = Math.max(parentTarget, chunkCfg.getParentMaxTokens());
        int childTarget = Math.max(40, chunkCfg.getChildTargetTokens());
        int childMax = Math.max(childTarget, chunkCfg.getChildMaxTokens());
        double overlapRatio = Math.max(0.0, Math.min(0.5, chunkCfg.getChildOverlapRatio()));

        List<ParentDraft> result = new ArrayList<>();
        for (Section section : sections) {
            if (section.body().isBlank()) {
                continue;
            }
            String parentPrefix = buildPrefix(section.headingPath(), parentMax / 4);
            int prefixTokens = estimator.estimate(parentPrefix);
            int parentBodyBudget = Math.max(80, parentMax - prefixTokens - 1);
            int parentBodyTarget = Math.min(parentBodyBudget, Math.max(80, parentTarget - prefixTokens - 1));
            List<String> units = splitOversized(section.body(), parentBodyBudget);
            List<String> parentBodies = packUnits(units, parentBodyBudget, parentBodyTarget);
            for (String parentBody : parentBodies) {
                if (parentBody.isBlank()) {
                    continue;
                }
                String parentContent = parentPrefix.isEmpty() ? parentBody : parentPrefix + "\n" + parentBody;
                int parentTokens = estimator.estimate(parentContent);
                List<ChildDraft> children = splitChildren(section.headingPath(), parentBody,
                        childTarget, childMax, overlapRatio);
                if (!children.isEmpty()) {
                    result.add(new ParentDraft(List.copyOf(section.headingPath()), parentContent, parentTokens, children));
                }
            }
        }
        return result;
    }

    private String buildPrefix(List<String> headingPath, int maxTokens) {
        if (headingPath == null || headingPath.isEmpty()) {
            return "";
        }
        String joined = String.join(" > ", headingPath);
        if (estimator.estimate(joined) > maxTokens) {
            joined = estimator.truncateToTokens(joined, maxTokens);
        }
        return joined;
    }

    private List<Section> parseMarkdown(String text) {
        List<Section> sections = new ArrayList<>();
        Deque<Heading> stack = new ArrayDeque<>();
        StringBuilder body = new StringBuilder();
        String fenceChar = null;
        int fenceLen = 0;

        String[] lines = text.split("\n", -1);
        for (String line : lines) {
            if (fenceChar != null) {
                body.append(line).append('\n');
                String trimmed = line.stripLeading();
                int run = 0;
                while (run < trimmed.length() && trimmed.charAt(run) == fenceChar.charAt(0)) {
                    run++;
                }
                if (run >= fenceLen && trimmed.substring(run).isBlank()) {
                    fenceChar = null;
                    fenceLen = 0;
                }
                continue;
            }
            Matcher fence = FENCE_OPEN.matcher(line);
            if (fence.matches()) {
                String marker = fence.group(1);
                fenceChar = marker.substring(0, 1);
                fenceLen = marker.length();
                body.append(line).append('\n');
                continue;
            }
            Matcher heading = HEADING.matcher(line);
            if (heading.matches()) {
                flushSection(sections, stack, body);
                int level = heading.group(1).length();
                String title = heading.group(2).trim();
                while (!stack.isEmpty() && stack.peekLast().level >= level) {
                    stack.removeLast();
                }
                stack.addLast(new Heading(level, title));
                body.setLength(0);
            } else {
                body.append(line).append('\n');
            }
        }
        flushSection(sections, stack, body);
        return sections;
    }

    private void flushSection(List<Section> sections, Deque<Heading> stack, StringBuilder body) {
        String content = body.toString().trim();
        if (!content.isEmpty()) {
            List<String> path = stack.stream().map(h -> h.title).toList();
            sections.add(new Section(path, content));
        }
        body.setLength(0);
    }

    /**
     * Splits a section body into units that each fit in maxTokens.
     */
    private List<String> splitOversized(String text, int maxTokens) {
        List<String> units = new ArrayList<>();
        for (String paragraph : PARAGRAPH_BREAK.split(text)) {
            String p = paragraph.trim();
            if (p.isEmpty()) {
                continue;
            }
            collectFitting(p, maxTokens, units);
        }
        return units;
    }

    private void collectFitting(String text, int maxTokens, List<String> out) {
        if (estimator.estimate(text) <= maxTokens) {
            out.add(text);
            return;
        }
        String[] lines = text.split("\n");
        if (lines.length > 1) {
            for (String line : lines) {
                String l = line.trim();
                if (!l.isEmpty()) {
                    collectFitting(l, maxTokens, out);
                }
            }
            return;
        }
        List<String> sentences = splitSentences(text);
        if (sentences.size() > 1) {
            for (String sentence : sentences) {
                String s = sentence.trim();
                if (s.isEmpty()) {
                    continue;
                }
                if (estimator.estimate(s) <= maxTokens) {
                    out.add(s);
                } else {
                    out.addAll(hardSplit(s, maxTokens));
                }
            }
            return;
        }
        out.addAll(hardSplit(text, maxTokens));
    }

    private List<String> packUnits(List<String> units, int bodyBudget, int bodyTarget) {
        List<String> parents = new ArrayList<>();
        List<String> current = new ArrayList<>();
        for (String unit : units) {
            if (current.isEmpty()) {
                current.add(unit);
                continue;
            }
            String candidate = String.join("\n", current) + "\n" + unit;
            int candidateTokens = estimator.estimate(candidate);
            int currentTokens = estimator.estimate(String.join("\n", current));
            if (currentTokens >= bodyTarget || candidateTokens > bodyBudget) {
                parents.add(String.join("\n", current));
                current = new ArrayList<>();
            }
            current.add(unit);
        }
        if (!current.isEmpty()) {
            parents.add(String.join("\n", current));
        }
        return parents;
    }

    private List<String> splitSentences(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            cur.append(c);
            boolean end = "。！？!?".indexOf(c) >= 0;
            if (c == '.' && (i + 1 == line.length() || Character.isWhitespace(line.charAt(i + 1)))) {
                end = true;
            }
            if (end) {
                if (!cur.toString().isBlank()) {
                    out.add(cur.toString());
                }
                cur.setLength(0);
            }
        }
        if (!cur.toString().isBlank()) {
            out.add(cur.toString());
        }
        return out;
    }

    private List<String> hardSplit(String text, int maxTokens) {
        List<String> pieces = new ArrayList<>();
        int pos = 0;
        while (pos < text.length()) {
            int low = pos + 1;
            int high = text.length();
            int best = pos + 1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                if (mid < text.length() && Character.isHighSurrogate(text.charAt(mid - 1))) {
                    mid++;
                }
                if (estimator.estimate(text.substring(pos, mid)) <= maxTokens) {
                    best = mid;
                    low = mid + 1;
                } else {
                    high = mid - 1;
                }
            }
            if (best < text.length() && Character.isHighSurrogate(text.charAt(best - 1))) {
                best--;
            }
            if (best <= pos) {
                best = Math.min(text.length(), pos + 1);
            }
            pieces.add(text.substring(pos, best));
            pos = best;
        }
        return pieces;
    }

    private List<ChildDraft> splitChildren(List<String> headingPath, String parentBody,
                                           int childTarget, int childMax, double overlapRatio) {
        String prefix = buildPrefix(headingPath, Math.max(10, childMax / 3));
        int prefixTokens = estimator.estimate(prefix);
        int bodyMax = Math.max(30, childMax - prefixTokens - (prefix.isEmpty() ? 0 : 1));
        int bodyTarget = Math.min(bodyMax, Math.max(20, childTarget - prefixTokens - (prefix.isEmpty() ? 0 : 1)));
        List<String> atoms = new ArrayList<>();
        for (String line : parentBody.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            for (String sentence : splitSentences(line)) {
                String s = sentence.trim();
                if (s.isEmpty()) {
                    continue;
                }
                if (estimator.estimate(s) <= bodyMax) {
                    atoms.add(s);
                } else {
                    atoms.addAll(hardSplit(s, bodyMax));
                }
            }
        }
        List<ChildDraft> children = new ArrayList<>();
        if (atoms.isEmpty()) {
            return children;
        }
        int overlapTokens = (int) Math.round(bodyTarget * overlapRatio);
        int start = 0;
        while (start < atoms.size()) {
            int end = start;
            while (end < atoms.size()) {
                if (end > start) {
                    int currentTokens = estimator.estimate(String.join("\n", atoms.subList(start, end)));
                    String candidate = String.join("\n", atoms.subList(start, end + 1));
                    if (currentTokens >= bodyTarget || estimator.estimate(candidate) > bodyMax) {
                        break;
                    }
                }
                end++;
            }
            if (end == start) {
                end = Math.min(atoms.size(), start + 1);
            }
            String childBody = String.join("\n", atoms.subList(start, end));
            String content = prefix.isEmpty() ? childBody : prefix + "\n" + childBody;
            children.add(new ChildDraft(List.copyOf(headingPath), content, estimator.estimate(content)));
            if (end >= atoms.size()) {
                break;
            }
            int nextStart = end;
            while (nextStart > start) {
                String overlapText = String.join("\n", atoms.subList(nextStart - 1, end));
                if (estimator.estimate(overlapText) <= overlapTokens) {
                    nextStart--;
                } else {
                    break;
                }
            }
            // Sentence-sized atoms can be larger than a 10-15% overlap budget. Keep at
            // least the trailing atom when it fits comfortably in the target window,
            // so neighbouring children still share context instead of being disjoint.
            if (nextStart == end && end - start >= 2) {
                int lastAtomTokens = estimator.estimate(atoms.get(end - 1));
                if (lastAtomTokens <= Math.max(1, bodyTarget / 2)) {
                    nextStart = end - 1;
                }
            }
            if (nextStart <= start) {
                nextStart = Math.min(end, start + 1);
            }
            start = nextStart;
        }
        return children;
    }

    private record Heading(int level, String title) {
    }

    public record Section(List<String> headingPath, String body) {
    }

    public record ParentDraft(List<String> headingPath, String content, int tokenCount, List<ChildDraft> children) {
    }

    public record ChildDraft(List<String> headingPath, String content, int tokenCount) {
    }
}
