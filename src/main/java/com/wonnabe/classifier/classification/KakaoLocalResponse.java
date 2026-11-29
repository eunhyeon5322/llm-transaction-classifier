package com.wonnabe.classifier.classification;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
record KakaoLocalResponse(List<Document> documents) {

	@JsonIgnoreProperties(ignoreUnknown = true)
	record Document(
			@JsonProperty("place_name") String placeName,
			@JsonProperty("category_name") String categoryName) {
	}
}
