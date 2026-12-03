package com.macstudio.backend.member;

import com.macstudio.backend.auth.repository.AuthChallengeRepository;
import com.macstudio.backend.auth.repository.OAuthTransactionRepository;
import com.macstudio.backend.dataset.repository.DatasetRetentionRepository;
import com.macstudio.backend.dataset.repository.DatasetRetentionRepository.MemberThumbnailReference;
import com.macstudio.backend.member.entity.Member;
import com.macstudio.backend.member.repository.MemberRepository;
import com.macstudio.backend.member.service.WithdrawnMemberPurgeService;
import com.macstudio.backend.storage.service.ChartThumbnailStorage;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class WithdrawnMemberPurgeServiceTests {
    private static final Instant NOW = Instant.parse("2026-11-11T03:00:00Z");

    /** 보관 기한이 지난 회원과 회원 FK가 없는 동일 이메일 임시정보를 함께 파기한다. */
    @Test
    void purgesDueMemberAndUnboundEmailRecords() {
        Fixture fixture = fixture();
        Member member = withdrawnMember(1L, "member@example.com", NOW);
        when(fixture.members.findPurgeDueIds(100)).thenReturn(List.of(1L));
        when(fixture.members.findPurgeDueByIdForUpdate(1L)).thenReturn(Optional.of(member));

        var result = fixture.service.purgeDueMembers(100);

        assertThat(result).isEqualTo(new WithdrawnMemberPurgeService.PurgeResult(1, 1, 0, 0));
        verify(fixture.oauth).deleteUnboundByMemberIdentity(1L);
        verify(fixture.challenges).deleteUnboundByTargetEmail("member@example.com");
        verify(fixture.oauth).deleteUnboundByVerifiedEmail("member@example.com");
        verify(fixture.members).delete(member);
        verify(fixture.members).flush();
    }

    /** 조회 뒤 상태나 시각이 바뀐 회원은 잠금 재검사에서 건너뛴다. */
    @Test
    void skipsMemberThatIsNoLongerDueWhenLocked() {
        Fixture fixture = fixture();
        Member member = withdrawnMember(1L, "member@example.com", NOW.plusSeconds(1));
        when(fixture.members.findPurgeDueIds(10)).thenReturn(List.of(1L));
        when(fixture.members.findPurgeDueByIdForUpdate(1L)).thenReturn(Optional.empty());

        var result = fixture.service.purgeDueMembers(10);

        assertThat(result).isEqualTo(new WithdrawnMemberPurgeService.PurgeResult(1, 0, 1, 0));
        verify(fixture.members, never()).delete(any());
        verifyNoInteractions(fixture.challenges, fixture.oauth);
    }

    /** 한 회원의 DB 오류가 뒤 회원 파기를 막지 않고 실패 건수로 격리된다. */
    @Test
    void continuesAfterOneMemberFails() {
        Fixture fixture = fixture();
        Member second = withdrawnMember(2L, null, NOW.minusSeconds(1));
        when(fixture.members.findPurgeDueIds(10)).thenReturn(List.of(1L, 2L));
        when(fixture.members.findPurgeDueByIdForUpdate(1L)).thenThrow(new IllegalStateException("db failure"));
        when(fixture.members.findPurgeDueByIdForUpdate(2L)).thenReturn(Optional.of(second));

        var result = fixture.service.purgeDueMembers(10);

        assertThat(result).isEqualTo(new WithdrawnMemberPurgeService.PurgeResult(2, 1, 0, 1));
        verify(fixture.oauth).deleteUnboundByMemberIdentity(2L);
        verify(fixture.members).delete(second);
        verifyNoInteractions(fixture.challenges);
    }

    /** 썸네일 S3 삭제와 참조 해제가 끝난 뒤에만 회원을 파기한다. */
    @Test
    void removesThumbnailsBeforeDeletingMember() {
        Fixture fixture = fixture();
        Member member = withdrawnMember(1L, "member@example.com", NOW);
        var thumbnail = thumbnail();
        when(fixture.members.findPurgeDueIds(10)).thenReturn(List.of(1L));
        when(fixture.members.findPurgeDueByIdForUpdate(1L)).thenReturn(Optional.of(member));
        when(fixture.retention.lockNextThumbnailOfMember(1L))
                .thenReturn(Optional.of(thumbnail)).thenReturn(Optional.empty());
        when(fixture.thumbnails.deleteForChart(3L, "key")).thenReturn(true);
        when(fixture.retention.clearDeletedThumbnail(2L, 3L, "key")).thenReturn(1);

        assertThat(fixture.service.purgeDueMembers(10))
                .isEqualTo(new WithdrawnMemberPurgeService.PurgeResult(1, 1, 0, 0));
        var order = inOrder(fixture.thumbnails, fixture.retention, fixture.members);
        order.verify(fixture.thumbnails).deleteForChart(3L, "key");
        order.verify(fixture.retention).clearDeletedThumbnail(2L, 3L, "key");
        order.verify(fixture.members).delete(member);
    }

    /** S3 삭제가 실패하면 키를 잃지 않도록 회원과 참조를 보존한다. */
    @Test
    void keepsMemberWhenThumbnailDeletionFails() {
        Fixture fixture = fixture();
        Member member = withdrawnMember(1L, "member@example.com", NOW);
        var thumbnail = thumbnail();
        when(fixture.members.findPurgeDueIds(10)).thenReturn(List.of(1L));
        when(fixture.members.findPurgeDueByIdForUpdate(1L)).thenReturn(Optional.of(member));
        when(fixture.retention.lockNextThumbnailOfMember(1L)).thenReturn(Optional.of(thumbnail));
        when(fixture.thumbnails.deleteForChart(3L, "key")).thenReturn(false);

        assertThat(fixture.service.purgeDueMembers(10))
                .isEqualTo(new WithdrawnMemberPurgeService.PurgeResult(1, 0, 0, 1));
        verify(fixture.retention, never()).clearDeletedThumbnail(anyLong(), anyLong(), anyString());
        verify(fixture.members, never()).delete(any());
    }

    private static MemberThumbnailReference thumbnail() {
        var reference = mock(MemberThumbnailReference.class);
        when(reference.getDatasetId()).thenReturn(2L);
        when(reference.getChartId()).thenReturn(3L);
        when(reference.getObjectKey()).thenReturn("key");
        return reference;
    }

    @Test
    void rejectsUnsafeBatchSizes() {
        Fixture fixture = fixture();
        assertThatThrownBy(() -> fixture.service.purgeDueMembers(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fixture.service.purgeDueMembers(1001))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Member withdrawnMember(Long id, String email, Instant purgeDueAt) {
        Member member = email == null
                ? Member.createSocialMember(null)
                : Member.createEmailMember(email, "encoded-password-hash");
        ReflectionTestUtils.setField(member, "id", id);
        member.beginDeletion();
        member.completeWithdrawal(NOW.minusSeconds(1));
        ReflectionTestUtils.setField(member, "purgeDueAt",
                LocalDateTime.ofInstant(purgeDueAt, ZoneOffset.UTC));
        return member;
    }

    private static Fixture fixture() {
        MemberRepository members = mock(MemberRepository.class);
        AuthChallengeRepository challenges = mock(AuthChallengeRepository.class);
        OAuthTransactionRepository oauth = mock(OAuthTransactionRepository.class);
        DatasetRetentionRepository retention = mock(DatasetRetentionRepository.class);
        ChartThumbnailStorage thumbnails = mock(ChartThumbnailStorage.class);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        var service = new WithdrawnMemberPurgeService(members, challenges, oauth, retention, thumbnails, manager);
        return new Fixture(service, members, challenges, oauth, retention, thumbnails);
    }

    private record Fixture(WithdrawnMemberPurgeService service, MemberRepository members,
                           AuthChallengeRepository challenges, OAuthTransactionRepository oauth,
                           DatasetRetentionRepository retention, ChartThumbnailStorage thumbnails) {}
}
