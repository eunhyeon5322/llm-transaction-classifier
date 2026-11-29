package com.wonnabe.classifier.classification;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 카카오 로컬 API 호출(RestClient)은 네트워크와 키가 필요해 단위 테스트 대상에서 제외하고,
 * 검색어 전처리(normalize) 로직만 검증한다.
 */
class KakaoLocalServiceTest {

	private final KakaoLocalService service = new KakaoLocalService("https://dapi.kakao.com", "test-key");

	@Test
	void 법인격_표시를_제거하고_검색어를_정리한다() {
		assertThat(service.normalize("(주)지에스리테일")).isEqualTo("지에스리테일");
		assertThat(service.normalize("주식회사 썬토이")).isEqualTo("썬토이");
	}

	@Test
	void null이면_빈_문자열을_반환한다() {
		assertThat(service.normalize(null)).isEmpty();
	}
}
