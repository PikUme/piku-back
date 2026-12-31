package com.pikume.back.user.auth.application.port.out;

import com.pikume.back.user.domain.User;
import com.pikume.back.user.domain.UserAgreementAcceptance;

public interface SignUpTransactionPort {
	User register(User user, UserAgreementAcceptance agreementAcceptance);
}
