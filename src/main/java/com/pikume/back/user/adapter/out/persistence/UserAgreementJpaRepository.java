package com.pikume.back.user.adapter.out.persistence;

import com.pikume.back.user.domain.UserAgreement;
import com.pikume.back.user.domain.UserAgreementId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

public interface UserAgreementJpaRepository extends JpaRepository<UserAgreement, UserAgreementId> {
	@Modifying
	@Transactional
	@Query(value = """
			INSERT INTO user_agreements (user_id, agreement_type, agreement_version, accepted_at)
			VALUES (:userId, :agreementType, :agreementVersion, :acceptedAt)
			ON DUPLICATE KEY UPDATE accepted_at = user_agreements.accepted_at
			""", nativeQuery = true)
	int insertIfAbsent(
			@Param("userId") String userId,
			@Param("agreementType") String agreementType,
			@Param("agreementVersion") String agreementVersion,
			@Param("acceptedAt") LocalDateTime acceptedAt);
}
