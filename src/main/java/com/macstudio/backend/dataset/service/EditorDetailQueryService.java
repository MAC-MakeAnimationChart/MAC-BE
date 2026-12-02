package com.macstudio.backend.dataset.service;

import com.macstudio.backend.chart.dto.ChartDetailResponse;
import com.macstudio.backend.chart.repository.ChartRepository;
import com.macstudio.backend.dataset.dto.DatasetDetailResponse;
import com.macstudio.backend.dataset.repository.DatasetRepository;
import com.macstudio.backend.global.exception.ApiException;
import com.macstudio.backend.global.validation.ResourceIds;
import com.macstudio.backend.member.entity.MemberStatus;
import java.time.ZoneOffset;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 편집기용 표와 차트 설정을 소유 회원의 마지막 쓰기 시각을 변경하지 않고 읽는다. */
@Service
@Transactional(readOnly = true)
public class EditorDetailQueryService {
    private final DatasetRepository datasets;
    private final ChartRepository charts;
    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

    public EditorDetailQueryService(DatasetRepository datasets, ChartRepository charts) {
        this.datasets = datasets;
        this.charts = charts;
    }

    public DatasetDetailResponse dataset(String subject, String datasetIdValue) {
        long memberId = ResourceIds.member(subject);
        long datasetId = ResourceIds.dataset(datasetIdValue);
        var dataset = datasets.findOwnedById(datasetId, memberId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "DATASET_NOT_FOUND", "데이터셋을 찾을 수 없습니다."));
        requireActive(dataset.getMember().getStatus());
        return new DatasetDetailResponse(dataset.getId().toString(), dataset.getName(),
                Long.toString(dataset.getRevision()), dataset.getDataSchemaVersion(),
                json.readTree(dataset.getDataJson()), dataset.getRowCount(), dataset.getColumnCount(),
                dataset.getUpdatedAt().toInstant(ZoneOffset.UTC));
    }

    public ChartDetailResponse chart(String subject, String chartIdValue) {
        long memberId = ResourceIds.member(subject);
        long chartId = ResourceIds.chart(chartIdValue);
        var detail = charts.findOwnedDetail(chartId, memberId).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "CHART_NOT_FOUND", "차트를 찾을 수 없습니다."));
        requireActive(detail.getOwnerStatus());
        var chart = detail.getChart();
        return new ChartDetailResponse(chart.getId().toString(), detail.getDatasetId().toString(),
                chart.getTitle(), chart.getChartType(), Long.toString(chart.getRevision()),
                chart.getFigureSchemaVersion(), json.readTree(chart.getFigureJson()),
                chart.getUpdatedAt().toInstant(ZoneOffset.UTC));
    }

    private static void requireActive(MemberStatus status) {
        if (status != MemberStatus.ACTIVE) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "현재 회원을 인증할 수 없습니다.");
        }
    }
}
