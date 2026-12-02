package com.macstudio.backend.dataset.service;

import com.macstudio.backend.dataset.repository.DatasetRetentionRepository;
import com.macstudio.backend.storage.service.ChartThumbnailStorage;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 마지막 쓰기 후 90일이 지난 데이터셋의 썸네일을 정리하고 DB 행을 파기한다. */
@Service
public class DatasetRetentionService {
    private static final Logger log = LoggerFactory.getLogger(DatasetRetentionService.class);
    private static final int MAX_THUMBNAILS_PER_DATASET_PER_RUN = 32;
    private final DatasetRetentionRepository retention;
    private final ChartThumbnailStorage thumbnails;
    private final TransactionTemplate transaction;

    public DatasetRetentionService(DatasetRetentionRepository retention, ChartThumbnailStorage thumbnails,
            PlatformTransactionManager manager) {
        this.retention = retention;
        this.thumbnails = thumbnails;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** ID 순회 후 처음으로 돌아가므로 특정 폴더의 S3 실패가 다른 폴더의 정리를 막지 않는다. */
    public BatchResult purgeExpired(long afterId, int batchSize) {
        if (afterId < 0 || batchSize < 1 || batchSize > 1000) {
            throw new IllegalArgumentException("Invalid retention batch bounds");
        }
        var ids = retention.findExpiredIds(afterId, batchSize);
        if (ids.isEmpty() && afterId > 0) ids = retention.findExpiredIds(0, batchSize);
        int deleted = 0;
        int failed = 0;
        for (long datasetId : ids) {
            try {
                Outcome result = purgeDataset(datasetId);
                if (result == Outcome.DELETED) deleted++;
                if (result == Outcome.STORAGE_FAILED) failed++;
            } catch (RuntimeException failure) {
                log.warn("Dataset retention transaction failed; will retry on a later pass");
                failed++;
            }
        }
        long nextAfterId = ids.size() == batchSize ? ids.get(ids.size() - 1) : 0;
        return new BatchResult(ids.size(), deleted, failed, nextAfterId);
    }

    Outcome purgeDataset(long datasetId) {
        for (int i = 0; i < MAX_THUMBNAILS_PER_DATASET_PER_RUN; i++) {
            Outcome step = transaction.execute(status -> purgeNextReference(datasetId));
            if (step != Outcome.THUMBNAIL_REMOVED) return Objects.requireNonNull(step);
        }
        return Outcome.THUMBNAIL_REMOVED;
    }

    /** 한 트랜잭션에서 S3 요청을 하나만 수행하고, 다음 트랜잭션에서 최근 쓰기 여부를 다시 확인한다. */
    private Outcome purgeNextReference(long datasetId) {
        if (retention.lockIfExpired(datasetId).isEmpty()) return Outcome.SKIPPED;
        var reference = retention.lockNextThumbnail(datasetId);
        if (reference.isEmpty()) {
            if (retention.deleteLockedDataset(datasetId) != 1) {
                throw new IllegalStateException("Locked dataset disappeared");
            }
            return Outcome.DELETED;
        }
        var thumbnail = reference.get();
        if (!thumbnails.deleteForChart(thumbnail.getChartId(), thumbnail.getObjectKey())) return Outcome.STORAGE_FAILED;
        if (retention.clearDeletedThumbnail(datasetId, thumbnail.getChartId(), thumbnail.getObjectKey()) != 1) {
            throw new IllegalStateException("Locked thumbnail reference changed");
        }
        return Outcome.THUMBNAIL_REMOVED;
    }

    enum Outcome { DELETED, SKIPPED, THUMBNAIL_REMOVED, STORAGE_FAILED }

    public record BatchResult(int attempted, int deleted, int failed, long nextAfterId) {}
}
