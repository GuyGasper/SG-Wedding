package com.sg2027wedding;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import static com.sg2027wedding.RsvpModels.*;

@RestControllerAdvice(assignableTypes = RsvpController.class)
class RsvpErrors {
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<ApiError> expected(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).cacheControl(CacheControl.noStore())
                .body(new ApiError(error.getReason()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> malformed() {
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(new ApiError("Please provide a valid RSVP response."));
    }

    @ExceptionHandler({DataIntegrityViolationException.class, TransactionException.class})
    ResponseEntity<ApiError> changed() {
        return ResponseEntity.status(409).cacheControl(CacheControl.noStore())
                .body(new ApiError("Your invitation has changed. Reopen the form and try again."));
    }
}
