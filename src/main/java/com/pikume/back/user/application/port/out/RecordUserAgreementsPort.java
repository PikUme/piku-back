package com.pikume.back.user.application.port.out;

import com.pikume.back.user.domain.UserAgreement;
import java.util.List;

public interface RecordUserAgreementsPort {
	void recordAgreements(List<UserAgreement> agreements);
}
