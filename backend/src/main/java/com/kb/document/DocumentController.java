package com.kb.document;

import com.kb.common.ApiResponse;
import com.kb.security.UserContext;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

@RestController
@RequestMapping("/api")
public class DocumentController {

    private final DocumentService documentService;

    public DocumentController(DocumentService documentService) {
        this.documentService = documentService;
    }

    @GetMapping("/kbs/{kbId}/documents")
    public ApiResponse<List<DocumentDtos.DocumentView>> list(@PathVariable Long kbId) {
        return ApiResponse.ok(documentService.list(UserContext.requireUserId(), kbId));
    }

    @PostMapping(value = "/kbs/{kbId}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<DocumentDtos.UploadView> upload(@PathVariable Long kbId,
                                                       @RequestPart("file") MultipartFile file,
                                                       @RequestParam(defaultValue = "false") boolean retryFailed) {
        return ApiResponse.ok(documentService.upload(UserContext.requireUserId(), kbId, file, retryFailed));
    }

    @PostMapping("/documents/{id}/retry")
    public ApiResponse<DocumentDtos.UploadView> retry(@PathVariable Long id) {
        return ApiResponse.ok(documentService.retry(UserContext.requireUserId(), id));
    }

    @PostMapping("/documents/{id}/reparse")
    public ApiResponse<DocumentDtos.UploadView> reparse(@PathVariable Long id) {
        return ApiResponse.ok(documentService.reparse(UserContext.requireUserId(), id));
    }

    @DeleteMapping("/documents/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        documentService.delete(UserContext.requireUserId(), id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/documents/{id}/chunks")
    public ApiResponse<DocumentDtos.DocumentChunksView> listChunks(@PathVariable Long id) {
        return ApiResponse.ok(documentService.listChunks(UserContext.requireUserId(), id));
    }

    @GetMapping("/documents/chunks/{chunkId}")
    public ApiResponse<DocumentDtos.ChunkDetailView> chunkDetail(@PathVariable Long chunkId) {
        return ApiResponse.ok(documentService.getChunkDetail(UserContext.requireUserId(), chunkId));
    }
}
