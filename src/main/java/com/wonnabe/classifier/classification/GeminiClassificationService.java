package com.wonnabe.classifier.classification;

import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import com.wonnabe.classifier.domain.Category;
import com.wonnabe.classifier.domain.ClassificationMethod;

/**
 * 키워드로 못 잡은 가맹점명을 Gemini API로 2차 분류한다.
 * 같은 가맹점명에 대한 결과는 Redis에 캐싱되어, 동일 가맹점명 재호출 시 API를 다시 부르지 않는다.
 */
@Service
public class GeminiClassificationService {

	private static final Logger log = LoggerFactory.getLogger(GeminiClassificationService.class);

	private static final String SYSTEM_INSTRUCTION = """
			You are a classifier for Korean card transaction merchant names.
			Given a merchant name (and optionally its business type), respond with exactly ONE of
			these codes and nothing else - no punctuation, no explanation, lowercase only:
			food, transport, shopping, culture, travel, other, unknown.
			Use travel only for hotels, lodging, travel agencies, or travel-booking platforms
			(e.g. hotels, resorts, Agoda, Booking.com) - not for airlines or airport transit, which are transport.
			When a REAL-WORLD CATEGORY line is given (from an external map/business directory, not a guess),
			trust it over your own assumption about the name - it describes what the business actually is.
			"other" is for businesses you CAN identify but that genuinely do not fit food/transport/shopping/
			culture/travel (e.g. insurance, pension, bank fees, government agencies).
			Do not guess from superficial patterns in the name or amount alone (e.g. do not assume a small
			repeated payment is a leisure/arcade business just because of its price) - some opaque brand
			names (e.g. Korean claw-machine/arcade chains) genuinely cannot be identified from the name alone.
			If you have no real signal to go on - no useful business type, no real-world category reference,
			and the name itself gives no genuine clue what the business is - respond with unknown instead of
			guessing. It is better to say unknown than to force a confident-looking wrong answer.
			""";

	private final RestClient restClient;
	private final String model;
	private final String apiKey;

	public GeminiClassificationService(
			@Value("${gemini.base-url}") String baseUrl,
			@Value("${gemini.model}") String model,
			@Value("${gemini.api-key}") String apiKey) {
		this.restClient = RestClient.builder().baseUrl(baseUrl).build();
		this.model = model;
		this.apiKey = apiKey;
	}

	/**
	 * 429(rate limit) 등으로 실패하면 UNCLASSIFIED를 리턴하는데, 이 결과까지 캐싱되면
	 * 같은 가맹점명은 재시도할 때마다 Gemini를 다시 부르지 않고 캐시된 실패를 그대로 돌려줘서
	 * 영영 재분류가 안 되는 문제가 있었다. unless로 LLM 분류 성공 시에만 캐싱하도록 제한.
	 * kakaoCategory는 가맹점명 식별자의 일부가 아니라 "분류 힌트"라서 캐시 키에는 넣지 않는다.
	 *
	 * 11/29: 거래 건수·평균금액 기반 힌트(occurrenceCount/averageAmount)는 같은 가게를 여러 번
	 * 방문한 경우에만 효과가 있고(1회성 방문 8건은 개선 없음, docs/experiments.md "11/17 재검토"
	 * 참고) 이 173건에 맞춰 튜닝된 것이라 일반화 근거가 약해서 제거함. 카카오 로컬 API로 실제
	 * 업종을 조회하는 게 가맹점명과 무관하게 적용되는 더 정직한 신호라 그쪽만 남김.
	 */
	@Cacheable(value = "merchantCategory", key = "#merchantName + '|' + #merchantStoreType",
			unless = "#result.method() != T(com.wonnabe.classifier.domain.ClassificationMethod).LLM")
	public ClassificationResult classify(String merchantName, String merchantStoreType, String kakaoCategory) {
		String userText = "가맹점명: " + merchantName
				+ (merchantStoreType == null || merchantStoreType.isBlank() ? "" : "\n업종: " + merchantStoreType)
				+ (kakaoCategory == null || kakaoCategory.isBlank() ? "" : "\n실제 업종(지도 등록 기준): " + kakaoCategory);

		GeminiRequest request = new GeminiRequest(
				new GeminiRequest.SystemInstruction(List.of(new GeminiRequest.Part(SYSTEM_INSTRUCTION))),
				List.of(new GeminiRequest.Content("user", List.of(new GeminiRequest.Part(userText))))
		);

		try {
			GeminiResponse response = restClient.post()
					.uri("/models/{model}:generateContent", model)
					.header("x-goog-api-key", apiKey)
					.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
					.body(request)
					.retrieve()
					.body(GeminiResponse.class);

			String text = response.candidates().get(0).content().parts().get(0).text();
			Category category = parseCategory(text);
			if (category == null) {
				if (text != null && "unknown".equals(text.trim().toLowerCase(Locale.ROOT))) {
					log.info("Gemini had no real signal for merchant '{}', left UNCLASSIFIED for user review", merchantName);
				} else {
					log.warn("Gemini returned unparseable category '{}' for merchant '{}'", text, merchantName);
				}
				return new ClassificationResult(null, ClassificationMethod.UNCLASSIFIED);
			}
			return new ClassificationResult(category, ClassificationMethod.LLM);
		} catch (Exception e) {
			log.warn("Gemini classification failed for merchant '{}': {}", merchantName, e.getMessage());
			return new ClassificationResult(null, ClassificationMethod.UNCLASSIFIED);
		}
	}

	// package-private: 테스트에서 직접 검증하기 위해 private을 풀어둠
	Category parseCategory(String text) {
		if (text == null) {
			return null;
		}
		String normalized = text.trim().toLowerCase(Locale.ROOT);
		for (Category category : Category.values()) {
			if (category.name().toLowerCase(Locale.ROOT).equals(normalized)) {
				return category;
			}
		}
		return null;
	}
}
