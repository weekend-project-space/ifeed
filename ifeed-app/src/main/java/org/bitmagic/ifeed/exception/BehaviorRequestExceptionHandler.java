package org.bitmagic.ifeed.exception;

import jakarta.servlet.http.HttpServletRequest;
import org.bitmagic.ifeed.api.controller.UserCollectionController;
import org.bitmagic.ifeed.api.controller.UserCollectionFolderController;
import org.bitmagic.ifeed.api.controller.UserHistoryController;
import org.bitmagic.ifeed.api.controller.UserLikeController;
import org.bitmagic.ifeed.api.response.ErrorResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = {UserCollectionController.class, UserCollectionFolderController.class,
        UserHistoryController.class, UserLikeController.class})
public class BehaviorRequestExceptionHandler {

    /** Preserve strict request validation while Spring Data binds the Pageable argument. */
    @ModelAttribute
    public void validatePagination(HttpServletRequest request) {
        if (!"GET".equals(request.getMethod())) return;
        try {
            String pageValue = request.getParameter("page");
            String sizeValue = request.getParameter("size");
            int page = pageValue == null ? 0 : Integer.parseInt(pageValue);
            int size = sizeValue == null ? 20 : Integer.parseInt(sizeValue);
            if (page < 0 || size < 1 || size > 100) {
                throw new IllegalArgumentException("Invalid page or size");
            }
            String[] sorts = request.getParameterValues("sort");
            if (sorts != null) {
                for (String sort : sorts) {
                    String[] parts = sort.split(",", -1);
                    if (parts.length > 2 || parts[0].isBlank()) {
                        throw new IllegalArgumentException("Invalid sort");
                    }
                    if (parts.length == 2) Sort.Direction.fromString(parts[1]);
                }
            }
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid pagination or sort parameters", exception);
        }
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> invalidBody(HttpServletRequest request) {
        var status = HttpStatus.BAD_REQUEST;
        return ResponseEntity.badRequest().body(new ErrorResponse(Instant.now(), status.value(),
                status.getReasonPhrase(), "Invalid request body", request.getRequestURI()));
    }
}
