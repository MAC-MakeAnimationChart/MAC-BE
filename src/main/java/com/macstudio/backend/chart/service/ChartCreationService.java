package com.macstudio.backend.chart.service;

import com.macstudio.backend.chart.dto.ChartCreateCommand;
import com.macstudio.backend.chart.dto.ChartCreateResponse;
import com.macstudio.backend.chart.entity.Chart;
import com.macstudio.backend.chart.repository.ChartRepository;
import com.macstudio.backend.chart.service.ChartCreationValidator.PreparedChartCreate;
import com.macstudio.backend.dataset.entity.Dataset;
import com.macstudio.backend.dataset.repository.DatasetRepository;
import com.macstudio.backend.global.exception.ApiException;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 기존 데이터셋의 소유권·revision·저장량을 확인하고 새 차트 생성을 조정한다. */
@Service
public class ChartCreationService {
    private final DatasetRepository datasets;
    private final ChartRepository charts;
    private final ChartCreationValidator validator;
    private final TransactionTemplate transaction;
    private final long maxStorageBytes;

    public ChartCreationService(DatasetRepository datasets, ChartRepository charts,
            ChartCreationValidator validator, PlatformTransactionManager manager,
            @Value("${app.limits.member-storage-bytes}") long maxStorageBytes) {
        this.datasets = datasets;
        this.charts = charts;
        this.validator = validator;
        this.transaction = new TransactionTemplate(manager);
        this.maxStorageBytes = maxStorageBytes;
    }

    public ChartCreateResponse create(String subject, String datasetIdValue, ChartCreateCommand command) {
        return create(subject, datasetIdValue, null, command);
    }

    /** Idempotency-Key가 있으면 같은 키의 재시도에 최초 생성 결과를 다시 돌려준다. 없으면 매번 새로 만든다. */
    public ChartCreateResponse create(String subject, String datasetIdValue, String idempotencyKey,
            ChartCreateCommand command) {
        long memberId = parsePositiveLong(subject, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        long datasetId = parsePositiveLong(datasetIdValue, HttpStatus.BAD_REQUEST, "INVALID_DATASET_ID");
        UUID requestId = idempotencyKey == null ? null : parseRequestId(idempotencyKey);
        PreparedChartCreate prepared = validator.validate(command);
        ChartCreateResponse response = transaction.execute(status ->
                createInTransaction(memberId, datasetId, requestId, prepared));
        if (response == null) throw new IllegalStateException("Chart creation transaction returned no result");
        return response;
    }

    /** 데이터셋을 잠근 상태에서 stale 데이터 기반 생성과 회원 저장량 초과를 차단한다. */
    private ChartCreateResponse createInTransaction(long memberId, long datasetId, UUID requestId,
            PreparedChartCreate prepared) {
        Dataset dataset = datasets.findOwnedByIdForUpdate(datasetId, memberId).orElseThrow(this::notFound);
        if (!dataset.getMember().isActive()) throw unauthorized();
        // 데이터셋 잠금 아래에서 조회하므로 동시 재시도도 직렬화되어 하나만 생성된다.
        if (requestId != null) {
            var existing = charts.findByDatasetIdAndCreationRequestId(dataset.getId(),
                    Chart.creationRequestBytes(requestId));
            if (existing.isPresent()) return replay(dataset, existing.get(), prepared);
        }
        if (dataset.getRevision() != prepared.expectedDatasetRevision()) throw revisionConflict();

        long currentStorage = datasets.calculateStorageBytes(memberId);
        if (prepared.figureSizeBytes() > maxStorageBytes
                || currentStorage > maxStorageBytes - prepared.figureSizeBytes()) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "STORAGE_LIMIT_EXCEEDED",
                    "회원 저장 용량을 초과했습니다.");
        }

        Chart created = requestId == null
                ? Chart.create(dataset, prepared.title(), prepared.chartType(),
                        prepared.figureSchemaVersion(), prepared.figureJson())
                : Chart.create(dataset, requestId, prepared.title(), prepared.chartType(),
                        prepared.figureSchemaVersion(), prepared.figureJson());
        Chart chart = charts.saveAndFlush(created);
        dataset.touch();
        datasets.flush();
        return response(dataset, chart);
    }

    /** 최초 생성 이후 바뀌지 않은 차트이고 명령이 같을 때만 최초 결과를 재현한다. */
    private ChartCreateResponse replay(Dataset dataset, Chart chart, PreparedChartCreate prepared) {
        boolean same = chart.getTitle().equals(prepared.title())
                && chart.getChartType().equals(prepared.chartType())
                && chart.getFigureSchemaVersion() == prepared.figureSchemaVersion();
        if (chart.getRevision() != 1L) {
            if (!same) throw idempotencyKeyReused();
            throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_REPLAY_UNAVAILABLE",
                    "최초 저장 이후 차트가 변경되었습니다. 현재 차트를 다시 조회해 주세요.");
        }
        if (!same || !validator.sameStoredJson(chart.getFigureJson(), prepared.figureJson())) {
            throw idempotencyKeyReused();
        }
        return response(dataset, chart);
    }

    private static ChartCreateResponse response(Dataset dataset, Chart chart) {
        return new ChartCreateResponse(dataset.getId().toString(), Long.toString(dataset.getRevision()),
                chart.getId().toString(), Long.toString(chart.getRevision()),
                chart.getCreatedAt().toInstant(ZoneOffset.UTC));
    }

    private static UUID parseRequestId(String value) {
        try {
            if (!value.equals(value.strip())) throw new IllegalArgumentException();
            return UUID.fromString(value);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key에는 UUID를 전달해 주세요.");
        }
    }

    private ApiException idempotencyKeyReused() {
        return new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_KEY_REUSED",
                "같은 Idempotency-Key가 다른 생성 요청에 사용되었습니다.");
    }

    private static long parsePositiveLong(String value, HttpStatus status, String code) {
        try {
            if (value == null || !value.equals(value.strip())) throw new NumberFormatException();
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (NumberFormatException exception) {
            throw new ApiException(status, code, "식별자 또는 인증 정보를 확인해 주세요.");
        }
    }

    private ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "DATASET_NOT_FOUND", "데이터셋을 찾을 수 없습니다.");
    }

    private ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "현재 회원을 인증할 수 없습니다.");
    }

    private ApiException revisionConflict() {
        return new ApiException(HttpStatus.CONFLICT, "DATASET_REVISION_CONFLICT",
                "데이터가 변경되었습니다. 최신 데이터셋을 다시 불러와 주세요.");
    }
}
