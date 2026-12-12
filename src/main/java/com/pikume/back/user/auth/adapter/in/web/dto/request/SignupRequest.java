package com.pikume.back.user.auth.adapter.in.web.dto.request;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.pikume.back.user.domain.UserAgreementAcceptance;
import com.pikume.back.user.domain.UserAgreementType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@SignupRequest.ValidAgreementSelection
@Getter
@Setter
@NoArgsConstructor
public class SignupRequest {

	@NotBlank(message = "이메일은 필수 값입니다.")
	private String email;
	@NotBlank(message = "비밀번호는 필수 값입니다.")
	private String password;
	private String nickname;
	@NotNull(message = "캐릭터 선택은 필수입니다.")
	private Long fixedCharacterId;
	@NotBlank(message = "이메일 인증 토큰은 필수 값입니다.")
	private String emailVerificationToken;
	@JsonInclude(JsonInclude.Include.NON_NULL)
	@Schema(implementation = AgreementsSchema.class, requiredMode = Schema.RequiredMode.REQUIRED)
	private JsonNode agreements;

	public SignupRequest(String email, String password, String nickname, Long fixedCharacterId,
			String emailVerificationToken) {
		this.email = email;
		this.password = password;
		this.nickname = nickname;
		this.fixedCharacterId = fixedCharacterId;
		this.emailVerificationToken = emailVerificationToken;
	}

	public boolean termsAccepted() {
		return strictBoolean("terms");
	}

	public boolean privacyAccepted() {
		return strictBoolean("privacy");
	}

	public static Map<String, String> agreementFieldErrors(Iterable<UserAgreementType> missingTypes) {
		Map<String, String> fieldErrors = new LinkedHashMap<>();
		for (UserAgreementType missingType : missingTypes) {
			switch (missingType) {
				case TERMS -> fieldErrors.put("agreements.terms", "이용약관에 동의해 주세요.");
				case PRIVACY -> fieldErrors.put("agreements.privacy", "개인정보 처리방침에 동의해 주세요.");
			}
		}
		return Collections.unmodifiableMap(fieldErrors);
	}

	private boolean strictBoolean(String name) {
		if (agreements == null || !agreements.isObject()) {
			return false;
		}
		JsonNode value = agreements.get(name);
		return value != null && value.isBoolean() && value.booleanValue();
	}

	@Schema(name = "SignupAgreements")
	public static class AgreementsSchema {
		@Schema(description = "이용약관 동의", requiredMode = Schema.RequiredMode.REQUIRED)
		public boolean terms;

		@Schema(description = "개인정보 처리방침 동의", requiredMode = Schema.RequiredMode.REQUIRED)
		public boolean privacy;
	}

	@Constraint(validatedBy = AgreementSelectionValidator.class)
	@Target(ElementType.TYPE)
	@Retention(RetentionPolicy.RUNTIME)
	public @interface ValidAgreementSelection {
		String message() default "필수 동의 항목을 확인해 주세요.";

		Class<?>[] groups() default {};

		Class<? extends Payload>[] payload() default {};
	}

	public static class AgreementSelectionValidator
			implements ConstraintValidator<ValidAgreementSelection, SignupRequest> {
		@Override
		public boolean isValid(SignupRequest request, ConstraintValidatorContext context) {
			if (request == null) {
				return true;
			}

			Map<String, String> fieldErrors = agreementFieldErrors(UserAgreementAcceptance.missingTypesForSignup(
					request.termsAccepted(), request.privacyAccepted()));
			if (fieldErrors.isEmpty()) {
				return true;
			}

			context.disableDefaultConstraintViolation();
			for (Map.Entry<String, String> fieldError : fieldErrors.entrySet()) {
				String[] path = fieldError.getKey().split("\\.", 2);
				context.buildConstraintViolationWithTemplate(fieldError.getValue())
						.addPropertyNode(path[0])
						.addPropertyNode(path[1])
						.addConstraintViolation();
			}
			return false;
		}
	}
}
