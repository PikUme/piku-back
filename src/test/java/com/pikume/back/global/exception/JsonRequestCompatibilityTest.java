package com.pikume.back.global.exception;

import com.pikume.back.testsupport.FixedCharacterCatalogIsolationConfiguration;
import com.pikume.back.user.auth.application.dto.LoginCommand;
import com.pikume.back.user.auth.application.exception.InvalidCredentialsException;
import com.pikume.back.user.auth.application.port.in.LoginUseCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
@Import({FixedCharacterCatalogIsolationConfiguration.class, JsonRequestCompatibilityTest.PrimitiveRequestController.class})
class JsonRequestCompatibilityTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private LoginUseCase loginUseCase;

	@ParameterizedTest
	@ValueSource(strings = {"/api/auth/login", "/api/mobile/auth/login"})
	@DisplayName("로그인 요청 뒤에 추가 JSON이 있으면 업무 처리 없이 400 Problem Details를 반환한다")
	void rejectsTrailingJson(String path) throws Exception {
		mockMvc.perform(post(path)
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user@example.com\",\"password\":\"password\"} {}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/common/malformed-request"))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.detail").value("요청 본문을 해석할 수 없습니다."))
				.andExpect(jsonPath("$.instance").value(path));
		then(loginUseCase).shouldHaveNoInteractions();
	}

	@ParameterizedTest
	@ValueSource(strings = {"/api/auth/login", "/api/mobile/auth/login"})
	@DisplayName("로그인 요청 뒤의 공백과 줄바꿈은 정상적으로 처리한다")
	void acceptsTrailingWhitespace(String path) throws Exception {
		LoginCommand command = new LoginCommand("user@example.com", "password", "device-1");
		given(loginUseCase.login(command)).willThrow(new InvalidCredentialsException());

		mockMvc.perform(post(path)
						.contentType(MediaType.APPLICATION_JSON)
						.header("Device-Id", "device-1")
						.content("{\"email\":\"user@example.com\",\"password\":\"password\"} \n\r\n"))
				.andExpect(status().isUnauthorized())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/security/invalid-credentials"))
				.andExpect(jsonPath("$.status").value(401))
				.andExpect(jsonPath("$.detail").value("이메일 또는 비밀번호가 올바르지 않습니다."))
				.andExpect(jsonPath("$.instance").value(path));
		then(loginUseCase).should().login(command);
	}

	@Test
	@DisplayName("기본형에 null을 전달하면 400 Problem Details를 반환한다")
	void rejectsNullPrimitive() throws Exception {
		mockMvc.perform(post("/test/json/primitive")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"count\":null}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/common/malformed-request"))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.detail").value("요청 본문을 해석할 수 없습니다."))
				.andExpect(jsonPath("$.instance").value("/test/json/primitive"));
	}

	@Test
	@DisplayName("정상 기본형 요청은 처리된다")
	void acceptsValidPrimitive() throws Exception {
		mockMvc.perform(post("/test/json/primitive")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"count\":3}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.count").value(3));
	}

	@TestComponent
	@RestController
	static class PrimitiveRequestController {
		@PostMapping("/test/json/primitive")
		PrimitiveRequest accept(@RequestBody PrimitiveRequest request) {
			return request;
		}
	}

	record PrimitiveRequest(int count) {
	}
}
