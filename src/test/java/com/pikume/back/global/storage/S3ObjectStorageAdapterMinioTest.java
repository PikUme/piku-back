package com.pikume.back.global.storage;

import com.pikume.back.global.config.S3Config;
import com.pikume.back.global.dto.UploadedFileData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class S3ObjectStorageAdapterMinioTest {

	private static final String ACCESS_KEY = "test-access";
	private static final String SECRET_KEY = "test-secret-key";

	@Container
	private static final GenericContainer<?> MINIO = new GenericContainer<>("minio/minio@sha256:d249d1fb6966de4d8ad26c04754b545205ff15a62e4fd19ebd0f26fa5baacbc0")
			.withExposedPorts(9000)
			.withEnv("MINIO_ROOT_USER", ACCESS_KEY)
			.withEnv("MINIO_ROOT_PASSWORD", SECRET_KEY)
			.withCommand("server", "/data")
			.waitingFor(Wait.forHttp("/minio/health/ready").forStatusCode(200));

	@Test
	@DisplayName("로컬 MinIO에 저장한 객체를 SDK와 서명 URL로 읽는다")
	void storesAndReadsObjectThroughSdkAndSignedUrl() throws Exception {
		URI endpoint = URI.create("http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000));
		StorageProperties properties = new StorageProperties("minio", endpoint.toString(), endpoint.toString(),
				"us-east-1", ACCESS_KEY, SECRET_KEY, "sdk-compatibility");
		byte[] bytes = "storage compatibility".getBytes(StandardCharsets.UTF_8);

		try (S3Client client = new S3Config(properties).s3Client()) {
			S3ObjectStorageAdapter adapter = new S3ObjectStorageAdapter(client, properties);
			String key = adapter.storeObject(new UploadedFileData("test.txt", "text/plain", bytes),
					"private/test.txt", "private, max-age=60");

			assertThat(key).isEqualTo("private/test.txt");
			assertThat(adapter.loadObject(key)).isEqualTo(bytes);

			String signedUrl = adapter.resolveObjectUrl(key, false);
			assertThat(signedUrl).isNotNull();
			HttpResponse<byte[]> response = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build().send(
					HttpRequest.newBuilder(URI.create(signedUrl)).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
			assertThat(response.statusCode()).isEqualTo(200);
			assertThat(response.body()).isEqualTo(bytes);
		}
	}
}
