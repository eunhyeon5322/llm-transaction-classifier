package com.wonnabe.classifier.classification;

import java.math.BigDecimal;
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
			these category codes and nothing else - no punctuation, no explanation, lowercase only:
			food, transport, shopping, culture, travel, other.
			Use travel only for hotels, lodging, travel agencies, or travel-booking platforms
			(e.g. hotels, resorts, Agoda, Booking.com) - not for airlines or airport transit, which are transport.
			Some merchant names are opaque brand names that give no hint about the business
			(e.g. Korean claw-machine/arcade/coin-karaoke chains). When a REFERENCE line is given,
			use it: if the same merchant name has many transactions at a small amount
			(roughly 1,000-5,000 KRW) repeated several times, treat it as a strong hint that this is a
			per-play leisure/amusement business (claw machine, arcade, coin karaoke) and classify it as culture.
			If the merchant name gives no clue and there is no such reference pattern, respond with other.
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
	 * occurrenceCount/averageAmount는 가맹점명 식별자의 일부가 아니라 "분류 힌트"라서
	 * 캐시 키에는 넣지 않는다 - 매번 거래가 쌓일 때마다 평균이 미세하게 바뀌어 캐시가
	 * 거의 항상 미스나는 걸 막기 위함(의도적 트레이드오프, 약간의 통계 staleness는 허용).
	 */
	@Cacheable(value = "merchantCategory", key = "#merchantName + '|' + #merchantStoreType",
			unless = "#result.method() != T(com.wonnabe.classifier.domain.ClassificationMethod).LLM")
	public ClassificationResult classify(String merchantName, String merchantStoreType,
			int occurrenceCount, BigDecimal averageAmount) {
		String userText = "가맹점명: " + merchantName
				+ (merchantStoreType == null || merchantStoreType.isBlank() ? "" : "\n업종: " + merchantStoreType)
				+ (occurrenceCount > 1 && averageAmount != null
						? "\n참고: 이 가맹점명으로 거래가 총 " + occurrenceCount + "건 있고 평균 결제금액은 "
								+ averageAmount.abs().longValue() + "원이다."
						: "");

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
				log.warn("Gemini returned unparseable category '{}' for merchant '{}'", text, merchantName);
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
