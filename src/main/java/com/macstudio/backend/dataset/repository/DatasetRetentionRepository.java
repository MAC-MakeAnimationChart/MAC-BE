package com.macstudio.backend.dataset.repository;

import com.macstudio.backend.dataset.entity.Dataset;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/** 만료 정리 작업은 원본 표·차트 JSON을 로딩하지 않고 필요한 키만 잠근다. */
public interface DatasetRetentionRepository extends Repository<Dataset, Long> {
    String EXPIRED = "updated_at <= UTC_TIMESTAMP(3) - INTERVAL 90 DAY";

    @Query(value = "select dataset_id from dataset where dataset_id > :afterId and " + EXPIRED
            + " order by dataset_id limit :batchSize", nativeQuery = true)
    List<Long> findExpiredIds(long afterId, int batchSize);

    @Query(value = "select dataset_id from dataset where dataset_id = :datasetId and " + EXPIRED
            + " for update", nativeQuery = true)
    Optional<Long> lockIfExpired(long datasetId);

    @Query(value = "select chart_id as chartId, thumbnail_key as objectKey from chart "
            + "where dataset_id = :datasetId and thumbnail_key is not null "
            + "order by chart_id limit 1 for update", nativeQuery = true)
    Optional<ThumbnailReference> lockNextThumbnail(long datasetId);

    /** 탈퇴 회원 파기에서 회원 행을 잠근 뒤 남은 썸네일 참조를 하나씩 처리한다. */
    @Query(value = "select c.dataset_id as datasetId, c.chart_id as chartId, c.thumbnail_key as objectKey "
            + "from dataset d join chart c on c.dataset_id = d.dataset_id "
            + "where d.member_id = :memberId and c.thumbnail_key is not null "
            + "order by c.chart_id limit 1 for update", nativeQuery = true)
    Optional<MemberThumbnailReference> lockNextThumbnailOfMember(long memberId);

    @Modifying
    @Query(value = "update chart set thumbnail_key = null, thumbnail_size_bytes = null, "
            + "thumbnail_content_type = null, thumbnail_chart_revision = null, thumbnail_dataset_revision = null "
            + "where chart_id = :chartId and dataset_id = :datasetId and thumbnail_key = :objectKey",
            nativeQuery = true)
    int clearDeletedThumbnail(long datasetId, long chartId, String objectKey);

    @Modifying
    @Query(value = "delete from dataset where dataset_id = :datasetId", nativeQuery = true)
    int deleteLockedDataset(long datasetId);

    interface ThumbnailReference {
        long getChartId();
        String getObjectKey();
    }

    interface MemberThumbnailReference extends ThumbnailReference {
        long getDatasetId();
    }
}
