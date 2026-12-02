package com.macstudio.backend.chart.dto;

import java.time.Instant;
import tools.jackson.databind.JsonNode;

/** 편집기를 복원할 차트 옵션과 공유 표 데이터셋의 식별자다. */
public record ChartDetailResponse(String chartId, String datasetId, String title, String chartType,
        String revision, int figureSchemaVersion, JsonNode figure, Instant updatedAt) {}
