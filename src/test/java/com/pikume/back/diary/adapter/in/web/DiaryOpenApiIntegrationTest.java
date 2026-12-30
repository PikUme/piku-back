package com.pikume.back.diary.adapter.in.web;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(addFilters = false)
@DisplayName("Diary generated OpenAPI")
class DiaryOpenApiIntegrationTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private ObjectMapper objectMapper;

	@Test
	@DisplayName("생성된 일기 등록 스키마는 필수 diary와 선택 photos·imageInfos를 표현한다")
	void generatedCreateSchemaDocumentsOptionalPhotos() throws Exception {
		JsonNode document = generatedOpenApi();

		JsonNode createOperation = document.path("paths")
				.path("/api/diary")
				.path("post");
		JsonNode requestBody = createOperation.path("requestBody");
		assertThat(requestBody.path("required").asBoolean()).isTrue();

		JsonNode multipartSchema = resolveReference(document, requestBody
				.path("content")
				.path("multipart/form-data")
				.path("schema"));
		assertThat(fieldNames(multipartSchema.path("properties")))
				.contains("diary", "photos");
		assertThat(textValues(multipartSchema.path("required")))
				.contains("diary")
				.doesNotContain("photos");

		JsonNode diarySchema = resolveReference(document, multipartSchema.path("properties").path("diary"));
		assertThat(textValues(diarySchema.path("required")))
				.contains("status", "content", "date")
				.doesNotContain("imageInfos");
		assertThat(schemaTypes(diarySchema.path("properties").path("imageInfos")))
				.containsExactlyInAnyOrder("array", "null");
	}

	@Test
	@DisplayName("생성된 일기 등록 응답은 201과 기존 응답 필드를 표현한다")
	void generatedCreateResponseDocumentsCreatedStatus() throws Exception {
		JsonNode document = generatedOpenApi();

		JsonNode responses = document.path("paths")
				.path("/api/diary")
				.path("post")
				.path("responses");
		assertThat(fieldNames(responses))
				.contains("201")
				.doesNotContain("200");

		JsonNode createdSchema = resolveReference(document, responses.path("201")
				.path("content")
				.path("application/json")
				.path("schema"));
		assertThat(fieldNames(createdSchema.path("properties")))
				.contains("diaryId", "content");
	}

	@Test
	@DisplayName("생성된 일기 등록 명세는 diary multipart 파트를 application/json으로 인코딩한다")
	void generatedCreateSchemaDocumentsDiaryJsonPartEncoding() throws Exception {
		JsonNode document = generatedOpenApi();

		JsonNode diaryEncoding = document.path("paths")
				.path("/api/diary")
				.path("post")
				.path("requestBody")
				.path("content")
				.path("multipart/form-data")
				.path("encoding")
				.path("diary");

		assertThat(diaryEncoding.path("contentType").asText()).isEqualTo("application/json");
	}

	private JsonNode generatedOpenApi() throws Exception {
		String response = mockMvc.perform(get("/v3/api-docs"))
				.andExpect(status().isOk())
				.andReturn()
				.getResponse()
				.getContentAsString();
		return objectMapper.readTree(response);
	}

	private JsonNode resolveReference(JsonNode document, JsonNode schema) {
		if (!schema.hasNonNull("$ref")) {
			return schema;
		}
		String reference = schema.path("$ref").asText();
		String schemaName = reference.substring(reference.lastIndexOf('/') + 1);
		return document.path("components").path("schemas").path(schemaName);
	}

	private Iterable<String> fieldNames(JsonNode node) {
		return () -> node.properties().stream().map(java.util.Map.Entry::getKey).iterator();
	}

	private Iterable<String> textValues(JsonNode node) {
		return () -> StreamSupport.stream(node.spliterator(), false)
				.map(JsonNode::asText)
				.iterator();
	}

	private List<String> schemaTypes(JsonNode schema) {
		JsonNode type = schema.path("type");
		if (type.isArray()) {
			return StreamSupport.stream(type.spliterator(), false)
					.map(JsonNode::asText)
					.toList();
		}
		return type.isTextual() ? List.of(type.asText()) : List.of();
	}
}
