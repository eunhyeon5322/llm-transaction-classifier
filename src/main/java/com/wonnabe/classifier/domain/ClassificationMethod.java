package com.wonnabe.classifier.domain;

public enum ClassificationMethod {
	KEYWORD,
	LLM,
	// 키워드/LLM 둘 다 확신이 없어 UNCLASSIFIED로 남은 거래를 사용자가 직접 선택한 경우
	USER,
	UNCLASSIFIED
}
