package com.macstudio.backend.dataset.service;

import com.macstudio.backend.dataset.repository.DatasetRetentionRepository;
import com.macstudio.backend.dataset.repository.DatasetRetentionRepository.ThumbnailReference;
import com.macstudio.backend.storage.service.ChartThumbnailStorage;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class DatasetRetentionServiceTests {
    private final DatasetRetentionRepository retention = mock(DatasetRetentionRepository.class);
    private final ChartThumbnailStorage thumbnails = mock(ChartThumbnailStorage.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final DatasetRetentionService service = new DatasetRetentionService(retention, thumbnails, transactions);

    DatasetRetentionServiceTests() {
        when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    @Test
    void resumesAfterFailedFolderAndWrapsAtEndOfIdRange() {
        when(retention.findExpiredIds(40, 2)).thenReturn(List.of());
        when(retention.findExpiredIds(0, 2)).thenReturn(List.of(4L, 8L));
        when(retention.lockIfExpired(4)).thenReturn(Optional.of(4L));
        var thumbnail = reference(3, "key");
        when(retention.lockNextThumbnail(4)).thenReturn(Optional.of(thumbnail));
        when(retention.lockIfExpired(8)).thenReturn(Optional.of(8L));
        when(retention.deleteLockedDataset(8)).thenReturn(1);

        assertThat(service.purgeExpired(40, 2)).isEqualTo(new DatasetRetentionService.BatchResult(2, 1, 1, 8));
        verify(retention, never()).clearDeletedThumbnail(anyLong(), anyLong(), anyString());
        verify(retention, never()).deleteLockedDataset(4);
    }

    @Test
    void clearsOnlyCompletedThumbnailThenSkipsDatasetWhenEditorWritesBetweenSteps() {
        when(retention.lockIfExpired(9)).thenReturn(Optional.of(9L)).thenReturn(Optional.empty());
        var thumbnail = reference(3, "key");
        when(retention.lockNextThumbnail(9)).thenReturn(Optional.of(thumbnail));
        when(thumbnails.deleteForChart(3, "key")).thenReturn(true);
        when(retention.clearDeletedThumbnail(9, 3, "key")).thenReturn(1);

        assertThat(service.purgeDataset(9)).isEqualTo(DatasetRetentionService.Outcome.SKIPPED);
        var order = inOrder(retention, thumbnails, transactions);
        order.verify(retention).lockIfExpired(9);
        order.verify(thumbnails).deleteForChart(3, "key");
        order.verify(retention).clearDeletedThumbnail(9, 3, "key");
        order.verify(transactions).commit(any());
        order.verify(retention).lockIfExpired(9);
        verify(retention, never()).deleteLockedDataset(9);
    }

    @Test
    void limitsStorageWorkInOneFolderAndKeepsItsRowForNextPass() {
        when(retention.lockIfExpired(9)).thenReturn(Optional.of(9L));
        var thumbnail = reference(3, "key");
        when(retention.lockNextThumbnail(9)).thenReturn(Optional.of(thumbnail));
        when(thumbnails.deleteForChart(3, "key")).thenReturn(true);
        when(retention.clearDeletedThumbnail(9, 3, "key")).thenReturn(1);
        assertThat(service.purgeDataset(9)).isEqualTo(DatasetRetentionService.Outcome.THUMBNAIL_REMOVED);
        verify(thumbnails, times(32)).deleteForChart(3, "key");
        verify(retention, never()).deleteLockedDataset(9);
    }

    @Test
    void rejectsUnboundedBatchAndSkipsDisappearedCandidates() {
        assertThatThrownBy(() -> service.purgeExpired(0, 1001)).isInstanceOf(IllegalArgumentException.class);
        when(retention.findExpiredIds(0, 5)).thenReturn(List.of(1L));
        assertThat(service.purgeExpired(0, 5)).isEqualTo(new DatasetRetentionService.BatchResult(1, 0, 0, 0));
        verifyNoInteractions(thumbnails);
        verify(retention, never()).lockNextThumbnail(anyLong());
    }

    private static ThumbnailReference reference(long chartId, String key) {
        ThumbnailReference reference = mock(ThumbnailReference.class);
        when(reference.getChartId()).thenReturn(chartId);
        when(reference.getObjectKey()).thenReturn(key);
        return reference;
    }
}
