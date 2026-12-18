package com.pikume.back.notification.adapter.out.push;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.Message;
import com.pikume.back.notification.application.exception.PushNotificationDeliveryException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

class FcmPushAdapterSdkTest {

	private final FcmPushAdapter adapter = new FcmPushAdapter();

	@Test
	@DisplayName("FCM SDK에 대상 토큰과 알림 데이터를 전달한다")
	void sendsMessageWithExpectedData() throws Exception {
		FirebaseMessaging messaging = mock(FirebaseMessaging.class);
		try (MockedStatic<FirebaseMessaging> firebase = mockStatic(FirebaseMessaging.class)) {
			firebase.when(FirebaseMessaging::getInstance).thenReturn(messaging);

			adapter.deliverPushNotification("test-target", "test-body");

			ArgumentCaptor<Message> message = ArgumentCaptor.forClass(Message.class);
			verify(messaging).send(message.capture());
			assertThat(ReflectionTestUtils.getField(message.getValue(), "token")).isEqualTo("test-target");
			assertThat(ReflectionTestUtils.getField(message.getValue(), "data"))
					.isEqualTo(Map.of("title", "PikUme 알림", "body", "test-body", "url", "/notifications"));
		}
	}

	@Test
	@DisplayName("FCM SDK 전송 예외를 알림 전송 예외로 변환한다")
	void wrapsMessagingFailure() throws Exception {
		FirebaseMessaging messaging = mock(FirebaseMessaging.class);
		FirebaseMessagingException failure = mock(FirebaseMessagingException.class);
		given(messaging.send(any(Message.class))).willThrow(failure);

		try (MockedStatic<FirebaseMessaging> firebase = mockStatic(FirebaseMessaging.class)) {
			firebase.when(FirebaseMessaging::getInstance).thenReturn(messaging);

			assertThatThrownBy(() -> adapter.deliverPushNotification("test-target", "test-body"))
					.isInstanceOf(PushNotificationDeliveryException.class)
					.hasCause(failure);
		}
	}
}
