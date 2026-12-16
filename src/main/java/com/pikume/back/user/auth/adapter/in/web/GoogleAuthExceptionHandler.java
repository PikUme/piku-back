package com.pikume.back.user.auth.adapter.in.web;

import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.global.util.StorageFailureClassifier;
import com.pikume.back.user.auth.adapter.in.web.GoogleAuthenticationMethodsController;
import com.pikume.back.user.auth.adapter.in.web.problem.GoogleAuthProblemType;
import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

@RestControllerAdvice(assignableTypes = {
		GoogleAuthenticationController.class,
		GoogleProtectedAuthenticationController.class,
		GoogleAuthenticationMethodsController.class
})
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class GoogleAuthExceptionHandler {

	private static final String GOOGLE_CALLBACK_PATH = "/api/auth/google/callback";
	private static final MediaType HTML_UTF8 = new MediaType("text", "html", StandardCharsets.UTF_8);
	private static final String INVALID_GOOGLE_CALLBACK_HTML = """
			<!doctype html>
			<html lang="ko">
			<head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
			<title>Google 인증 오류</title></head>
			<body><main><h1>Google 인증을 다시 시작해 주세요</h1>
			<p>인증이 만료되었거나 유효하지 않습니다. 앱으로 돌아가 다시 시도해 주세요.</p></main></body>
			</html>
			""";

	private final ProblemDetailFactory problemDetailFactory;

	@ExceptionHandler(MethodArgumentNotValidException.class)
	public ResponseEntity<ProblemDetail> handleGoogleBeanValidation(
			MethodArgumentNotValidException exception,
			HttpServletRequest request) {
		Map<String, String> fieldErrors = exception.getBindingResult().getFieldErrors().stream()
				.collect(Collectors.toMap(
						FieldError::getField,
						error -> error.getDefaultMessage() != null
								? error.getDefaultMessage()
								: "입력값을 확인해주세요.",
						(firstMessage, ignored) -> firstMessage,
						LinkedHashMap::new));
		return buildInvalidRequest("요청 값이 올바르지 않습니다.", request, fieldErrors);
	}

	@ExceptionHandler(HandlerMethodValidationException.class)
	public ResponseEntity<ProblemDetail> handleGoogleMethodValidation(
			HandlerMethodValidationException exception,
			HttpServletRequest request) {
		Map<String, String> fieldErrors = new LinkedHashMap<>();
		for (ParameterValidationResult result : exception.getParameterValidationResults()) {
			String parameterName = result.getMethodParameter().getParameterName();
			String messages = result.getResolvableErrors().stream()
					.map(MessageSourceResolvable::getDefaultMessage)
					.collect(Collectors.joining(", "));
			fieldErrors.put(parameterName == null ? "request" : parameterName, messages);
		}
		return buildInvalidRequest("요청 값이 올바르지 않습니다.", request, fieldErrors);
	}

	@ExceptionHandler(ConstraintViolationException.class)
	public ResponseEntity<ProblemDetail> handleGoogleConstraintViolation(
			ConstraintViolationException exception,
			HttpServletRequest request) {
		Map<String, String> fieldErrors = exception.getConstraintViolations().stream()
				.collect(Collectors.groupingBy(
						violation -> violation.getPropertyPath().toString(),
						TreeMap::new,
						Collectors.mapping(ConstraintViolation::getMessage,
								Collectors.joining(", "))));
		return buildInvalidRequest("요청 값이 올바르지 않습니다.", request, fieldErrors);
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ProblemDetail> handleGoogleMalformedJson(
			HttpMessageNotReadableException ignored,
			HttpServletRequest request) {
		return buildInvalidRequest("요청 본문을 해석할 수 없습니다.", request, null);
	}

	@ExceptionHandler(GoogleAuthException.class)
	public ResponseEntity<?> handleGoogleAuthException(
			GoogleAuthException exception,
			HttpServletRequest request) {
		if (isInvalidHtmlCallback(exception, request)) {
			return ResponseEntity.badRequest()
					.contentType(HTML_UTF8)
					.header(HttpHeaders.CACHE_CONTROL, "no-store")
					.header("Referrer-Policy", "no-referrer")
					.body(INVALID_GOOGLE_CALLBACK_HTML);
		}
		GoogleAuthProblemType type = GoogleAuthProblemType.fromCode(exception.code());
		return build(type, exception.code(), exception.getMessage(), request);
	}

	private boolean isInvalidHtmlCallback(GoogleAuthException exception, HttpServletRequest request) {
		return "GOOGLE_INVALID_REQUEST".equals(exception.code())
				&& "GET".equalsIgnoreCase(request.getMethod())
				&& GOOGLE_CALLBACK_PATH.equals(request.getRequestURI())
				&& acceptsExplicitHtml(request);
	}

	private boolean acceptsExplicitHtml(HttpServletRequest request) {
		Enumeration<String> acceptHeaders = request.getHeaders(HttpHeaders.ACCEPT);
		while (acceptHeaders.hasMoreElements()) {
			try {
				for (MediaType mediaType : MediaType.parseMediaTypes(acceptHeaders.nextElement())) {
					if (MediaType.TEXT_HTML.getType().equalsIgnoreCase(mediaType.getType())
							&& MediaType.TEXT_HTML.getSubtype().equalsIgnoreCase(mediaType.getSubtype())
							&& mediaType.getQualityValue() > 0) {
						return true;
					}
				}
			} catch (InvalidMediaTypeException ignored) {
				return false;
			}
		}
		return false;
	}

	@ExceptionHandler({
			DataAccessResourceFailureException.class,
			TransientDataAccessException.class,
			RecoverableDataAccessException.class
	})
	public ResponseEntity<ProblemDetail> handleGoogleAuthStorageUnavailable(
			DataAccessException ignored,
			HttpServletRequest request) {
		return build(GoogleAuthProblemType.UNAVAILABLE, "GOOGLE_UNAVAILABLE",
				"Google 인증을 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요.", request);
	}

	@ExceptionHandler(TransactionException.class)
	public ResponseEntity<ProblemDetail> handleGoogleTransactionStartFailure(
			TransactionException exception,
			HttpServletRequest request) {
		if (StorageFailureClassifier.isKnownStorageFailure(exception)) {
			return build(GoogleAuthProblemType.UNAVAILABLE, "GOOGLE_UNAVAILABLE",
					"Google 인증을 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요.", request);
		}
		throw exception;
	}

	private ResponseEntity<ProblemDetail> build(
			GoogleAuthProblemType type,
			String code,
			String detail,
			HttpServletRequest request) {
		return build(type, code, detail, request, null);
	}

	private ResponseEntity<ProblemDetail> buildInvalidRequest(
			String detail,
			HttpServletRequest request,
			Map<String, String> fieldErrors) {
		return build(GoogleAuthProblemType.INVALID_REQUEST, "GOOGLE_INVALID_REQUEST", detail, request, fieldErrors);
	}

	private ResponseEntity<ProblemDetail> build(
			GoogleAuthProblemType type,
			String code,
			String detail,
			HttpServletRequest request,
			Map<String, String> fieldErrors) {
		ProblemDetail problem = fieldErrors == null || fieldErrors.isEmpty()
				? problemDetailFactory.create(type, detail, request.getRequestURI())
				: problemDetailFactory.validation(type, detail, request.getRequestURI(), fieldErrors);
		if (code != null) problem.setProperty("code", code);
		ResponseEntity.BodyBuilder response = ResponseEntity.status(type.status())
				.header(HttpHeaders.CACHE_CONTROL, "no-store")
				.header("Referrer-Policy", "no-referrer");
		if (type == GoogleAuthProblemType.UNAVAILABLE) response.header(HttpHeaders.RETRY_AFTER, "3");
		return response.body(problem);
	}

}
