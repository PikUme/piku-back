package com.pikume.back.feed.adapter.in.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import com.pikume.back.feed.application.dto.FeedCursorPage;
import com.pikume.back.feed.application.dto.FeedCursorRequest;
import com.pikume.back.feed.application.dto.FeedDiaryResult;
import com.pikume.back.feed.application.dto.FeedFriendStatus;
import com.pikume.back.feed.application.dto.FeedSortMode;
import com.pikume.back.feed.application.dto.FeedVisibility;
import com.pikume.back.feed.application.exception.FeedDiaryNotFoundException;
import com.pikume.back.feed.application.port.in.QueryFeedDetailUseCase;
import com.pikume.back.feed.application.port.in.QueryFeedPageUseCase;
import com.pikume.back.feed.application.port.in.RecordFeedClickUseCase;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.global.exception.GlobalExceptionHandler;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@DisplayName("FeedController")
class FeedControllerTest {

	@InjectMocks
	private FeedController feedController;

	@Mock
	private QueryFeedDetailUseCase queryFeedDetailUseCase;
	@Mock
	private QueryFeedPageUseCase queryFeedPageUseCase;
	@Mock
	private RecordFeedClickUseCase recordFeedClickUseCase;

	@Spy
	private FeedResponseMapper feedResponseMapper = new FeedResponseMapper();

	@Spy
	private FeedSortRequestMapper feedSortRequestMapper = new FeedSortRequestMapper();

	private MockMvc mockMvc;
	private final ProblemDetailFactory problemDetailFactory = new ProblemDetailFactory();

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders.standaloneSetup(feedController)
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
				.setControllerAdvice(
						new GlobalExceptionHandler(java.util.Optional.empty(), problemDetailFactory),
						new FeedExceptionHandler(problemDetailFactory))
				.build();
	}

	@Test
	@DisplayName("GET /api/diary는 cursor와 limit 계약으로 피드 목록을 반환한다")
	void getAllDiariesReturnsCursorPage() throws Exception {
		FeedCursorPage<FeedDiaryResult> page = new FeedCursorPage<>(
				List.of(FeedDiaryResult.builder()
						.diaryId(10L)
						.status(FeedVisibility.PUBLIC)
						.content("feed-content")
						.imgUrls(List.of("https://cdn.example/feed.jpg"))
						.date(LocalDate.of(2026, 3, 8))
						.nickname("writer")
						.avatar("https://cdn.example/avatar.png")
						.userId("writer-id")
						.createdAt(LocalDateTime.of(2026, 3, 8, 10, 0))
						.friendStatus(FeedFriendStatus.NONE)
						.commentCount(2L)
						.likeCount(5L)
						.isLiked(false)
						.build()),
				"opaque-next-cursor",
				true);
		given(queryFeedPageUseCase.queryPage(new FeedCursorRequest("cursor-token", 10), null))
				.willReturn(page);

		mockMvc.perform(get("/api/diary")
						.param("cursor", "cursor-token")
						.param("limit", "10")
						.accept(MediaType.APPLICATION_JSON))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items[0].diaryId").value(10L))
				.andExpect(jsonPath("$.items[0].content").value("feed-content"))
				.andExpect(jsonPath("$.nextCursor").value("opaque-next-cursor"))
				.andExpect(jsonPath("$.hasNext").value(true));

		verify(queryFeedPageUseCase).queryPage(new FeedCursorRequest("cursor-token", 10), null);
	}

	@Test
	@DisplayName("GET /api/diary?sort=latest는 최신순 모드로 피드 목록을 요청한다")
	void getAllDiariesPassesLatestSortMode() throws Exception {
		FeedCursorPage<FeedDiaryResult> page = new FeedCursorPage<>(List.of(), null, false);
		given(queryFeedPageUseCase.queryPage(new FeedCursorRequest(null, 20, FeedSortMode.LATEST), null))
				.willReturn(page);

		mockMvc.perform(get("/api/diary")
						.param("sort", "latest")
						.accept(MediaType.APPLICATION_JSON))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.hasNext").value(false));

		verify(queryFeedPageUseCase).queryPage(new FeedCursorRequest(null, 20, FeedSortMode.LATEST), null);
	}

	@Test
	@DisplayName("GET /api/diary?sort=recommended는 추천순 모드로 피드 목록을 요청한다")
	void getAllDiariesPassesRecommendedSortMode() throws Exception {
		FeedCursorPage<FeedDiaryResult> page = new FeedCursorPage<>(List.of(), null, false);
		given(queryFeedPageUseCase.queryPage(new FeedCursorRequest(null, 20, FeedSortMode.RECOMMENDED), null))
				.willReturn(page);

		mockMvc.perform(get("/api/diary")
						.param("sort", "recommended")
						.accept(MediaType.APPLICATION_JSON))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.hasNext").value(false));

		verify(queryFeedPageUseCase).queryPage(new FeedCursorRequest(null, 20, FeedSortMode.RECOMMENDED), null);
	}

	@Test
	@DisplayName("GET /api/diary는 알 수 없는 sort 값을 Problem Details로 거부한다")
	void getAllDiariesRejectsUnknownSortWithProblemDetails() throws Exception {
		mockMvc.perform(get("/api/diary")
						.param("sort", "unknown")
						.accept(MediaType.APPLICATION_JSON))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/feed/invalid-sort"))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.instance").value("/api/diary"));
	}

	@Test
	@DisplayName("GET /api/diary/{diaryId}는 비공개 일기 접근 시 404를 반환한다")
	void getDiaryWithPhotosReturnsNotFoundWhenDiaryIsHidden() throws Exception {
		given(queryFeedDetailUseCase.queryDetail(1L, null))
				.willThrow(new FeedDiaryNotFoundException());

		mockMvc.perform(get("/api/diary/1")
						.accept(MediaType.APPLICATION_JSON))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.status").value(404));
	}
}
