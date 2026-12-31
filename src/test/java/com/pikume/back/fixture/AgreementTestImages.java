package com.pikume.back.fixture;

import java.util.ResourceBundle;

public final class AgreementTestImages {
	private static final ResourceBundle IMAGES = ResourceBundle.getBundle("agreement-test-images");

	public static final String MYSQL = IMAGES.getString("mysql");
	public static final String REDIS = IMAGES.getString("redis");

	private AgreementTestImages() {
	}
}
