package com.pikume.back.user.auth.adapter.in.web;

import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import com.pikume.back.global.dto.MessageResponse;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.global.exception.GlobalExceptionHandler;
import com.pikume.back.user.adapter.in.web.UserExceptionHandler;
import com.pikume.back.user.auth.application.port.in.ResetPasswordUseCase;
import com.pikume.back.user.auth.application.port.in.SignUpWithSessionUseCase;
import com.pikume.back.user.auth.application.port.in.VerifyEmailUseCase;
import com.pikume.back.user.auth.application.port.in.EmailVerificationUseCase;
import com.pikume.back.user.auth.application.port.in.QueryAllowedEmailUseCase;
import com.pikume.back.user.auth.application.dto.ResetPasswordCommand;
import com.pikume.back.user.auth.application.dto.SignupEmailVerification;
import com.pikume.back.user.auth.application.dto.SignupVerificationSent;
import com.pikume.back.user.auth.application.dto.SignUpCommand;
import com.pikume.back.user.auth.application.dto.VerifyEmailCommand;
import com.pikume.back.user.auth.adapter.in.web.dto.request.SignupRequest;
import com.pikume.back.user.auth.application.exception.AuthErrorCode;
import com.pikume.back.user.auth.application.exception.AuthException;
import com.pikume.back.user.auth.domain.vo.VerificationType;

import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;
import java.util.Objects;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthController")
class AuthControllerTest {

	@InjectMocks
	private AuthController authController;

	@Mock
	private SignUpWithSessionUseCase signUpUseCase;

	@Mock
	private VerifyEmailUseCase verifyEmailUseCase;

	@Mock
	private EmailVerificationUseCase emailVerificationUseCase;

	@Mock
	private ResetPasswordUseCase resetPasswordUseCase;

	@Mock
	private QueryAllowedEmailUseCase queryAllowedEmailUseCase;

	private MockMvc mockMvc;
	private final ObjectMapper objectMapper = new ObjectMapper();

	@BeforeEach
	void setUp() {
		authController = new AuthController(
				signUpUseCase,
				org.mockito.Mockito.mock(com.pikume.back.security.adapter.in.web.AuthUserResponseMapper.class),
				verifyEmailUseCase,
				emailVerificationUseCase,
				resetPasswordUseCase,
				queryAllowedEmailUseCase);
		ProblemDetailFactory problemDetailFactory = new ProblemDetailFactory();
		LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
		validator.afterPropertiesSet();
		mockMvc = MockMvcBuilders.standaloneSetup(authController)
				.setControllerAdvice(
						new GlobalExceptionHandler(Optional.empty(), problemDetailFactory),
						new AuthExceptionHandler(problemDetailFactory),
						new UserExceptionHandler(problemDetailFactory))
				.setValidator(validator)
				.build();
	}

	@Test
	@DisplayName("POST /api/auth/send-verification/sign-up은 기존 성공 메시지를 반환한다")
	void sendSignUpVerificationEmailReturnsMessageResponse() throws Exception {
		given(emailVerificationUseCase.sendSignUpVerificationEmail("user@example.com"))
				.willReturn(new SignupVerificationSent(LocalDateTime.of(2026, 10, 4, 12, 5),
						LocalDateTime.of(2026, 10, 4, 12, 1)));
		mockMvc.perform(post("/api/auth/send-verification/sign-up")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user@example.com\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.message").value("회원가입 인증 이메일이 발송되었습니다."))
				.andExpect(jsonPath("$.expiresAt").value("2026-10-04T12:05:00"))
				.andExpect(jsonPath("$.resendAvailableAt").value("2026-10-04T12:01:00"))
				.andExpect(jsonPath("$.emailVerificationToken").doesNotExist())
				.andExpect(jsonPath("$.token").doesNotExist());

		then(emailVerificationUseCase).should().sendSignUpVerificationEmail("user@example.com");
	}

	@Test
	@DisplayName("POST /api/auth/send-verification/sign-up은 비어 있지 않은 이메일을 Use Case에 위임한다")
	void sendSignUpVerificationDelegatesNonBlankEmail() throws Exception {
		given(emailVerificationUseCase.sendSignUpVerificationEmail("not-an-email"))
				.willReturn(new SignupVerificationSent(LocalDateTime.now().plusMinutes(5),
						LocalDateTime.now().plusMinutes(1)));
		mockMvc.perform(post("/api/auth/send-verification/sign-up")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"not-an-email\"}"))
				.andExpect(status().isOk());

		then(emailVerificationUseCase).should().sendSignUpVerificationEmail("not-an-email");
	}

	@Test
	@DisplayName("POST /api/auth/send-verification/sign-up은 빈 이메일을 validation Problem Details로 거부한다")
	void sendSignUpVerificationRejectsBlankEmail() throws Exception {
		mockMvc.perform(post("/api/auth/send-verification/sign-up")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.fieldErrors.email").exists())
				.andExpect(jsonPath("$.fieldErrors['agreements.terms']").doesNotExist())
				.andExpect(jsonPath("$.fieldErrors['agreements.privacy']").doesNotExist());

		then(emailVerificationUseCase).shouldHaveNoInteractions();
	}

	@Test
	@DisplayName("POST /api/auth/send-verification/password-reset은 기존 성공 메시지를 반환한다")
	void sendPasswordResetVerificationEmailReturnsMessageResponse() throws Exception {
		mockMvc.perform(post("/api/auth/send-verification/password-reset")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user@example.com\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.message").value("비밀번호 재설정 인증 이메일이 발송되었습니다."));

		then(verifyEmailUseCase).should().sendPasswordResetVerificationEmail("user@example.com");
	}

	@Test
	@DisplayName("POST /api/auth/send-verification/password-reset은 비어 있지 않은 이메일을 Use Case에 위임한다")
	void sendPasswordResetVerificationDelegatesNonBlankEmail() throws Exception {
		mockMvc.perform(post("/api/auth/send-verification/password-reset")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"not-an-email\"}"))
				.andExpect(status().isOk());

		then(verifyEmailUseCase).should().sendPasswordResetVerificationEmail("not-an-email");
	}

	@Test
	@DisplayName("POST /api/auth/verify-code는 기존 성공 메시지를 반환한다")
	void verifyCodeReturnsMessageResponse() throws Exception {
		given(emailVerificationUseCase.verifySignUpVerificationCode("user@example.com", "123456"))
				.willReturn(new SignupEmailVerification("signup-proof-token", LocalDateTime.of(2026, 10, 4, 12, 0)));
		mockMvc.perform(post("/api/auth/verify-code")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user@example.com\",\"code\":\"123456\",\"type\":\"SIGN_UP\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.message").value("이메일 인증이 완료되었습니다."))
				.andExpect(jsonPath("$.emailVerificationToken").value("signup-proof-token"))
				.andExpect(jsonPath("$.expiresAt").value("2026-10-04T12:00:00"))
				.andExpect(jsonPath("$.token").doesNotExist())
				.andExpect(jsonPath("$.resendAvailableAt").doesNotExist());

		then(emailVerificationUseCase).should().verifySignUpVerificationCode("user@example.com", "123456");
	}

	@Test
	@DisplayName("POST /api/auth/verify-code는 코드와 목적이 없으면 validation Problem Details로 거부한다")
	void verifyCodeRejectsMissingCodeAndType() throws Exception {
		mockMvc.perform(post("/api/auth/verify-code")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user@example.com\",\"code\":\"\",\"type\":null}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.fieldErrors.code").exists())
				.andExpect(jsonPath("$.fieldErrors.type").exists());

		then(verifyEmailUseCase).shouldHaveNoInteractions();
	}

	@Test
	@DisplayName("POST /api/auth/verify-code는 비어 있지 않은 이메일을 Use Case에 위임한다")
	void verifyCodeDelegatesNonBlankEmail() throws Exception {
		given(emailVerificationUseCase.verifySignUpVerificationCode("user!tag@example.com", "123456"))
				.willReturn(new SignupEmailVerification("signup-proof-token", LocalDateTime.now().plusMinutes(10)));
		mockMvc.perform(post("/api/auth/verify-code")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user!tag@example.com\",\"code\":\"123456\",\"type\":\"SIGN_UP\"}"))
				.andExpect(status().isOk());

		then(emailVerificationUseCase).should().verifySignUpVerificationCode("user!tag@example.com", "123456");
	}

	@Test
	@DisplayName("POST /api/auth/verify-code는 비밀번호 재설정 코드를 MySQL 유스케이스에 위임한다")
	void verifyPasswordResetCodeUsesExistingUseCase() throws Exception {
		mockMvc.perform(post("/api/auth/verify-code")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"email\":\"user@example.com\",\"code\":\"123456\",\"type\":\"PASSWORD_RESET\"}"))
				.andExpect(status().isOk());

		then(verifyEmailUseCase).should().verifyCode(
				new VerifyEmailCommand("user@example.com", "123456", VerificationType.PASSWORD_RESET));
	}

	@Test
	@DisplayName("POST /api/auth/password-reset은 기존 성공 메시지를 반환한다")
	void resetPasswordReturnsMessageResponse() throws Exception {
		mockMvc.perform(post("/api/auth/password-reset")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user@example.com\",\"password\":\"newPassword1!\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.message").value("비밀번호가 재설정되었습니다."));

		then(resetPasswordUseCase).should().resetPassword(any());
	}

	@Test
	@DisplayName("POST /api/auth/password-reset은 비밀번호가 없으면 validation Problem Details로 거부한다")
	void resetPasswordRejectsMissingPassword() throws Exception {
		mockMvc.perform(post("/api/auth/password-reset")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user@example.com\",\"password\":\"\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.fieldErrors.password").exists());

		then(resetPasswordUseCase).shouldHaveNoInteractions();
	}

	@Test
	@DisplayName("POST /api/auth/password-reset은 비어 있지 않은 이메일을 Use Case에 위임한다")
	void resetPasswordDelegatesNonBlankEmail() throws Exception {
		mockMvc.perform(post("/api/auth/password-reset")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user!tag@example.com\",\"password\":\"newPassword1!\"}"))
				.andExpect(status().isOk());

		then(resetPasswordUseCase).should().resetPassword(
				new ResetPasswordCommand("user!tag@example.com", "newPassword1!"));
	}

	@Test
	@DisplayName("POST /api/auth/password-reset은 비어 있지 않은 비밀번호를 Use Case에 위임한다")
	void resetPasswordDelegatesNonBlankPassword() throws Exception {
		mockMvc.perform(post("/api/auth/password-reset")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"email\":\"user@example.com\",\"password\":\"plainPassword\"}"))
				.andExpect(status().isOk());

		then(resetPasswordUseCase).should().resetPassword(
				new ResetPasswordCommand("user@example.com", "plainPassword"));
	}

	@Test
	@DisplayName("GET /api/auth/email은 이메일 허용 여부 계약을 유지한다")
	void isEmailAllowedReturnsAllowedFlag() throws Exception {
		given(queryAllowedEmailUseCase.isEmailAllowed("user@example.com")).willReturn(true);

		mockMvc.perform(get("/api/auth/email").param("email", "user@example.com"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.allowed").value(true));
	}

	@Test
	@DisplayName("GET /api/auth/email-domains는 허용 도메인 목록 계약을 유지한다")
	void getAllowedEmailDomainsReturnsDomainList() throws Exception {
		given(queryAllowedEmailUseCase.queryAllowedEmailDomains()).willReturn(List.of("example.com", "pikume.com"));

		mockMvc.perform(get("/api/auth/email-domains"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[0]").value("example.com"))
				.andExpect(jsonPath("$[1]").value("pikume.com"));
	}

	@Test
	@DisplayName("POST /api/auth/signup은 성공 시 MessageResponse를 반환한다")
	void signupReturnsMessageResponseWhenSuccessful() throws Exception {
		SignupRequest request = signupRequest("user@example.com", "abc@123", "pikume", 1L);

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.message").value(new MessageResponse("회원가입 성공").message()));
	}

	@Test
	@DisplayName("POST /api/auth/signup은 명시적 null 동의를 선택하지 않은 값으로 전달한다")
	void signupMapsExplicitNullAgreementsToUnselected() throws Exception {
		assertConsentSelectionsParsed(
				"{\"email\":\"user@example.com\",\"password\":\"abc@123\",\"nickname\":\"pikume\",\"fixedCharacterId\":1,\"emailVerificationToken\":\"signup-proof-token\",\"agreements\":null}",
				false, false);
	}

	@Test
	@DisplayName("POST /api/auth/signup은 동의 필드가 없으면 미선택으로 전달한다")
	void signupMapsMissingAgreementsToUnselected() throws Exception {
		assertConsentSelectionsParsed(
				"{\"email\":\"user@example.com\",\"password\":\"abc@123\",\"nickname\":\"pikume\",\"fixedCharacterId\":1,\"emailVerificationToken\":\"signup-proof-token\"}",
				false, false);
	}

	@Test
	@DisplayName("POST /api/auth/signup은 false 동의 값을 그대로 전달한다")
	void signupMapsFalseConsentToUnselected() throws Exception {
		assertConsentSelectionsParsed(
				"{\"email\":\"user@example.com\",\"password\":\"abc@123\",\"nickname\":\"pikume\",\"fixedCharacterId\":1,\"emailVerificationToken\":\"signup-proof-token\",\"agreements\":{\"terms\":true,\"privacy\":false}}",
				true, false);
	}

	@Test
	@DisplayName("POST /api/auth/signup은 일부 동의만 보낸 선택을 전달한다")
	void signupMapsPartialAgreementsToSelections() throws Exception {
		assertConsentSelectionsParsed(
				"{\"email\":\"user@example.com\",\"password\":\"abc@123\",\"nickname\":\"pikume\",\"fixedCharacterId\":1,\"emailVerificationToken\":\"signup-proof-token\",\"agreements\":{\"terms\":true}}",
				true, false);
	}

	@Test
	@DisplayName("POST /api/auth/signup은 문자열과 숫자를 선택으로 전달하지 않는다")
	void signupMapsStringAndNumberConsentValuesToUnselected() throws Exception {
		assertConsentSelectionsParsed(
				"{\"email\":\"user@example.com\",\"password\":\"abc@123\",\"nickname\":\"pikume\",\"fixedCharacterId\":1,\"emailVerificationToken\":\"signup-proof-token\",\"agreements\":{\"terms\":\"true\",\"privacy\":1}}",
				false, false);
	}

	@Test
	@DisplayName("POST /api/auth/signup은 비어 있지 않은 이메일을 Use Case에 위임한다")
	void signupDelegatesNonBlankEmail() throws Exception {
		SignupRequest request = signupRequest("PRIVATE-INVALID-EMAIL", "abc@123", "pikume", 1L);

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isCreated());

		assertSignupDelegated(request);
	}

	@Test
	@DisplayName("POST /api/auth/signup은 빈 이메일을 validation Problem Details로 거부한다")
	void signupRejectsBlankEmail() throws Exception {
		SignupRequest request = signupRequest("", "abc@123", "pikume", 1L);

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.fieldErrors.email").exists())
				.andExpect(jsonPath("$.fieldErrors['agreements.terms']").doesNotExist())
				.andExpect(jsonPath("$.fieldErrors['agreements.privacy']").doesNotExist());

		then(signUpUseCase).shouldHaveNoInteractions();
	}

	@Test
	@DisplayName("POST /api/auth/signup은 이메일 인증 토큰이 없으면 validation Problem Details로 거부한다")
	void signupRejectsMissingEmailVerificationToken() throws Exception {
		mockMvc.perform(post("/api/auth/signup")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"email\":\"user@example.com\",\"password\":\"abc@123\",\"nickname\":\"pikume\",\"fixedCharacterId\":1}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.fieldErrors.emailVerificationToken").exists())
				.andExpect(jsonPath("$.fieldErrors['agreements.terms']")
						.value("이용약관에 동의해 주세요."))
				.andExpect(jsonPath("$.fieldErrors['agreements.privacy']")
						.value("개인정보 처리방침에 동의해 주세요."));

		then(signUpUseCase).shouldHaveNoInteractions();
	}

	@Test
	@DisplayName("POST /api/auth/signup은 유효한 동의로 토큰 오류에 동의 필드 오류를 추가하지 않는다")
	void signupRejectsMissingEmailVerificationTokenWithoutConsentErrors() throws Exception {
		mockMvc.perform(post("/api/auth/signup")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"email\":\"user@example.com\",\"password\":\"abc@123\",\"nickname\":\"pikume\",\"fixedCharacterId\":1,\"agreements\":{\"terms\":true,\"privacy\":true}}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.fieldErrors.emailVerificationToken").exists())
				.andExpect(jsonPath("$.fieldErrors['agreements.terms']").doesNotExist())
				.andExpect(jsonPath("$.fieldErrors['agreements.privacy']").doesNotExist());

		then(signUpUseCase).shouldHaveNoInteractions();
	}

	@Test
	@DisplayName("POST /api/auth/signup은 빈 비밀번호를 validation Problem Details로 거부한다")
	void signupRejectsBlankPassword() throws Exception {
		SignupRequest request = signupRequest("user@example.com", "", "pikume", 1L);

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.fieldErrors.password").exists());

		then(signUpUseCase).shouldHaveNoInteractions();
	}

	@Test
	@DisplayName("POST /api/auth/signup은 비어 있지 않은 비밀번호를 Use Case에 위임한다")
	void signupDelegatesNonBlankPassword() throws Exception {
		SignupRequest request = signupRequest("user@example.com", "plainPassword", "pikume", 1L);

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isCreated());

		assertSignupDelegated(request);
	}

	@Test
	@DisplayName("POST /api/auth/signup은 닉네임 원문의 길이 검증을 Use Case에 위임한다")
	void signupDelegatesRawNicknameValidation() throws Exception {
		SignupRequest request = signupRequest("user@example.com", "abc@123", " 12345678901234567890 ", 1L);

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isCreated());

		assertSignupDelegated(request);
	}

	@Test
	@DisplayName("POST /api/auth/signup은 AuthException 발생 시 Problem Details를 반환한다")
	void signupReturnsProblemDetailWhenAuthExceptionOccurs() throws Exception {
		SignupRequest request = signupRequest("user@example.com", "abc@123", "pikume", 1L);
		willThrow(new AuthException(AuthErrorCode.EMAIL_ALREADY_EXISTS))
				.given(signUpUseCase)
				.signUp(any(SignUpCommand.class), any());

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/auth/email-already-exists"))
				.andExpect(jsonPath("$.title").value("Conflict"))
				.andExpect(jsonPath("$.status").value(409))
				.andExpect(jsonPath("$.detail").value("이미 가입된 이메일입니다."))
				.andExpect(jsonPath("$.instance").value("/api/auth/signup"));
	}

	@Test
	@DisplayName("POST /api/auth/signup은 Application 이메일 정책 오류를 전용 Problem Details로 반환한다")
	void signupReturnsInvalidEmailProblemDetail() throws Exception {
		SignupRequest request = signupRequest("user@example.com", "abc@123", "pikume", 1L);
		willThrow(new AuthException(AuthErrorCode.INVALID_EMAIL))
				.given(signUpUseCase)
				.signUp(any(SignUpCommand.class), any());

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/auth/invalid-email"))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.detail").value("지원하지 않는 이메일 형식입니다."))
				.andExpect(jsonPath("$.instance").value("/api/auth/signup"));
	}

	@Test
	@DisplayName("POST /api/auth/signup은 Application 비밀번호 정책 오류를 전용 Problem Details로 반환한다")
	void signupReturnsInvalidPasswordProblemDetail() throws Exception {
		SignupRequest request = signupRequest("user@example.com", "abc@123", "pikume", 1L);
		willThrow(new AuthException(AuthErrorCode.INVALID_PASSWORD))
				.given(signUpUseCase)
				.signUp(any(SignUpCommand.class), any());

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/auth/invalid-password"))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.detail").value("올바르지 않은 비밀번호 형식입니다."))
				.andExpect(jsonPath("$.instance").value("/api/auth/signup"));
	}

	@Test
	@DisplayName("POST /api/auth/signup은 존재하지 않는 고정 캐릭터면 Problem Details를 반환한다")
	void signupReturnsProblemDetailWhenFixedCharacterNotFound() throws Exception {
		SignupRequest request = signupRequest("user@example.com", "abc@123", "pikume", 999L);
		willThrow(new AuthException(AuthErrorCode.FIXED_CHARACTER_NOT_FOUND))
				.given(signUpUseCase)
				.signUp(any(SignUpCommand.class), any());

		mockMvc.perform(post("/api/auth/signup")
						.contentType(MediaType.APPLICATION_JSON)
						.content(objectMapper.writeValueAsString(request)))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/auth/fixed-character-not-found"))
				.andExpect(jsonPath("$.title").value("Not Found"))
				.andExpect(jsonPath("$.status").value(404))
				.andExpect(jsonPath("$.detail").value("존재하지 않는 캐릭터입니다."))
				.andExpect(jsonPath("$.instance").value("/api/auth/signup"));
	}

	private SignupRequest signupRequest(String email, String password, String nickname, Long fixedCharacterId) {
		SignupRequest request = new SignupRequest();
		request.setEmail(email);
		request.setPassword(password);
		request.setNickname(nickname);
		request.setFixedCharacterId(fixedCharacterId);
		request.setEmailVerificationToken("signup-proof-token");
		request.setAgreements(objectMapper.createObjectNode().put("terms", true).put("privacy", true));
		return request;
	}

	private boolean matchesSubmittedFields(SignUpCommand command, SignupRequest request) {
		return Objects.equals(command.email(), request.getEmail())
				&& Objects.equals(command.password(), request.getPassword())
				&& Objects.equals(command.nickname(), request.getNickname())
				&& Objects.equals(command.fixedCharacterId(), request.getFixedCharacterId())
				&& Objects.equals(command.emailVerificationToken(), request.getEmailVerificationToken());
	}

	private void assertSignupDelegated(SignupRequest request) {
		ArgumentCaptor<SignUpCommand> command = ArgumentCaptor.forClass(SignUpCommand.class);
		then(signUpUseCase).should().signUp(command.capture(), any());
		assertThat(matchesSubmittedFields(command.getValue(), request)).isTrue();
		assertThat(command.getValue().termsAccepted()).isTrue();
		assertThat(command.getValue().privacyAccepted()).isTrue();
	}

	private void assertConsentSelectionsParsed(String requestBody, boolean termsAccepted,
			boolean privacyAccepted) throws Exception {
		SignupRequest request = objectMapper.readValue(requestBody, SignupRequest.class);
		assertThat(request.termsAccepted()).isEqualTo(termsAccepted);
		assertThat(request.privacyAccepted()).isEqualTo(privacyAccepted);
	}
}
