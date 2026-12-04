package com.macstudio.backend.dataset.service;

import com.macstudio.backend.chart.entity.Chart;
import com.macstudio.backend.chart.repository.ChartRepository;
import com.macstudio.backend.dataset.entity.Dataset;
import com.macstudio.backend.dataset.repository.DatasetRepository;
import com.macstudio.backend.dataset.repository.DatasetRetentionRepository;
import com.macstudio.backend.member.entity.Member;
import com.macstudio.backend.member.repository.MemberRepository;
import com.macstudio.backend.storage.service.ChartThumbnailStorage;
import com.macstudio.backend.support.LocalMySqlTestSupport;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

/** 전역 스케줄러를 호출하지 않고 이번 테스트가 만든 폴더 ID만 만료 처리한다. */
class DatasetRetentionMySqlTests extends LocalMySqlTestSupport {
    @Autowired DatasetRetentionRepository retention;
    @Autowired MemberRepository members;
    @Autowired DatasetRepository datasets;
    @Autowired ChartRepository charts;
    @Autowired PlatformTransactionManager manager;
    @Autowired JdbcTemplate sql;

    @Test
    void preservesFailedReferenceAndRetriesBeforeCascading() {
        var fixture = createExpiredFixture();
        try {
            var storage = mock(ChartThumbnailStorage.class);
            var service = new DatasetRetentionService(retention, storage, manager);
            when(storage.deleteForChart(fixture.firstChartId(), key(fixture.firstChartId()))).thenReturn(true);
            when(storage.deleteForChart(fixture.secondChartId(), key(fixture.secondChartId())))
                    .thenReturn(false, true);

            sql.update("update dataset set updated_at = UTC_TIMESTAMP(3) - INTERVAL 90 DAY + INTERVAL 1 MINUTE "
                    + "where dataset_id = ?", fixture.datasetId());
            assertThat(service.purgeDataset(fixture.datasetId())).isEqualTo(DatasetRetentionService.Outcome.SKIPPED);
            verifyNoInteractions(storage);
            sql.update("update dataset set updated_at = UTC_TIMESTAMP(3) - INTERVAL 90 DAY where dataset_id = ?",
                    fixture.datasetId());
            assertThat(service.purgeDataset(fixture.datasetId())).isEqualTo(DatasetRetentionService.Outcome.STORAGE_FAILED);
            assertThat(datasets.existsById(fixture.datasetId())).isTrue();
            assertThat(charts.findById(fixture.firstChartId()).orElseThrow().getThumbnailKey()).isNull();
            assertThat(charts.findById(fixture.secondChartId()).orElseThrow().getThumbnailKey())
                    .isEqualTo(key(fixture.secondChartId()));
            assertThat(service.purgeDataset(fixture.datasetId())).isEqualTo(DatasetRetentionService.Outcome.DELETED);
            assertThat(datasets.existsById(fixture.datasetId())).isFalse();
            assertThat(charts.existsById(fixture.firstChartId())).isFalse();
            assertThat(charts.existsById(fixture.secondChartId())).isFalse();
            assertThat(members.existsById(fixture.memberId())).isTrue();
            verify(storage, times(1)).deleteForChart(fixture.firstChartId(), key(fixture.firstChartId()));
        } finally {
            members.deleteById(fixture.memberId());
        }
    }

    @Test
    void rechecksLastWriteAfterWaitingForConcurrentWriter() throws Exception {
        var fixture = createExpiredFixture();
        var storage = mock(ChartThumbnailStorage.class);
        var service = new DatasetRetentionService(retention, storage, manager);
        var writersLock = new CountDownLatch(1);
        var purgeStarted = new CountDownLatch(1);
        var releaseWriter = new CountDownLatch(1);
        var workers = Executors.newFixedThreadPool(2);
        try {
            // 첫 후보로 잡힌 시점에는 90일이 지난 상태다.
            assertThat(retention.findExpiredIds(fixture.datasetId() - 1, 1)).containsExactly(fixture.datasetId());
            var writer = workers.submit(() -> new TransactionTemplate(manager).executeWithoutResult(status -> {
                sql.update("update dataset set updated_at = UTC_TIMESTAMP(3), revision = revision + 1 "
                        + "where dataset_id = ?", fixture.datasetId());
                writersLock.countDown();
                await(releaseWriter);
            }));
            await(writersLock);
            var purge = workers.submit(() -> {
                purgeStarted.countDown();
                return service.purgeDataset(fixture.datasetId());
            });
            await(purgeStarted);
            try {
                assertThatThrownBy(() -> purge.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            } finally {
                releaseWriter.countDown();
            }
            writer.get(10, TimeUnit.SECONDS);
            assertThat(purge.get(10, TimeUnit.SECONDS)).isEqualTo(DatasetRetentionService.Outcome.SKIPPED);
            assertThat(charts.existsById(fixture.firstChartId())).isTrue();
            verifyNoInteractions(storage);
        } finally {
            releaseWriter.countDown();
            workers.shutdown();
            try {
                assertThat(workers.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
            } finally {
                members.deleteById(fixture.memberId());
            }
        }
    }

    private Fixture createExpiredFixture() {
        return new TransactionTemplate(manager).execute(status -> {
            var owner = members.saveAndFlush(Member.createEmailMember(
                    "it-retention-" + UUID.randomUUID() + "@example.invalid", "test-hash"));
            var dataset = datasets.saveAndFlush(Dataset.create(owner, UUID.randomUUID(), "retention fixture",
                    1, "{\"headers\":[\"a\"],\"rows\":[]}", 27, 0, 1));
            long first = createChart(dataset);
            long second = createChart(dataset);
            sql.update("update dataset set updated_at = UTC_TIMESTAMP(3) - INTERVAL 91 DAY where dataset_id = ?",
                    dataset.getId());
            return new Fixture(owner.getId(), dataset.getId(), first, second);
        });
    }

    private long createChart(Dataset dataset) {
        var chart = charts.saveAndFlush(Chart.create(dataset, "fixture", "BAR", 1, "{}"));
        chart.attachThumbnail(key(chart.getId()), 1, "image/png", 1);
        charts.flush();
        return chart.getId();
    }

    private static String key(long chartId) {
        return "dev/chart-thumbnails/" + chartId + "/fixture.png";
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new AssertionError("Timed out waiting for fixture writer");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private record Fixture(long memberId, long datasetId, long firstChartId, long secondChartId) {}
}
