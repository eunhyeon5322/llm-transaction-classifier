package com.wonnabe.classifier.classification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * 가맹점명으로 카카오 로컬 키워드 검색을 호출해, 실제 지도에 등록된 업종 정보(category_name)를
 * 가져온다. LLM이 상호명만 보고 추측하기 전에, 실제 업종 사실을 먼저 알려주기 위한 보강 단계.
 * 가맹점명이 추상적인 법인명/PG사 경유 결제라 지도에 없는 경우는 null을 돌려주고,
 * 호출하는 쪽에서 그대로 LLM 추론으로 넘어간다.
 */
@Service
public class KakaoLocalService {

	private static final Logger log = LoggerFactory.getLogger(KakaoLocalService.class);

	private final RestClient restClient;
	private final String apiKey;

	public KakaoLocalService(
			@Value("${kakao.base-url}") String baseUrl,
			@Value("${kakao.rest-api-key}") String apiKey) {
		this.restClient = RestClient.builder().baseUrl(baseUrl).build();
		this.apiKey = apiKey;
	}

	@Cacheable(value = "kakaoCategory", unless = "#result == null")
	public String searchCategory(String merchantName) {
		if (apiKey == null || apiKey.isBlank()) {
			return null;
		}
		String query = normalize(merchantName);
		if (query.isBlank()) {
			return null;
		}

		try {
			KakaoLocalResponse response = restClient.get()
					.uri(uriBuilder -> uriBuilder.path("/v2/local/search/keyword.json")
							.queryParam("query", query)
							.queryParam("size", 1)
							.build())
					.header("Authorization", "KakaoAK " + apiKey)
					.retrieve()
					.body(KakaoLocalResponse.class);

			if (response == null || response.documents() == null || response.documents().isEmpty()) {
				return null;
			}
			return response.documents().get(0).categoryName();
		} catch (Exception e) {
			log.warn("Kakao local search failed for merchant '{}': {}", merchantName, e.getMessage());
			return null;
		}
	}

	// package-private: 테스트에서 직접 검증하기 위해 private을 풀어둠
	// "(주)", "주식회사"는 검색 매칭에 방해만 되는 법인격 표시라 제거
	String normalize(String merchantName) {
		if (merchantName == null) {
			return "";
		}
		return merchantName
				.replace("(주)", "")
				.replace("주식회사", "")
				.trim();
	}
}
