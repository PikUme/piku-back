package com.pikume.back.global.exception;

import com.pikume.back.testsupport.FixedCharacterCatalogIsolationConfiguration;
import com.pikume.back.user.auth.application.port.in.LoginUseCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

	@Test
	@DisplayName("로그인 요청 뒤에 추가 JSON이 있으면 400 Problem Details를 반환한다")
	void rejectsTrailingJson() throws Exception {
		mockMvc.perform(post("/api/auth/login")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user@example.com\",\"password\":\"password\"} {}"))
				.andExpect(status().isBadRequest())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/common/malformed-request"))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.detail").value("요청 본문을 해석할 수 없습니다."))
				.andExpect(jsonPath("$.instance").value("/api/auth/login"));
		then(loginUseCase).shouldHaveNoInteractions();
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
