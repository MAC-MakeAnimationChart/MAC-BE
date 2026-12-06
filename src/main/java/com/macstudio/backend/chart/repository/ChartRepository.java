package com.macstudio.backend.chart.repository;

import com.macstudio.backend.chart.entity.Chart;
import com.macstudio.backend.member.entity.MemberStatus;
import java.util.Optional;
import java.util.List;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

public interface ChartRepository extends JpaRepository<Chart, Long> {
    Optional<Chart> findFirstByDataset_IdOrderByIdAsc(Long datasetId);

    /** 부모 데이터셋 잠금 아래에서 같은 Idempotency-Key로 이미 만든 차트를 찾는다. */
    @Query("select c from Chart c where c.dataset.id = :datasetId and c.creationRequestId = :requestId")
    Optional<Chart> findByDatasetIdAndCreationRequestId(@Param("datasetId") Long datasetId,
            @Param("requestId") byte[] requestId);

    @Query("select c from Chart c join fetch c.dataset d join fetch d.member m "
            + "where c.id = :chartId and m.id = :memberId")
    Optional<Chart> findOwnedById(@Param("chartId") Long chartId, @Param("memberId") Long memberId);

    /** 편집 설정 조회에 필요한 차트만 가져오고 공유 표 전체를 중복 로드하지 않는다. */
    @Query("select c as chart, d.id as datasetId, m.status as ownerStatus from Chart c "
            + "join c.dataset d join d.member m where c.id = :chartId and m.id = :memberId")
    Optional<OwnedChartDetail> findOwnedDetail(@Param("chartId") Long chartId,
            @Param("memberId") Long memberId);

    interface OwnedChartDetail {
        Chart getChart();
        Long getDatasetId();
        MemberStatus getOwnerStatus();
    }

    /** 폴더 삭제·표 수정과 동일하게 부모를 먼저 잠근 뒤 최신 차트 행을 잠근다. */
    default Optional<Chart> findOwnedByIdForUpdate(Long chartId, Long memberId) {
        return lockParentOfOwnedChart(chartId, memberId)
                .flatMap(datasetId -> findChartInLockedDataset(chartId, datasetId));
    }

    // 첫 SELECT부터 locking read를 사용해 후속 용량 집계가 잠금 대기 전의 스냅샷을 쓰지 않도록 한다.
    @Query(value = "select d.dataset_id from member m join dataset d on d.member_id = m.member_id "
            + "where m.member_id = :memberId and d.dataset_id = "
            + "(select c.dataset_id from chart c where c.chart_id = :chartId) for update",
            nativeQuery = true)
    Optional<Long> lockParentOfOwnedChart(@Param("chartId") Long chartId, @Param("memberId") Long memberId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Chart c join fetch c.dataset d join fetch d.member "
            + "where c.id = :chartId and d.id = :datasetId")
    Optional<Chart> findChartInLockedDataset(@Param("chartId") Long chartId, @Param("datasetId") Long datasetId);

    /** FK CASCADE 직전에 현재 참조 키만 수집한다. figure JSON이나 차트 엔티티는 로드하지 않는다. */
    @Query(value = "select chart_id as chartId, thumbnail_key as thumbnailKey from chart where dataset_id = :datasetId "
            + "and thumbnail_key is not null order by chart_id for update", nativeQuery = true)
    List<ThumbnailReference> findThumbnailsByDatasetIdForUpdate(@Param("datasetId") Long datasetId);

    interface ThumbnailReference {
        Long getChartId();
        String getThumbnailKey();
    }

    @Query("select c.thumbnailKey from Chart c where c.thumbnailKey in :keys")
    List<String> findReferencedThumbnailKeys(@Param("keys") List<String> keys);

    boolean existsByThumbnailKey(String thumbnailKey);

    long countByDataset_Member_Id(Long memberId);

    /** 데이터셋 폴더 페이지에 표시할 차트 개수를 데이터셋별로 한 번에 집계한다. */
    @Query("select c.dataset.id as datasetId, count(c.id) as chartCount from Chart c "
            + "where c.dataset.id in :datasetIds group by c.dataset.id")
    List<DatasetChartCount> countByDatasetIds(@Param("datasetIds") List<Long> datasetIds);

    /** 선택 데이터셋의 차트 카드를 독립 페이지로 조회한다. */
    Page<Chart> findByDataset_Id(Long datasetId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Chart c where c.dataset.id = :datasetId order by c.id")
    List<Chart> findAllByDatasetIdForUpdate(@Param("datasetId") Long datasetId);

    interface DatasetChartCount {
        Long getDatasetId();
        Long getChartCount();
    }
}
