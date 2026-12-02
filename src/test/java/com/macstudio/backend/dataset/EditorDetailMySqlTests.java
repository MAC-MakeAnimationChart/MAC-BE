package com.macstudio.backend.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.macstudio.backend.chart.entity.Chart;
import com.macstudio.backend.chart.repository.ChartRepository;
import com.macstudio.backend.dataset.entity.Dataset;
import com.macstudio.backend.dataset.repository.DatasetRepository;
import com.macstudio.backend.dataset.service.EditorDetailQueryService;
import com.macstudio.backend.global.exception.ApiException;
import com.macstudio.backend.member.entity.Member;
import com.macstudio.backend.member.repository.MemberRepository;
import com.macstudio.backend.support.LocalMySqlTestSupport;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

@Transactional
class EditorDetailMySqlTests extends LocalMySqlTestSupport {
    @Autowired MemberRepository members;
    @Autowired DatasetRepository datasets;
    @Autowired ChartRepository charts;
    @Autowired EditorDetailQueryService details;
    @Autowired EntityManager entityManager;

    @Test
    void ownerCanReadBothPersistedJsonDocumentsAndOtherMemberGetsNotFound() {
        Member owner = newMember();
        Member other = newMember();
        Dataset dataset = datasets.saveAndFlush(Dataset.create(owner, UUID.randomUUID(), "sample", 1,
                "{\"headers\":[\"값\"],\"rows\":[[3]]}", 34, 1, 1));
        Chart chart = charts.saveAndFlush(Chart.create(dataset, "복원", "GROUPED_BAR", 1,
                "{\"valueCols\":[0]}"));
        String datasetId = dataset.getId().toString();
        String chartId = chart.getId().toString();
        var lastWrite = dataset.getUpdatedAt();
        entityManager.clear();

        var table = details.dataset(owner.getId().toString(), datasetId);
        var figure = details.chart(owner.getId().toString(), chartId);
        assertThat(table.data().get("rows").get(0).get(0).intValue()).isEqualTo(3);
        assertThat(figure.datasetId()).isEqualTo(datasetId);
        assertThat(figure.figure().get("valueCols").get(0).intValue()).isZero();
        entityManager.flush();
        entityManager.clear();
        assertThat(datasets.findById(dataset.getId()).orElseThrow().getUpdatedAt()).isEqualTo(lastWrite);
        assertThatThrownBy(() -> details.dataset(other.getId().toString(), datasetId))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("DATASET_NOT_FOUND"));
        assertThatThrownBy(() -> details.chart(other.getId().toString(), chartId))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.code()).isEqualTo("CHART_NOT_FOUND"));
    }

    private Member newMember() {
        return members.saveAndFlush(Member.createEmailMember("it-details-" + UUID.randomUUID()
                + "@example.invalid", "test-hash"));
    }
}
