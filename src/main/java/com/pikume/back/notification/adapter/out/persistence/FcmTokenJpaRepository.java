package com.pikume.back.notification.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.pikume.back.notification.domain.FcmToken;

import java.util.List;

public interface FcmTokenJpaRepository extends JpaRepository<FcmToken, Long> {

	List<FcmToken> findAllByUserId(String userId);

	void deleteByToken(String token);

	@Query("select f.id from FcmToken f where (f.userId = :userId or (f.userId is null and :userId is null)) "
			+ "and (f.deviceId = :deviceId or (f.deviceId is null and :deviceId is null)) order by f.id")
	List<Long> findRegistrationIds(@Param("userId") String userId, @Param("deviceId") String deviceId);

	@Modifying(clearAutomatically = true)
	@Query("delete from FcmToken f where (f.userId = :userId or (f.userId is null and :userId is null)) "
			+ "and (f.deviceId = :deviceId or (f.deviceId is null and :deviceId is null)) and f.id <> :newId")
	void deleteOtherRegistrations(@Param("userId") String userId, @Param("deviceId") String deviceId,
			@Param("newId") Long newId);

	@Modifying(clearAutomatically = true)
	@Query("delete from FcmToken f where f.id in :ids")
	void deleteRegistrations(@Param("ids") List<Long> ids);
}
