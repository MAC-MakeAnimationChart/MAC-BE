package com.macstudio.backend.dataset.service;

import com.macstudio.backend.chart.entity.Chart;
import com.macstudio.backend.chart.repository.ChartRepository;
import com.macstudio.backend.chart.repository.ChartRepository.ThumbnailReference;
import com.macstudio.backend.dataset.entity.Dataset;
import com.macstudio.backend.dataset.repository.DatasetRepository;
import com.macstudio.backend.global.exception.ApiException;
import com.macstudio.backend.global.validation.ResourceIds;
import com.macstudio.backend.storage.service.ChartThumbnailStorage;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 회원이 선택한 폴더·차트를 삭제하고 DB 커밋 이후에만 썸네일 정리를 시도한다. */
@Service
public class DatasetDeletionService {
    private static final Logger log = LoggerFactory.getLogger(DatasetDeletionService.class);
    private final DatasetRepository datasets;
    private final ChartRepository charts;
    private final ChartThumbnailStorage thumbnails;
    private final TaskExecutor deletionExecutor;

    public DatasetDeletionService(DatasetRepository datasets, ChartRepository charts,
            ChartThumbnailStorage thumbnails,
            @Qualifier("thumbnailDeletionExecutor") TaskExecutor deletionExecutor) {
        this.datasets = datasets;
        this.charts = charts;
        this.thumbnails = thumbnails;
        this.deletionExecutor = deletionExecutor;
    }

    @Transactional
    public void deleteDataset(String subject, String datasetIdValue) {
        long memberId = ResourceIds.member(subject);
        long datasetId = ResourceIds.dataset(datasetIdValue);
        Dataset dataset = datasets.findOwnedByIdForUpdate(datasetId, memberId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "DATASET_NOT_FOUND",
                        "데이터셋을 찾을 수 없습니다."));
        requireActiveOwner(dataset);
        List<ThumbnailReference> references = charts.findThumbnailsByDatasetIdForUpdate(datasetId);
        datasets.delete(dataset); // fk_chart_dataset의 ON DELETE CASCADE로 하위 차트도 삭제된다.
        if (!references.isEmpty()) {
            afterCommit(() -> references.forEach(ref ->
                    thumbnails.deleteForChart(ref.getChartId(), ref.getThumbnailKey())));
        }
    }

    @Transactional
    public void deleteChart(String subject, String chartIdValue) {
        long memberId = ResourceIds.member(subject);
        long chartId = ResourceIds.chart(chartIdValue);
        Chart chart = charts.findOwnedByIdForUpdate(chartId, memberId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CHART_NOT_FOUND",
                        "차트를 찾을 수 없습니다."));
        Dataset dataset = chart.getDataset();
        requireActiveOwner(dataset);
        String thumbnailKey = chart.getThumbnailKey();
        charts.delete(chart);
        dataset.touch();
        if (thumbnailKey != null) afterCommit(() -> thumbnails.deleteForChart(chartId, thumbnailKey));
    }

    private static void requireActiveOwner(Dataset dataset) {
        if (!dataset.getMember().isActive()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "현재 회원을 인증할 수 없습니다.");
        }
    }

    private void afterCommit(Runnable cleanup) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    deletionExecutor.execute(cleanup);
                } catch (TaskRejectedException rejected) {
                    log.warn("Thumbnail deletion queue unavailable; deferring to orphan cleanup");
                }
            }
        });
    }
}
