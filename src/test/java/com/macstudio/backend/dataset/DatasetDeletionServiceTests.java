package com.macstudio.backend.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.macstudio.backend.chart.entity.Chart;
import com.macstudio.backend.chart.repository.ChartRepository;
import com.macstudio.backend.chart.repository.ChartRepository.ThumbnailReference;
import com.macstudio.backend.dataset.entity.Dataset;
import com.macstudio.backend.dataset.repository.DatasetRepository;
import com.macstudio.backend.dataset.service.DatasetDeletionService;
import com.macstudio.backend.global.exception.ApiException;
import com.macstudio.backend.member.entity.Member;
import com.macstudio.backend.storage.service.ChartThumbnailStorage;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

class DatasetDeletionServiceTests {
    private final DatasetRepository datasets = mock(DatasetRepository.class);
    private final ChartRepository charts = mock(ChartRepository.class);
    private final ChartThumbnailStorage thumbnails = mock(ChartThumbnailStorage.class);
    private final java.util.ArrayDeque<Runnable> pending = new java.util.ArrayDeque<>();
    private final DatasetDeletionService service = new DatasetDeletionService(datasets, charts, thumbnails, pending::add);
    private final Member owner = Member.createEmailMember("delete@example.com", "encoded-password");
    private final Dataset dataset = Dataset.create(owner, UUID.randomUUID(), "sales", 1,
            "{\"headers\":[\"sales\"],\"rows\":[]}", 32, 0, 1);
    private final Chart chart = Chart.create(dataset, "Sales", "bar", 1, "{}");
    private static final String KEY = "dev/chart-thumbnails/23/example.png";

    @BeforeEach
    void begin() {
        TransactionSynchronizationManager.initSynchronization();
        when(datasets.findOwnedByIdForUpdate(11L, 7L)).thenReturn(Optional.of(dataset));
        when(charts.findOwnedByIdForUpdate(23L, 7L)).thenReturn(Optional.of(chart));
        chart.attachThumbnail(KEY, 100, "image/png", 1);
    }

    @AfterEach
    void end() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void deletingLastChartTouchesParentAndCleansOnlyAfterCommit() {
        LocalDateTime old = LocalDateTime.of(2020, 1, 1, 0, 0);
        ReflectionTestUtils.setField(dataset, "updatedAt", old);

        service.deleteChart("7", "23");

        verify(charts).delete(chart);
        verify(datasets, never()).delete(any());
        assertThat(dataset.getRevision()).isEqualTo(1);
        assertThat(dataset.getUpdatedAt()).isAfter(old);
        verifyNoInteractions(thumbnails);
        TransactionSynchronizationUtils.triggerAfterCommit();
        verifyNoInteractions(thumbnails);
        pending.remove().run();
        verify(thumbnails).deleteForChart(23L, KEY);
    }

    @Test
    void folderCascadeDefersCleanupAndProcessesRemainingKeysAfterFailure() {
        ThumbnailReference first = reference(23L, KEY);
        ThumbnailReference second = reference(24L, "dev/chart-thumbnails/24/second.png");
        when(charts.findThumbnailsByDatasetIdForUpdate(11L)).thenReturn(List.of(first, second));
        when(thumbnails.deleteForChart(23L, KEY)).thenReturn(false);

        service.deleteDataset("7", "11");

        verify(datasets).delete(dataset);
        verifyNoInteractions(thumbnails);
        TransactionSynchronizationUtils.triggerAfterCommit();
        pending.remove().run();
        verify(thumbnails).deleteForChart(23L, KEY);
        verify(thumbnails).deleteForChart(24L, second.getThumbnailKey());
    }

    @Test
    void rolledBackDeletionPreservesReferencedObject() {
        service.deleteChart("7", "23");
        TransactionSynchronizationUtils.triggerAfterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        assertThat(pending).isEmpty();
        verifyNoInteractions(thumbnails);
    }

    @Test
    void foreignOrAbsentResourcesReturnSameNotFoundAndHaveNoSideEffects() {
        assertThatThrownBy(() -> service.deleteChart("8", "23"))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("CHART_NOT_FOUND"));
        assertThatThrownBy(() -> service.deleteDataset("8", "11"))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("DATASET_NOT_FOUND"));
        verify(charts, never()).delete(any());
        verify(datasets, never()).delete(any());
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty();
    }

    @Test
    void inactiveOwnerCannotDeleteEitherResource() {
        owner.beginDeletion();
        assertThatThrownBy(() -> service.deleteDataset("7", "11"))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("UNAUTHORIZED"));
        assertThatThrownBy(() -> service.deleteChart("7", "23"))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("UNAUTHORIZED"));
        verify(datasets, never()).delete(any());
        verify(charts, never()).delete(any());
        verifyNoInteractions(thumbnails);
    }

    @Test
    void saturatedQueueDefersCleanupAfterDatabaseCommit() {
        TaskExecutor reject = task -> { throw new TaskRejectedException("full"); };
        var saturated = new DatasetDeletionService(datasets, charts, thumbnails, reject);
        saturated.deleteChart("7", "23");
        TransactionSynchronizationUtils.triggerAfterCommit();
        verify(charts).delete(chart);
        verifyNoInteractions(thumbnails);
    }

    private static ThumbnailReference reference(long id, String key) {
        ThumbnailReference reference = mock(ThumbnailReference.class);
        when(reference.getChartId()).thenReturn(id);
        when(reference.getThumbnailKey()).thenReturn(key);
        return reference;
    }
}
