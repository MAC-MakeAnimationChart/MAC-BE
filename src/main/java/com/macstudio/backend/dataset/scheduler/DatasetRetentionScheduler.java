package com.macstudio.backend.dataset.scheduler;

import com.macstudio.backend.dataset.service.DatasetRetentionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.dataset-retention.enabled", havingValue = "true")
public class DatasetRetentionScheduler {
    private static final Logger log = LoggerFactory.getLogger(DatasetRetentionScheduler.class);
    private final DatasetRetentionService service;
    private final int batchSize;
    private long afterId;

    public DatasetRetentionScheduler(DatasetRetentionService service,
            @Value("${app.dataset-retention.batch-size:100}") int batchSize) {
        if (batchSize < 1 || batchSize > 1000) throw new IllegalArgumentException("Invalid retention batch size");
        this.service = service;
        this.batchSize = batchSize;
    }

    @Scheduled(cron = "${app.dataset-retention.cron:0 0 4 * * *}", zone = "UTC")
    public void purge() {
        var result = service.purgeExpired(afterId, batchSize);
        afterId = result.nextAfterId();
        if (result.attempted() > 0) {
            log.info("Dataset retention processed {} candidates, deleted {}, failed {}",
                    result.attempted(), result.deleted(), result.failed());
        }
    }
}
