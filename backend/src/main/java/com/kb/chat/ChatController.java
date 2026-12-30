package com.kb.chat;

import com.kb.common.ApiResponse;
import com.kb.security.UserContext;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@RestController
@RequestMapping("/api/chat")
public class ChatController {

    private final ChatService chatService;
    private final ChatStreamService chatStreamService;

    public ChatController(ChatService chatService, ChatStreamService chatStreamService) {
        this.chatService = chatService;
        this.chatStreamService = chatStreamService;
    }

    @GetMapping("/sessions")
    public ApiResponse<List<ChatDtos.SessionView>> listSessions() {
        return ApiResponse.ok(chatService.listSessions(UserContext.requireUserId()));
    }

    @PostMapping("/sessions")
    public ApiResponse<ChatDtos.SessionView> createSession(@Valid @RequestBody ChatDtos.SessionRequest request) {
        return ApiResponse.ok(chatService.createSession(UserContext.requireUserId(), request));
    }

    @PatchMapping("/sessions/{id}")
    public ApiResponse<ChatDtos.SessionView> updateSession(@PathVariable Long id,
                                                           @Valid @RequestBody ChatDtos.SessionRequest request) {
        return ApiResponse.ok(chatService.updateSession(UserContext.requireUserId(), id, request));
    }

    @DeleteMapping("/sessions/{id}")
    public ApiResponse<Void> deleteSession(@PathVariable Long id) {
        chatService.deleteSession(UserContext.requireUserId(), id);
        return ApiResponse.ok(null);
    }

    @GetMapping("/sessions/{id}/messages")
    public ApiResponse<List<ChatDtos.MessageView>> listMessages(@PathVariable Long id) {
        return ApiResponse.ok(chatService.listMessages(UserContext.requireUserId(), id));
    }

    @PostMapping("/sessions/{id}/messages/stream")
    public SseEmitter stream(@PathVariable Long id, @Valid @RequestBody ChatDtos.AskRequest request,
                             HttpServletResponse response) {
        // Create first: validation/ownership/conflict errors before this point are
        // rendered as ordinary JSON error responses (404/400/409) instead of being
        // constrained to text/event-stream by a produces attribute.
        SseEmitter emitter = chatStreamService.createStream(UserContext.requireUserId(), id, request.question(), request.mode());
        response.setContentType(MediaType.TEXT_EVENT_STREAM_VALUE);
        response.setCharacterEncoding(java.nio.charset.StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-cache");
        response.setHeader("X-Accel-Buffering", "no");
        return emitter;
    }

    @PostMapping("/messages/{messageId}/cancel")
    public ApiResponse<ChatDtos.CancelView> cancel(@PathVariable Long messageId) {
        return ApiResponse.ok(chatStreamService.cancel(UserContext.requireUserId(), messageId));
    }
}
