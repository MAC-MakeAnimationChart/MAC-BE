package com.macstudio.backend.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.macstudio.backend.chart.entity.Chart;
import com.macstudio.backend.chart.repository.ChartRepository;
import com.macstudio.backend.dataset.controller.EditorDetailController;
import com.macstudio.backend.dataset.entity.Dataset;
import com.macstudio.backend.dataset.repository.DatasetRepository;
import com.macstudio.backend.dataset.service.EditorDetailQueryService;
import com.macstudio.backend.global.exception.ApiException;
import com.macstudio.backend.member.entity.Member;
import com.macstudio.backend.member.entity.MemberStatus;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class EditorDetailQueryTests {
    private final DatasetRepository datasets = mock(DatasetRepository.class);
    private final ChartRepository charts = mock(ChartRepository.class);
    private final EditorDetailQueryService service = new EditorDetailQueryService(datasets, charts);
    private final EditorDetailController controller = new EditorDetailController(service);
    private final Member member = Member.createEmailMember("test@example.invalid", "test-hash");
    private final Dataset dataset = Dataset.create(member, UUID.randomUUID(), "테스트", 1,
            "{\"headers\":[\"x\"],\"rows\":[[12.50000000000000001],[true],[null]]}", 56, 3, 1);
    private final LocalDateTime lastWrite = LocalDateTime.of(2026, 9, 17, 12, 30);
    private final Jwt jwt = Jwt.withTokenValue("unit-test").header("alg", "HS256").subject("7").build();
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void returnsEditableTableWithoutRefreshingRetentionOrExposingInternalFields() {
        ReflectionTestUtils.setField(dataset, "id", 11L);
        ReflectionTestUtils.setField(dataset, "updatedAt", lastWrite);
        when(datasets.findOwnedById(11L, 7L)).thenReturn(Optional.of(dataset));

        var response = controller.dataset(jwt, "11");
        var result = response.getBody();
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(result.datasetId()).isEqualTo("11");
        assertThat(result.revision()).isEqualTo("1");
        assertThat(result.data().get("headers").get(0).asString()).isEqualTo("x");
        assertThat(result.data().get("rows").get(0).get(0).decimalValue())
                .isEqualByComparingTo("12.50000000000000001");
        assertThat(result.data().get("rows").get(1).get(0).isBoolean()).isTrue();
        assertThat(result.data().get("rows").get(2).get(0).isNull()).isTrue();
        assertThat(json.writeValueAsString(result)).doesNotContain("memberId", "creationRequestId", "thumbnailKey");
        assertThat(dataset.getUpdatedAt()).isEqualTo(lastWrite);
    }

    @Test
    void returnsOnlyChartSettingsAndDatasetIdToRestoreEditor() {
        Chart chart = Chart.create(dataset, "비교", "GROUPED_BAR", 2, "{\"valueCols\":[0,2]}");
        ReflectionTestUtils.setField(chart, "id", 21L);
        chart.attachThumbnail("dev/chart-thumbnails/21/private", 120, "image/png", 1);
        ReflectionTestUtils.setField(chart, "updatedAt", lastWrite);
        var detail = mock(ChartRepository.OwnedChartDetail.class);
        when(detail.getOwnerStatus()).thenReturn(MemberStatus.ACTIVE);
        when(detail.getChart()).thenReturn(chart);
        when(detail.getDatasetId()).thenReturn(11L);
        when(charts.findOwnedDetail(21L, 7L)).thenReturn(Optional.of(detail));

        var response = controller.chart(jwt, "21");
        var result = response.getBody();
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(result.datasetId()).isEqualTo("11");
        assertThat(result.chartId()).isEqualTo("21");
        assertThat(result.chartType()).isEqualTo("GROUPED_BAR");
        assertThat(result.figureSchemaVersion()).isEqualTo(2);
        assertThat(result.revision()).isEqualTo("1");
        assertThat(result.figure().get("valueCols").get(1).intValue()).isEqualTo(2);
        assertThat(json.writeValueAsString(result)).doesNotContain("private", "thumbnailKey", "headers", "rows");
        assertThat(chart.getUpdatedAt()).isEqualTo(lastWrite);
        verifyNoInteractions(datasets);
    }

    @Test
    void unavailableResourcesReturnTheSameErrorAsUnownedOnes() {
        assertThatThrownBy(() -> service.dataset("8", "11")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("DATASET_NOT_FOUND"));
        assertThatThrownBy(() -> service.chart("8", "21")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("CHART_NOT_FOUND"));
    }

    @Test
    void inactiveOwnerCannotRetrieveEitherDocument() {
        member.beginDeletion();
        when(datasets.findOwnedById(11L, 7L)).thenReturn(Optional.of(dataset));
        var detail = mock(ChartRepository.OwnedChartDetail.class);
        when(detail.getOwnerStatus()).thenReturn(MemberStatus.WITHDRAWN);
        when(charts.findOwnedDetail(21L, 7L)).thenReturn(Optional.of(detail));

        assertThatThrownBy(() -> service.dataset("7", "11")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.status().value()).isEqualTo(401));
        assertThatThrownBy(() -> service.chart("7", "21")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.status().value()).isEqualTo(401));
    }

    @Test
    void rejectsInvalidIdentityAndIdsBeforeReadingPrivateData() {
        assertThatThrownBy(() -> service.dataset("invalid", "11")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("UNAUTHORIZED"));
        assertThatThrownBy(() -> service.dataset("7", "-1")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("INVALID_DATASET_ID"));
        assertThatThrownBy(() -> service.chart("7", "9223372036854775808")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("INVALID_CHART_ID"));
        verifyNoInteractions(datasets, charts);
    }
}
