package com.pikume.back.security.adapter.in.web;

import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.security.adapter.in.web.problem.SecurityProblemType;
import com.pikume.back.user.auth.application.exception.RefreshSessionStoreUnavailableException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@RequiredArgsConstructor
class RefreshSessionExceptionHandler {
	private final ProblemDetailFactory problems;

	@ExceptionHandler(RefreshSessionStoreUnavailableException.class)
	ResponseEntity<ProblemDetail> handleUnavailable(RefreshSessionStoreUnavailableException exception,
			HttpServletRequest request) {
		var type = SecurityProblemType.SESSION_STORE_UNAVAILABLE;
		return ResponseEntity.status(type.status()).body(problems.create(type, exception.getMessage(), request.getRequestURI()));
	}
}
