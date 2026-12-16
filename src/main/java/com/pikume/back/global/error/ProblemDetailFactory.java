package com.pikume.back.global.error;

import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Map;

@Component
public class ProblemDetailFactory {

	public ProblemDetail create(ApiProblemType problemType, String detail, String instance) {
		ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(problemType.status(), detail);
		problemDetail.setType(problemType.type());
		problemDetail.setTitle(problemType.title());
		problemDetail.setInstance(URI.create(instance));
		return problemDetail;
	}

	public ValidationProblemDetail validation(String detail, String instance, Map<String, String> fieldErrors) {
		return validation(ValidationProblemType.INVALID_REQUEST, detail, instance, fieldErrors);
	}

	public ValidationProblemDetail validation(
			ApiProblemType problemType, String detail, String instance, Map<String, String> fieldErrors) {
		return new ValidationProblemDetail(create(problemType, detail, instance), fieldErrors);
	}
}
