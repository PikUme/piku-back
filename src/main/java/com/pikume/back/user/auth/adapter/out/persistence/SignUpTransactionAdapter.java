package com.pikume.back.user.auth.adapter.out.persistence;

import com.pikume.back.user.application.port.out.RecordUserAccountPort;
import com.pikume.back.user.application.port.out.RecordUserAgreementsPort;
import com.pikume.back.user.auth.application.port.out.SignUpTransactionPort;
import com.pikume.back.user.domain.User;
import com.pikume.back.user.domain.UserAgreementAcceptance;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;

@Component
public class SignUpTransactionAdapter implements SignUpTransactionPort {

	private final RecordUserAccountPort accounts;
	private final RecordUserAgreementsPort agreements;
	private final TransactionTemplate transaction;

	public SignUpTransactionAdapter(RecordUserAccountPort accounts, RecordUserAgreementsPort agreements,
			PlatformTransactionManager manager) {
		this.accounts = accounts;
		this.agreements = agreements;
		this.transaction = new TransactionTemplate(manager);
	}

	@Override
	public User register(User user, UserAgreementAcceptance agreementAcceptance) {
		Objects.requireNonNull(agreementAcceptance);
		return transaction.execute(status -> {
			User saved = accounts.recordUserAccount(user);
			agreements.recordAgreements(agreementAcceptance.forUser(saved.getId()));
			return saved;
		});
	}
}
