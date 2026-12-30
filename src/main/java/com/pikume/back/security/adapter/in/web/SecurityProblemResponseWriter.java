package com.pikume.back.security.adapter.in.web;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.pikume.back.global.error.ApiProblemType;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.security.adapter.in.web.problem.SecurityProblemType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

@Component
@RequiredArgsConstructor
public class SecurityProblemResponseWriter {

	private final ObjectMapper objectMapper;
	private final ProblemDetailFactory problemDetailFactory;

	public void write(HttpServletRequest request, HttpServletResponse response,
			ApiProblemType problemType, String detail) throws IOException {
		write(request, response, problemType, detail, null);
	}

	void write(HttpServletRequest request, HttpServletResponse response,
			ApiProblemType problemType, String detail, String code) throws IOException {
		if (response.isCommitted()) {
			return;
		}

		ProblemDetail body = problemDetailFactory.create(
				problemType,
				detail,
				request.getRequestURI());
		if (code != null) body.setProperty("code", code);
		response.setStatus(problemType.status().value());
		response.setContentType(
				MediaType.APPLICATION_PROBLEM_JSON_VALUE
						+ ";charset="
						+ StandardCharsets.UTF_8.name());
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.setHeader("Cache-Control", "no-store");
		if (problemType == SecurityProblemType.GOOGLE_UNAVAILABLE) {
			response.setHeader(HttpHeaders.RETRY_AFTER, "3");
			response.setHeader("Referrer-Policy", "no-referrer");
		}
		try {
			objectMapper.writeValue(response.getWriter(), body);
		} catch (JacksonException e) {
			throw new IOException("Problem Details 응답을 작성할 수 없습니다.", e);
		}
	}
}
