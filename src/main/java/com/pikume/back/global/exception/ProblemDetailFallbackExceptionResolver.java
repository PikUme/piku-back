package com.pikume.back.global.exception;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.jetbrains.annotations.NotNull;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.handler.AbstractHandlerExceptionResolver;
import com.pikume.back.global.error.CommonProblemType;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.global.notification.DiscordWebhookService;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

@Slf4j
@Component
public class ProblemDetailFallbackExceptionResolver extends AbstractHandlerExceptionResolver {

	private static final String INTERNAL_SERVER_ERROR_DETAIL = "서버에 오류가 발생했습니다.";

	private final ObjectMapper objectMapper;
	private final ProblemDetailFactory problemDetailFactory;
	private final Optional<DiscordWebhookService> discordWebhookService;

	public ProblemDetailFallbackExceptionResolver(
			ObjectMapper objectMapper,
			ProblemDetailFactory problemDetailFactory,
			Optional<DiscordWebhookService> discordWebhookService) {
		this.objectMapper = objectMapper;
		this.problemDetailFactory = problemDetailFactory;
		this.discordWebhookService = discordWebhookService;
		setOrder(Ordered.LOWEST_PRECEDENCE);
	}

	@Override
	protected ModelAndView doResolveException(@NotNull HttpServletRequest request, HttpServletResponse response, Object handler,
                                              @NotNull Exception ex) {
		if (response.isCommitted()) {
			return null;
		}

		log.error("event=request_failed outcome=failed reason=unhandled_exception exception={}",
				ex.getClass().getSimpleName());
		reportUnexpectedFailure(ex, request);

		ProblemDetail problemDetail = problemDetailFactory.create(
				CommonProblemType.INTERNAL_SERVER_ERROR,
				INTERNAL_SERVER_ERROR_DETAIL,
				request.getRequestURI());

		response.setStatus(CommonProblemType.INTERNAL_SERVER_ERROR.status().value());
		response.setCharacterEncoding(StandardCharsets.UTF_8.name());
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE + ";charset=" + StandardCharsets.UTF_8.name());
		try {
			objectMapper.writeValue(response.getWriter(), problemDetail);
		} catch (IOException | JacksonException writeFailure) {
			log.error("event=problem_details_write outcome=failed exception={}",
					writeFailure.getClass().getSimpleName());
			return null;
		}
		return new ModelAndView();
	}

	private void reportUnexpectedFailure(Exception exception, HttpServletRequest request) {
		try {
			discordWebhookService.ifPresent(service -> service.sendExceptionNotification(exception, request));
		} catch (RuntimeException notificationFailure) {
			log.error("event=exception_notification outcome=failed exception={}",
					notificationFailure.getClass().getSimpleName());
		}
	}

	@Override
	protected String buildLogMessage(Exception exception, HttpServletRequest request) {
		return "event=request_resolved outcome=handled exception=" + exception.getClass().getSimpleName();
	}
}
