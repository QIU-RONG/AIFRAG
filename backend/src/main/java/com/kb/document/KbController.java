package com.kb.document;

import com.kb.common.ApiResponse;
import com.kb.security.UserContext;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/kbs")
public class KbController {

    private final KbService kbService;

    public KbController(KbService kbService) {
        this.kbService = kbService;
    }

    @GetMapping
    public ApiResponse<List<KbDtos.KbView>> list() {
        return ApiResponse.ok(kbService.list(UserContext.requireUserId()));
    }

    @PostMapping
    public ApiResponse<KbDtos.KbView> create(@Valid @RequestBody KbDtos.CreateRequest request) {
        return ApiResponse.ok(kbService.create(UserContext.requireUserId(), request));
    }

    @PutMapping("/{id}")
    public ApiResponse<KbDtos.KbView> update(@PathVariable Long id, @Valid @RequestBody KbDtos.UpdateRequest request) {
        return ApiResponse.ok(kbService.update(UserContext.requireUserId(), id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        kbService.delete(UserContext.requireUserId(), id);
        return ApiResponse.ok(null);
    }
}
