package com.pikume.back.user.application.port.out;

import com.pikume.back.user.application.dto.NicknameReservationResult;

import java.util.Optional;

public interface NicknameReservationStorePort {

	NicknameReservationResult reserve(String ownerKey, String nicknameKey, String nickname);

	Optional<NicknameReservationResult> load(String ownerKey);

	/**
	 * Returns the current matching reservation after validating both indexes.
	 * Expiry is determined by the reservation store clock. A valid reservation
	 * owned by another user raises a conflict, and inconsistent indexes raise
	 * an availability error.
	 */
	Optional<NicknameReservationResult> loadVerified(String ownerKey, String nicknameKey);

	boolean isHeldBy(String nicknameKey, String ownerKey);

	boolean releaseIfVersionMatches(String ownerKey, String nicknameKey, String version);
}
