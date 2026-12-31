package com.pikume.back.notification.adapter.out.persistence;

import com.pikume.back.notification.domain.FcmToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface FcmTokenJpaRepository extends JpaRepository<FcmToken, Long> {
	List<FcmToken> findAllByUserId(String userId);
	void deleteByToken(String token);

	@Query("select f.registrationId from FcmToken f where f.userId = :userId and f.deviceId = :deviceId order by f.id")
	List<String> findRegistrationIds(@Param("userId") String userId, @Param("deviceId") String deviceId);

	@Modifying(clearAutomatically = true)
	@Query("update FcmToken f set f.token = :token, f.registrationId = :nextId "
			+ "where f.userId = :userId and f.deviceId = :deviceId and f.registrationId = :previousId")
	int replaceRegistration(@Param("userId") String userId, @Param("deviceId") String deviceId,
			@Param("previousId") String previousId, @Param("token") String token, @Param("nextId") String nextId);

	@Modifying(clearAutomatically = true)
	@Query("delete from FcmToken f where f.registrationId in :ids")
	void deleteRegistrations(@Param("ids") List<String> ids);
}
