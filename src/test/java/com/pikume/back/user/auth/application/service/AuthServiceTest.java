package com.pikume.back.user.auth.application.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import com.pikume.back.user.application.port.out.CheckUserUniquenessPort;
import com.pikume.back.user.application.port.out.LoadUserForPasswordResetPort;
import com.pikume.back.user.application.port.out.RecordUserAccountPort;
import com.pikume.back.user.application.port.out.NicknameIdentityPort;
import com.pikume.back.user.application.port.out.NicknameReservationStorePort;
import com.pikume.back.user.auth.application.dto.ResetPasswordCommand;
import com.pikume.back.user.auth.application.dto.SignUpCommand;
import com.pikume.back.user.auth.application.dto.SignupEmailProof;
import com.pikume.back.user.auth.application.dto.VerifyEmailCommand;
import com.pikume.back.user.auth.application.port.in.QueryAllowedEmailUseCase;
import com.pikume.back.user.auth.application.port.out.*;
import com.pikume.back.user.auth.domain.Verification;
import com.pikume.back.user.auth.application.service.EmailVerificationService;
import com.pikume.back.user.auth.domain.VerifiedEmail;
import com.pikume.back.user.auth.domain.service.EmailVerificationPolicy;
import com.pikume.back.user.auth.domain.vo.VerificationType;
import com.pikume.back.user.auth.application.exception.AuthErrorCode;
import com.pikume.back.user.auth.application.exception.AuthException;
import com.pikume.back.user.auth.application.exception.EmailVerificationException;
import com.pikume.back.user.domain.User;
import com.pikume.back.user.domain.UserAgreement;
import com.pikume.back.user.domain.UserAgreementAcceptance;
import com.pikume.back.user.domain.UserAgreementConsentRequiredException;
import com.pikume.back.user.domain.UserAgreementType;
import com.pikume.back.user.domain.exception.EmailAlreadyExistsException;
import com.pikume.back.user.domain.exception.InvalidNicknameException;
import com.pikume.back.user.domain.service.PasswordPolicy;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
@DisplayName("AuthService")
class AuthServiceTest {

	@InjectMocks
	private AuthService authService;

	@Mock
	private LoadUserForPasswordResetPort loadUserForPasswordResetPort;
	@Mock
	private CheckUserUniquenessPort checkUserUniquenessPort;
	@Mock
	private RecordUserAccountPort recordUserAccountPort;
	@Mock
	private LoadVerificationPort loadVerificationPort;
	@Mock
	private ManageVerificationPort manageVerificationPort;
	@Mock
	private LoadCompletedEmailVerificationPort loadCompletedEmailVerificationPort;
	@Mock
	private RecordCompletedEmailVerificationPort recordCompletedEmailVerificationPort;
	@Mock
	private IssueVerificationEmailPort issueVerificationEmailPort;
	@Mock
	private PasswordProtectionPort passwordProtectionPort;
	@Mock
	private CheckSignUpCharacterSelectionPort checkSignUpCharacterSelectionPort;
	@Mock
	private QueryAllowedEmailUseCase queryAllowedEmailUseCase;
	@Mock
	private EmailVerificationStorePort emailVerificationStorePort;
	@Mock
	private EmailVerificationOperationsAlertPort verificationAlerts;
	@Mock
	private SignUpTransactionPort signUpTransactionPort;
	@Mock
	private NicknameIdentityPort nicknameIdentityPort;
	@Mock
	private NicknameReservationStorePort nicknameReservationStorePort;
	@Spy
	private EmailVerificationPolicy emailVerificationPolicy = new EmailVerificationPolicy();
	@Spy
	private PasswordPolicy passwordPolicy = new PasswordPolicy();

	@BeforeEach
	void configureNicknameWritePorts() {
		lenient().when(nicknameIdentityPort.keyFor(any())).thenReturn("nickname-key");
		lenient().when(nicknameReservationStorePort.loadVerified(any(), any())).thenAnswer(invocation ->
				Optional.of(new com.pikume.back.user.application.dto.NicknameReservationResult(
						"테스트", invocation.getArgument(1), "hold-version", LocalDateTime.now().plusMinutes(10))));
	}

	@Nested
	@DisplayName("signup")
	class Signup {

		@Test
		@DisplayName("필수 동의가 없으면 이메일 인증이나 저장 포트를 호출하지 않는다")
		void rejectsMissingAgreementBeforeCallingPorts() {
			SignUpCommand command = new SignUpCommand(
					"test@piku.store", "abc@123", "테스트", 1L, "signup-proof-token", false, true);

			assertThatThrownBy(() -> authService.signUp(command))
					.isInstanceOfSatisfying(UserAgreementConsentRequiredException.class,
							exception -> assertThat(exception.missingTypes())
								.containsExactly(UserAgreementType.TERMS));

			then(emailVerificationStorePort).shouldHaveNoInteractions();
			then(passwordProtectionPort).shouldHaveNoInteractions();
			then(checkUserUniquenessPort).shouldHaveNoInteractions();
			then(checkSignUpCharacterSelectionPort).shouldHaveNoInteractions();
			then(signUpTransactionPort).shouldHaveNoInteractions();
			then(recordUserAccountPort).shouldHaveNoInteractions();
			then(nicknameReservationStorePort).shouldHaveNoInteractions();
		}

		@Test
		@DisplayName("유효하지 않은 닉네임은 다른 Port를 호출하기 전에 거절한다")
		void rejectsInvalidNicknameBeforeCallingPorts() {
			SignUpCommand command = signUpCommand("test@piku.store", "abc@123", " \u2003\u3000 ", 1L, "signup-proof-token");

			assertThatThrownBy(() -> authService.signUp(command))
					.isInstanceOf(InvalidNicknameException.class);

			then(checkUserUniquenessPort).shouldHaveNoInteractions();
			then(loadCompletedEmailVerificationPort).shouldHaveNoInteractions();
			then(emailVerificationStorePort).shouldHaveNoInteractions();
			then(recordUserAccountPort).shouldHaveNoInteractions();
		}

		@Test
		@DisplayName("잘못된 이메일 형식을 계정 오류로 변환하고 Port를 호출하지 않는다")
		void rejectsInvalidEmailBeforeCallingPorts() {
			SignUpCommand command = signUpCommand("not-an-email", "abc@123", "테스트", 1L, "signup-proof-token");

			assertThatThrownBy(() -> authService.signUp(command))
					.isInstanceOfSatisfying(AuthException.class,
							exception -> assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_EMAIL));

			then(checkUserUniquenessPort).shouldHaveNoInteractions();
			then(passwordProtectionPort).shouldHaveNoInteractions();
			then(recordUserAccountPort).shouldHaveNoInteractions();
		}

		@Test
		@DisplayName("잘못된 비밀번호 형식을 계정 오류로 변환하고 Port를 호출하지 않는다")
		void rejectsInvalidPasswordBeforeCallingPorts() {
			SignUpCommand command = signUpCommand("test@piku.store", "plainPassword", "테스트", 1L, "signup-proof-token");

			assertThatThrownBy(() -> authService.signUp(command))
					.isInstanceOfSatisfying(AuthException.class,
							exception -> assertThat(exception.getErrorCode())
									.isEqualTo(AuthErrorCode.INVALID_PASSWORD));

			then(checkUserUniquenessPort).shouldHaveNoInteractions();
			then(passwordProtectionPort).shouldHaveNoInteractions();
			then(recordUserAccountPort).shouldHaveNoInteractions();
		}

		@Test
		@DisplayName("본인의 닉네임 예약이 없으면 회원과 동의 이력을 저장하지 않는다")
		void rejectsMissingNicknameReservation() {
			SignUpCommand command = signUpCommand("test@piku.store", "abc@123", "테스트", 1L, "signup-proof-token");
			given(emailVerificationStorePort.loadProof(EmailVerificationService.hash("test@piku.store"),
					EmailVerificationService.hash("signup-proof-token")))
					.willReturn(Optional.of(new SignupEmailProof("proof-version", "hash", LocalDateTime.now().plusMinutes(10))));
			given(checkSignUpCharacterSelectionPort.isSelectableFixedCharacter(1L)).willReturn(true);
			given(nicknameReservationStorePort.loadVerified(any(), any())).willReturn(Optional.empty());

			assertThatThrownBy(() -> authService.signUp(command))
					.isInstanceOf(com.pikume.back.user.application.exception.NicknameReservationRequiredException.class);
			then(signUpTransactionPort).shouldHaveNoInteractions();
			then(emailVerificationStorePort).should(never()).removeProofIfVersionMatches(any(), any());
		}

		@Test
		@DisplayName("유효한 요청으로 회원가입에 성공한다")
		void signupSuccess() throws Exception {
			SignUpCommand dto = signUpCommand("test@piku.store", "abc@123", " \u2003테스트\u3000 ", 1L, "signup-proof-token");

			given(emailVerificationStorePort.loadProof(EmailVerificationService.hash("test@piku.store"), EmailVerificationService.hash("signup-proof-token")))
					.willReturn(Optional.of(new SignupEmailProof("proof-version", EmailVerificationService.hash("signup-proof-token"), LocalDateTime.now().plusMinutes(10))));
			given(passwordProtectionPort.protect("abc@123")).willReturn("encodedPw");
			given(checkSignUpCharacterSelectionPort.isSelectableFixedCharacter(1L)).willReturn(true);
			given(signUpTransactionPort.register(any(User.class), any(UserAgreementAcceptance.class)))
					.willReturn(new User("user-id", "test@piku.store", "encodedPw", "테스트", 1L));

			assertThat(authService.signUp(dto)).isEqualTo("user-id");

			then(signUpTransactionPort).should().register(argThat(user ->
					Long.valueOf(1L).equals(user.getCharacterId()) && "테스트".equals(user.getNickname())),
					argThat(acceptance -> acceptance.forUser("user-id").size() == 2));
			then(emailVerificationStorePort).should().removeProofIfVersionMatches(
					EmailVerificationService.hash("test@piku.store"), "proof-version");
			then(recordCompletedEmailVerificationPort).shouldHaveNoInteractions();
		}

		@Test
		@DisplayName("가입 커밋 후 인증 정리와 운영 알림이 실패해도 가입 성공을 유지한다")
		void cleanupFailureDoesNotUndoSignup() {
			SignUpCommand command = signUpCommand("test@piku.store", "abc@123", "테스트", 1L, "signup-proof-token");
			given(emailVerificationStorePort.loadProof(EmailVerificationService.hash("test@piku.store"),
					EmailVerificationService.hash("signup-proof-token")))
					.willReturn(Optional.of(new SignupEmailProof("proof-version", "hash", LocalDateTime.now().plusMinutes(10))));
			given(checkSignUpCharacterSelectionPort.isSelectableFixedCharacter(1L)).willReturn(true);
			given(signUpTransactionPort.register(any(User.class), any(UserAgreementAcceptance.class)))
					.willAnswer(invocation -> invocation.getArgument(0));
			given(emailVerificationStorePort.removeProofIfVersionMatches(any(), any()))
					.willThrow(new IllegalStateException());
			org.mockito.BDDMockito.willThrow(new IllegalStateException()).given(verificationAlerts)
					.signupProofCleanupFailed("IllegalStateException");

			org.assertj.core.api.Assertions.assertThatCode(() -> authService.signUp(command)).doesNotThrowAnyException();
			then(verificationAlerts).should().signupProofCleanupFailed("IllegalStateException");
		}

		@Test
		@DisplayName("가입에서 검증된 선택은 하나의 UTC 시각을 가진 현재 약관 쌍으로 전달한다")
		void acceptedSignupPassesOneUtcAgreementPairToTransaction() throws Exception {
			LocalDateTime startedAt = LocalDateTime.now(ZoneOffset.UTC);
			SignUpCommand command = signUpCommand(
					"test@piku.store", "abc@123", "테스트", 1L, "signup-proof-token");
			given(emailVerificationStorePort.loadProof(
					EmailVerificationService.hash("test@piku.store"),
					EmailVerificationService.hash("signup-proof-token")))
					.willReturn(Optional.of(new SignupEmailProof("proof-version",
							EmailVerificationService.hash("signup-proof-token"), LocalDateTime.now().plusMinutes(10))));
			given(passwordProtectionPort.protect("abc@123")).willReturn("encodedPw");
			given(checkSignUpCharacterSelectionPort.isSelectableFixedCharacter(1L)).willReturn(true);
			given(signUpTransactionPort.register(any(User.class), any(UserAgreementAcceptance.class)))
					.willAnswer(invocation -> invocation.getArgument(0));

			authService.signUp(command);

			LocalDateTime finishedAt = LocalDateTime.now(ZoneOffset.UTC);
			ArgumentCaptor<UserAgreementAcceptance> acceptance = ArgumentCaptor.forClass(UserAgreementAcceptance.class);
			then(signUpTransactionPort).should().register(any(User.class), acceptance.capture());
			List<UserAgreement> records = acceptance.getValue().forUser("user-id");
			assertThat(records.get(0).acceptedAt()).isBetween(startedAt, finishedAt);
			assertThat(records).extracting(UserAgreement::agreementType)
					.containsExactly(UserAgreementType.TERMS, UserAgreementType.PRIVACY);
			assertThat(records).extracting(UserAgreement::agreementVersion).containsOnly("2025-07-24");
			assertThat(records).extracting(UserAgreement::acceptedAt)
					.containsExactly(records.get(0).acceptedAt(), records.get(0).acceptedAt());
		}

		@Test
		@DisplayName("존재하지 않는 고정 캐릭터로 회원가입 시 예외가 발생하고 저장하지 않는다")
		void signupFailFixedCharacterNotFound() throws Exception {
			SignUpCommand dto = signUpCommand("test@piku.store", "abc@123", "테스트", 999L, "signup-proof-token");

			given(emailVerificationStorePort.loadProof(EmailVerificationService.hash("test@piku.store"), EmailVerificationService.hash("signup-proof-token")))
					.willReturn(Optional.of(new SignupEmailProof("proof-version", EmailVerificationService.hash("signup-proof-token"), LocalDateTime.now().plusMinutes(10))));
			given(checkSignUpCharacterSelectionPort.isSelectableFixedCharacter(999L)).willReturn(false);

			assertThatThrownBy(() -> authService.signUp(dto))
					.isInstanceOfSatisfying(AuthException.class,
							ex -> assertThat(ex.getErrorCode()).isEqualTo(AuthErrorCode.FIXED_CHARACTER_NOT_FOUND));

			then(recordCompletedEmailVerificationPort).shouldHaveNoInteractions();
			then(signUpTransactionPort).shouldHaveNoInteractions();
		}

		@Test
		@DisplayName("이미 존재하는 이메일로 회원가입 시 예외가 발생한다")
		void signupFailDuplicateEmail() {
			SignUpCommand dto = signUpCommand("dup@piku.store", "abc@123", "테스트", 1L, "signup-proof-token");
			given(emailVerificationStorePort.loadProof(EmailVerificationService.hash("dup@piku.store"),
					EmailVerificationService.hash("signup-proof-token")))
					.willReturn(Optional.of(new SignupEmailProof("proof-version",
							EmailVerificationService.hash("signup-proof-token"), LocalDateTime.now().plusMinutes(10))));
			given(checkUserUniquenessPort.isEmailRegistered("dup@piku.store")).willReturn(true);
			given(checkSignUpCharacterSelectionPort.isSelectableFixedCharacter(1L)).willReturn(true);

			assertThatThrownBy(() -> authService.signUp(dto))
					.isInstanceOf(AuthException.class);

			then(recordUserAccountPort).should(never()).recordUserAccount(any());
		}

		@Test
		@DisplayName("회원가입 저장 경쟁의 이메일 충돌을 계정 오류로 변환한다")
		void signupTranslatesEmailConflictFromPersistence() {
			SignUpCommand command = signUpCommand("race@piku.store", "abc@123", "테스트", 1L, "signup-proof-token");
			given(checkUserUniquenessPort.isEmailRegistered("race@piku.store")).willReturn(false);
			given(emailVerificationStorePort.loadProof(EmailVerificationService.hash("race@piku.store"), EmailVerificationService.hash("signup-proof-token")))
					.willReturn(Optional.of(new SignupEmailProof("proof-version", EmailVerificationService.hash("signup-proof-token"), LocalDateTime.now().plusMinutes(10))));
			given(checkSignUpCharacterSelectionPort.isSelectableFixedCharacter(1L)).willReturn(true);
			given(passwordProtectionPort.protect("abc@123")).willReturn("encodedPw");
			given(signUpTransactionPort.register(any(User.class), any(UserAgreementAcceptance.class)))
					.willThrow(new EmailAlreadyExistsException());

			assertThatThrownBy(() -> authService.signUp(command))
					.isInstanceOfSatisfying(AuthException.class,
							exception -> assertThat(exception.getErrorCode())
									.isEqualTo(AuthErrorCode.EMAIL_ALREADY_EXISTS));
		}

		@Test
		@DisplayName("이메일 인증이 없으면 회원가입 시 예외가 발생한다")
		void signupFailNoVerification() {
			SignUpCommand dto = signUpCommand("test@piku.store", "abc@123", "테스트", 1L, "signup-proof-token");
			given(emailVerificationStorePort.loadProof(EmailVerificationService.hash("test@piku.store"), EmailVerificationService.hash("signup-proof-token")))
					.willReturn(Optional.empty());

			assertThatThrownBy(() -> authService.signUp(dto))
					.isInstanceOf(EmailVerificationException.class);
		}

		@Test
		@DisplayName("다른 이메일 인증 토큰으로는 회원가입을 시작하지 않는다")
		void signupRejectsMismatchedPublicTokenBeforeDatabaseLookup() {
			SignUpCommand dto = signUpCommand("test@piku.store", "abc@123", "테스트", 1L, "wrong-token");
			given(emailVerificationStorePort.loadProof(EmailVerificationService.hash("test@piku.store"),
					EmailVerificationService.hash("wrong-token")))
					.willReturn(Optional.empty());

			assertThatThrownBy(() -> authService.signUp(dto))
					.isInstanceOf(EmailVerificationException.class);

			then(checkUserUniquenessPort).shouldHaveNoInteractions();
			then(signUpTransactionPort).shouldHaveNoInteractions();
		}
	}

	@Nested
	@DisplayName("sendPasswordResetVerificationEmail")
	class SendPasswordResetVerification {

		@Test
		@DisplayName("잘못된 이메일 형식을 계정 오류로 변환하고 발송하지 않는다")
		void rejectsInvalidEmailBeforeSending() {
			assertThatThrownBy(() -> authService.sendPasswordResetVerificationEmail("not-an-email"))
					.isInstanceOfSatisfying(AuthException.class,
							exception -> assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_EMAIL));

			then(checkUserUniquenessPort).shouldHaveNoInteractions();
			then(issueVerificationEmailPort).shouldHaveNoInteractions();
			then(manageVerificationPort).shouldHaveNoInteractions();
		}
	}

	@Nested
	@DisplayName("verifyCode")
	class VerifyCode {

		@Test
		@DisplayName("잘못된 이메일 형식을 계정 오류로 변환하고 인증 기록을 조회하지 않는다")
		void rejectsInvalidEmailBeforeLoadingVerification() {
			VerifyEmailCommand command =
					new VerifyEmailCommand("not-an-email", "123456", VerificationType.PASSWORD_RESET);

			assertThatThrownBy(() -> authService.verifyCode(command))
					.isInstanceOfSatisfying(AuthException.class,
							exception -> assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_EMAIL));

			then(loadVerificationPort).shouldHaveNoInteractions();
			then(manageVerificationPort).shouldHaveNoInteractions();
		}

		@Test
		@DisplayName("유효한 인증 코드 검증에 성공한다")
		void verifySuccess() throws Exception {
			VerifyEmailCommand dto = new VerifyEmailCommand("test@piku.store", "123456", VerificationType.PASSWORD_RESET);
			Verification v = new Verification("test@piku.store", "123456", VerificationType.PASSWORD_RESET,
					LocalDateTime.now().plusMinutes(5));
			Field idField = Verification.class.getDeclaredField("id");
			idField.setAccessible(true);
			idField.set(v, 1L);

			given(loadVerificationPort.loadVerification("test@piku.store", VerificationType.PASSWORD_RESET))
					.willReturn(Optional.of(v));

			authService.verifyCode(dto);

			then(manageVerificationPort).should().removeVerification(v);
			then(recordCompletedEmailVerificationPort).should().recordCompletedVerification(any(VerifiedEmail.class));
		}

		@Test
		@DisplayName("만료된 인증 코드로 검증 시 예외가 발생한다")
		void verifyFailExpired() throws Exception {
			VerifyEmailCommand dto = new VerifyEmailCommand("test@piku.store", "123456", VerificationType.PASSWORD_RESET);
			Verification v = new Verification("test@piku.store", "123456", VerificationType.PASSWORD_RESET,
					LocalDateTime.now().plusMinutes(5));

			Field expiresField = Verification.class.getDeclaredField("expiresAt");
			expiresField.setAccessible(true);
			expiresField.set(v, LocalDateTime.now().minusMinutes(10));

			Field idField = Verification.class.getDeclaredField("id");
			idField.setAccessible(true);
			idField.set(v, 1L);

			given(loadVerificationPort.loadVerification("test@piku.store", VerificationType.PASSWORD_RESET))
					.willReturn(Optional.of(v));

			assertThatThrownBy(() -> authService.verifyCode(dto))
					.isInstanceOf(AuthException.class);
		}

		@Test
		@DisplayName("불일치 인증 코드로 검증 시 예외가 발생한다")
		void verifyFailMismatch() throws Exception {
			VerifyEmailCommand dto = new VerifyEmailCommand("test@piku.store", "999999", VerificationType.PASSWORD_RESET);
			Verification v = new Verification("test@piku.store", "123456", VerificationType.PASSWORD_RESET,
					LocalDateTime.now().plusMinutes(5));
			Field idField = Verification.class.getDeclaredField("id");
			idField.setAccessible(true);
			idField.set(v, 1L);

			given(loadVerificationPort.loadVerification("test@piku.store", VerificationType.PASSWORD_RESET))
					.willReturn(Optional.of(v));

			assertThatThrownBy(() -> authService.verifyCode(dto))
					.isInstanceOf(AuthException.class);
		}
	}

	@Nested
	@DisplayName("resetPassword")
	class ResetPassword {

		@Test
		@DisplayName("잘못된 이메일 형식을 계정 오류로 변환하고 사용자를 조회하지 않는다")
		void rejectsInvalidEmailBeforeLoadingUser() {
			ResetPasswordCommand command = new ResetPasswordCommand("not-an-email", "newPwd@1");

			assertThatThrownBy(() -> authService.resetPassword(command))
					.isInstanceOfSatisfying(AuthException.class,
							exception -> assertThat(exception.getErrorCode()).isEqualTo(AuthErrorCode.INVALID_EMAIL));

			then(loadUserForPasswordResetPort).shouldHaveNoInteractions();
			then(passwordProtectionPort).shouldHaveNoInteractions();
		}

		@Test
		@DisplayName("잘못된 비밀번호 형식을 계정 오류로 변환하고 사용자를 조회하지 않는다")
		void rejectsInvalidPasswordBeforeLoadingUser() {
			ResetPasswordCommand command = new ResetPasswordCommand("test@piku.store", "plainPassword");

			assertThatThrownBy(() -> authService.resetPassword(command))
					.isInstanceOfSatisfying(AuthException.class,
							exception -> assertThat(exception.getErrorCode())
									.isEqualTo(AuthErrorCode.INVALID_PASSWORD));

			then(loadUserForPasswordResetPort).shouldHaveNoInteractions();
			then(passwordProtectionPort).shouldHaveNoInteractions();
		}

		@Test
		@DisplayName("비밀번호 재설정에 성공한다")
		void resetSuccess() throws Exception {
			ResetPasswordCommand dto = new ResetPasswordCommand("test@piku.store", "newPwd@1");
			User user = new User("test@piku.store", "oldPw", "nick", 1L);
			given(loadUserForPasswordResetPort.loadPasswordResetUser("test@piku.store")).willReturn(Optional.of(user));

			VerifiedEmail verified = new VerifiedEmail("test@piku.store", VerificationType.PASSWORD_RESET);
			Field idField = VerifiedEmail.class.getDeclaredField("id");
			idField.setAccessible(true);
			idField.set(verified, 1L);
			given(loadCompletedEmailVerificationPort.loadLatestVerification("test@piku.store",
					VerificationType.PASSWORD_RESET))
					.willReturn(Optional.of(verified));
			given(passwordProtectionPort.protect("newPwd@1")).willReturn("encodedNew");

			authService.resetPassword(dto);

			then(recordCompletedEmailVerificationPort).should().recordCompletedVerification(verified);
		}

		@Test
		@DisplayName("존재하지 않는 사용자로 비밀번호 재설정 시 예외가 발생한다")
		void resetFailUserNotFound() {
			ResetPasswordCommand dto = new ResetPasswordCommand("unknown@piku.store", "newPwd@1");
			given(loadUserForPasswordResetPort.loadPasswordResetUser("unknown@piku.store")).willReturn(Optional.empty());

			assertThatThrownBy(() -> authService.resetPassword(dto))
					.isInstanceOf(AuthException.class);
		}
	}

	private static SignUpCommand signUpCommand(String email, String password, String nickname,
			Long fixedCharacterId, String emailVerificationToken) {
		return new SignUpCommand(email, password, nickname, fixedCharacterId, emailVerificationToken, true, true);
	}
}
