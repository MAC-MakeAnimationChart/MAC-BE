package com.macstudio.backend.dataset.dto;

import java.time.Instant;
import tools.jackson.databind.JsonNode;

/** 표 편집과 같은 데이터셋의 새 차트 생성에 사용하는 현재 저장본이다. */
public record DatasetDetailResponse(String datasetId, String name, String revision,
        int dataSchemaVersion, JsonNode data, int rowCount, int columnCount, Instant updatedAt) {}
