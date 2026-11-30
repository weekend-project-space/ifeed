package org.bitmagic.ifeed.api.controller;

import lombok.RequiredArgsConstructor;
import org.bitmagic.ifeed.api.response.LikeItemResponse;
import org.bitmagic.ifeed.api.response.LikeStateResponse;
import org.bitmagic.ifeed.api.response.MessageResponse;
import org.bitmagic.ifeed.api.util.IdentifierUtils;
import org.bitmagic.ifeed.security.UserPrincipal;
import org.bitmagic.ifeed.domain.service.UserLikeService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/user/likes")
@RequiredArgsConstructor
public class UserLikeController {

    private final UserLikeService service;

    @PostMapping("/{articleId}")
    public LikeStateResponse add(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String articleId) {
        return service.add(principal.getId(), IdentifierUtils.parseUuid(articleId, "article id"));
    }

    @DeleteMapping("/{articleId}")
    public MessageResponse remove(@AuthenticationPrincipal UserPrincipal principal, @PathVariable String articleId) {
        service.remove(principal.getId(), IdentifierUtils.parseUuid(articleId, "article id"));
        return new MessageResponse("Article unliked.");
    }

    @GetMapping
    public Page<LikeItemResponse> list(@AuthenticationPrincipal UserPrincipal principal,
                                      @PageableDefault(size = 20, sort = "likedAt", direction = Sort.Direction.DESC) Pageable pageable) {
        return service.list(principal.getId(), pageable);
    }
}
