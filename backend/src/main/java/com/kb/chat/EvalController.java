package com.kb.chat;

import com.kb.common.ApiException;
import com.kb.common.ApiResponse;
import com.kb.config.KbProperties;
import com.kb.rag.RagService;
import com.kb.rag.model.ChunkCandidate;
import com.kb.rag.model.Citation;
import com.kb.rag.model.RetrievalOutcome;
import com.kb.security.UserContext;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Evaluation-only retrieval endpoint. It returns the raw top candidates so
 * Recall@5 can be measured separately from the final chat stream. Disabled
 * unless kb.eval.enabled=true (env KB_EVAL_ENABLED).
 */
@RestController
@RequestMapping("/api/eval")
public class EvalController {

    public record RetrieveView(
            String rewrittenQuery,
            List<String> keywords,
            String requestedMode,
            String effectiveMode,
            String evidenceMode,
            boolean rerankApplied,
            boolean refused,
            String refusalReason,
            long retrievalMs,
            List<ChunkCandidate> candidates,
            List<ChunkCandidate> dedupedCandidates,
            List<Citation> citations) {
    }

    private final RagService ragService;
    private final KbProperties props;

    public EvalController(RagService ragService, KbProperties props) {
        this.ragService = ragService;
        this.props = props;
    }

    @PostMapping("/retrieve")
    public ApiResponse<RetrieveView> retrieve(@Valid @RequestBody ChatDtos.EvalRequest request) {
        if (!props.getEval().isEnabled()) {
            throw ApiException.notFound("接口不存在");
        }
        Long[] kbIds = request.kbIds().toArray(Long[]::new);
        RetrievalOutcome outcome = ragService.retrieve(UserContext.requireUserId(), request.question(),
                request.history() == null ? List.of() : request.history(), kbIds, request.mode());
        return ApiResponse.ok(new RetrieveView(
                outcome.getRewrittenQuery(), outcome.getKeywords(), outcome.getRequestedMode(),
                outcome.getEffectiveMode(), outcome.getEvidenceMode(), outcome.isRerankApplied(),
                outcome.isRefused(), outcome.getRefusalReason(), outcome.getRetrievalMs(),
                outcome.getCandidates(), outcome.getDedupedCandidates(), outcome.getCitations()));
    }
}
