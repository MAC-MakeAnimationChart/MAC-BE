package com.macstudio.backend.chart.service;

import com.macstudio.backend.chart.dto.ChartCreateCommand;
import com.macstudio.backend.chart.dto.ChartPatchCommand;
import com.macstudio.backend.global.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 새 차트의 필수 figure 설정과 렌더링 기준 dataset revision을 검증한다. */
@Component
public class ChartCreationValidator {
    private final ChartUpdateValidator figureValidator;
    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    public ChartCreationValidator(ChartUpdateValidator figureValidator) {
        this.figureValidator = figureValidator;
    }

    public PreparedChartCreate validate(ChartCreateCommand command) {
        long expectedDatasetRevision = ChartUpdateValidator.positiveLong(
                command.expectedDatasetRevision(), "INVALID_DATASET_REVISION");
        if (command.chartType() == null || command.chartType().isBlank()
                || command.figure() == null || command.figureSchemaVersion() < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CHART_CREATE",
                    "차트 종류와 figure 설정을 확인해 주세요.");
        }
        var prepared = figureValidator.validate(new ChartPatchCommand("1", command.title(),
                command.chartType(), command.figureSchemaVersion(), command.figure()));
        String title = prepared.title() == null ? "" : prepared.title();
        return new PreparedChartCreate(expectedDatasetRevision, title, prepared.chartType(),
                prepared.figureSchemaVersion(), prepared.figureJson(), prepared.figureSizeBytes());
    }

    /** MySQL JSON의 키 정렬과 공백 정규화를 고려해 재시도 명령이 최초 명령과 같은지 비교한다. */
    public boolean sameStoredJson(String stored, String incoming) {
        return stored.equals(incoming) || json.readTree(stored).equals(json.readTree(incoming));
    }

    public record PreparedChartCreate(
            long expectedDatasetRevision,
            String title,
            String chartType,
            int figureSchemaVersion,
            String figureJson,
            long figureSizeBytes
    ) {}
}
