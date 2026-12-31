package com.pikume.back.user.adapter.out.persistence;

import com.pikume.back.user.application.port.out.RecordUserAgreementsPort;
import com.pikume.back.user.domain.UserAgreement;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Repository
@RequiredArgsConstructor
@Transactional
public class UserAgreementPersistenceAdapter implements RecordUserAgreementsPort {
	private final UserAgreementJpaRepository repository;

	@Override
	public void recordAgreements(List<UserAgreement> agreements) {
		for (UserAgreement agreement : agreements) {
			repository.insertIfAbsent(agreement.userId(), agreement.agreementType().name(),
				agreement.agreementVersion(), agreement.acceptedAt());
		}
	}
}
