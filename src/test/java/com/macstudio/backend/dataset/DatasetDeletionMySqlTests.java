package com.macstudio.backend.dataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.timeout;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.macstudio.backend.auth.service.TokenService;
import com.macstudio.backend.chart.dto.ChartPatchCommand;
import com.macstudio.backend.chart.entity.Chart;
import com.macstudio.backend.chart.repository.ChartRepository;
import com.macstudio.backend.chart.service.ChartUpdateService;
import com.macstudio.backend.dataset.entity.Dataset;
import com.macstudio.backend.dataset.repository.DatasetRepository;
import com.macstudio.backend.dataset.service.DatasetDeletionService;
import com.macstudio.backend.global.exception.ApiException;
import com.macstudio.backend.member.entity.Member;
import com.macstudio.backend.member.repository.MemberRepository;
import com.macstudio.backend.storage.service.ChartThumbnailStorage;
import com.macstudio.backend.support.LocalMySqlTestSupport;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/** 실제 JWT·컨트롤러·커밋·FK를 통과하고 외부 S3만 대체한다. */
class DatasetDeletionMySqlTests extends LocalMySqlTestSupport {
    @Autowired WebApplicationContext context;
    @Autowired PlatformTransactionManager manager;
    @Autowired MemberRepository members;
    @Autowired DatasetRepository datasets;
    @Autowired ChartRepository charts;
    @Autowired DatasetDeletionService deletions;
    @Autowired ChartUpdateService updates;
    @Autowired TokenService tokens;
    @MockitoBean ChartThumbnailStorage thumbnails;

    private final List<String> fixtureEmails = new ArrayList<>();
    private MockMvc mvc;
    private TransactionTemplate transaction;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        transaction = new TransactionTemplate(manager);
    }

    @AfterEach
    void cleanFixtureMembersAndTheirCascadedRows() {
        transaction.executeWithoutResult(status ->
                fixtureEmails.forEach(email -> members.findByEmail(email).ifPresent(members::delete)));
    }

    @Test
    void ownerReadsAndDeletesChartsAndFolderWhileAnotherMemberSeesNotFound() throws Exception {
        Member owner = newMember();
        Member other = newMember();
        String auth = authorization(owner);
        String foreignAuth = authorization(other);
        String table = "{\"headers\":[\"x\"],\"rows\":[[42]]}";
        Dataset dataset = datasets.saveAndFlush(Dataset.create(owner, UUID.randomUUID(), "sample", 1,
                table, table.getBytes(StandardCharsets.UTF_8).length, 1, 1));
        Chart first = chartWithThumbnail(dataset, "first");
        Chart sibling = chartWithThumbnail(dataset, "sibling");
        String folderUrl = "/api/v1/datasets/" + dataset.getId();
        String chartUrl = "/api/v1/charts/" + first.getId();
        String siblingUrl = "/api/v1/charts/" + sibling.getId();

        mvc.perform(get(folderUrl).header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rows[0][0]").value(42));
        mvc.perform(get(chartUrl).header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetId").value(dataset.getId().toString()))
                .andExpect(jsonPath("$.figure.valueCol").value(0));
        for (String url : List.of(folderUrl, chartUrl)) {
            mvc.perform(get(url).header("Authorization", foreignAuth)).andExpect(status().isNotFound());
            mvc.perform(delete(url).header("Authorization", foreignAuth)).andExpect(status().isNotFound());
        }
        verifyNoInteractions(thumbnails);

        mvc.perform(delete(chartUrl).header("Authorization", auth)).andExpect(status().isNoContent())
                .andExpect(content().string(""));
        mvc.perform(delete(chartUrl).header("Authorization", auth)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CHART_NOT_FOUND"));
        mvc.perform(get(chartUrl).header("Authorization", auth)).andExpect(status().isNotFound());
        mvc.perform(get(siblingUrl).header("Authorization", auth)).andExpect(status().isOk());
        mvc.perform(get(folderUrl).header("Authorization", auth)).andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value("1"));
        verify(thumbnails, timeout(5000)).deleteForChart(first.getId(), first.getThumbnailKey());

        mvc.perform(delete(folderUrl).header("Authorization", auth)).andExpect(status().isNoContent());
        mvc.perform(delete(folderUrl).header("Authorization", auth)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("DATASET_NOT_FOUND"));
        mvc.perform(get(folderUrl).header("Authorization", auth)).andExpect(status().isNotFound());
        mvc.perform(get(siblingUrl).header("Authorization", auth)).andExpect(status().isNotFound());
        assertThat(charts.existsById(sibling.getId())).isFalse();
        verify(thumbnails, timeout(5000)).deleteForChart(sibling.getId(), sibling.getThumbnailKey());
    }

    private Member newMember() {
        String email = "it-delete-" + UUID.randomUUID() + "@example.invalid";
        fixtureEmails.add(email);
        return members.saveAndFlush(Member.createEmailMember(email, "test-hash"));
    }

    @Test
    void saveWithOlderDatabaseSnapshotCannotResurrectChartAfterCommittedFolderDeletion() {
        Member owner = newMember();
        String memberId = owner.getId().toString();
        Dataset dataset = datasets.saveAndFlush(Dataset.create(owner, UUID.randomUUID(), "race", 1,
                "{\"headers\":[\"x\"],\"rows\":[]}", 27, 0, 1));
        Chart chart = chartWithThumbnail(dataset, "original");
        var save = new TransactionTemplate(manager);
        save.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var delete = new TransactionTemplate(manager);
        delete.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        // 서로 다른 두 DB 연결을 겹쳐 사용하고, 저장 요청의 스냅샷과 수정 잠금 사이에 삭제를 커밋한다.
        assertThatThrownBy(() -> save.executeWithoutResult(status -> {
            assertThat(charts.findOwnedById(chart.getId(), owner.getId())).isPresent();
            delete.executeWithoutResult(other ->
                    deletions.deleteDataset(memberId, dataset.getId().toString()));
            updates.patch(memberId, chart.getId().toString(),
                    new ChartPatchCommand("1", "stale edit", null, null, null));
        })).isInstanceOfSatisfying(ApiException.class,
                failure -> assertThat(failure.code()).isEqualTo("CHART_NOT_FOUND"));

        assertThat(charts.existsById(chart.getId())).isFalse();
        assertThat(datasets.existsById(dataset.getId())).isFalse();
        verify(thumbnails, timeout(5000)).deleteForChart(chart.getId(), chart.getThumbnailKey());
    }

    private String authorization(Member member) {
        return transaction.execute(status ->
                "Bearer " + tokens.start(member, Instant.now()).response().accessToken());
    }

    private Chart chartWithThumbnail(Dataset dataset, String title) {
        return transaction.execute(status -> {
            Chart chart = charts.saveAndFlush(Chart.create(dataset, title, "GROUPED_BAR", 1, "{\"valueCol\":0}"));
            chart.attachThumbnail("dev/chart-thumbnails/" + chart.getId() + "/" + UUID.randomUUID() + ".png",
                    128, "image/png", dataset.getRevision());
            return chart;
        });
    }
}
