package com.macstudio.backend.auth;

import com.macstudio.backend.auth.config.AuthPolicy;
import com.macstudio.backend.auth.entity.RefreshToken;
import com.macstudio.backend.auth.repository.AuthChallengeRepository;
import com.macstudio.backend.auth.repository.RefreshTokenRepository;
import com.macstudio.backend.auth.service.*;
import com.macstudio.backend.global.exception.ApiException;
import com.macstudio.backend.member.entity.Member;
import com.macstudio.backend.member.repository.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 회전 직후 경합(새로고침·다중 탭)은 유예하고, 그 밖의 재사용은 family를 폐기하는지 검증한다. */
class RefreshReuseGraceTests {
    private static final Instant ROTATED_AT = Instant.parse("2026-12-06T00:00:00Z");
    private static final String RAW = "a".repeat(43);
    private static final byte[] HASH = new byte[32];
    private static final byte[] FAMILY = new byte[16];

    @Test
    void reissuesInSameFamilyWhenRotatedTokenIsReusedWithinGrace() {
        var f = fixture(ROTATED_AT.plusSeconds(5), 30);
        var successor = token(f.member, ROTATED_AT);
        when(f.refreshTokens.findActiveFamily(1L, FAMILY)).thenReturn(List.of(successor));
        var issued = mock(TokenService.IssuedTokens.class);
        when(f.tokens.rotate(f.member, f.stored, f.now)).thenReturn(issued);

        assertThat(f.service.refresh(RAW)).isSameAs(issued);
        assertThat(successor.isUsable(f.now)).isTrue();
    }

    @Test
    void revokesFamilyWhenReuseIsAfterGrace() {
        var f = fixture(ROTATED_AT.plusSeconds(31), 30);
        var successor = token(f.member, ROTATED_AT);
        when(f.refreshTokens.findActiveFamily(1L, FAMILY)).thenReturn(List.of(successor));

        assertRefreshRejected(f);
        assertThat(successor.isUsable(f.now)).isFalse();
        verify(f.tokens, never()).rotate(any(), any(), any());
    }

    @Test
    void doesNotGraceTokenRevokedByLogout() {
        // 로그아웃·탈퇴·비밀번호 재설정은 family 전체를 폐기하므로 활성 후속 토큰이 없다.
        var f = fixture(ROTATED_AT.plusSeconds(1), 30);
        when(f.refreshTokens.findActiveFamily(1L, FAMILY)).thenReturn(List.of());

        assertRefreshRejected(f);
        verify(f.tokens, never()).rotate(any(), any(), any());
    }

    @Test
    void zeroGraceKeepsStrictReuseDetection() {
        var f = fixture(ROTATED_AT.plusSeconds(1), 0);
        var successor = token(f.member, ROTATED_AT);
        when(f.refreshTokens.findActiveFamily(1L, FAMILY)).thenReturn(List.of(successor));

        assertRefreshRejected(f);
        assertThat(successor.isUsable(f.now)).isFalse();
    }

    @Test
    void doesNotGraceWithdrawnMember() {
        var f = fixture(ROTATED_AT.plusSeconds(1), 30);
        f.member.beginDeletion();
        f.member.completeWithdrawal(ROTATED_AT);
        var successor = token(f.member, ROTATED_AT);
        when(f.refreshTokens.findActiveFamily(1L, FAMILY)).thenReturn(List.of(successor));

        assertRefreshRejected(f);
        verify(f.tokens, never()).rotate(any(), any(), any());
    }

    private static void assertRefreshRejected(Fixture f) {
        assertThatThrownBy(() -> f.service.refresh(RAW)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("INVALID_REFRESH_TOKEN"));
    }

    private static RefreshToken token(Member member, Instant issuedAt) {
        return RefreshToken.issue(member, HASH, FAMILY, issuedAt, issuedAt.plusSeconds(604800),
                issuedAt.plusSeconds(2592000));
    }

    private static Fixture fixture(Instant now, long graceSeconds) {
        Member member = Member.createEmailMember("member@example.com", "encoded");
        ReflectionTestUtils.setField(member, "id", 1L);
        RefreshToken stored = token(member, ROTATED_AT.minusSeconds(600));
        stored.revoke(ROTATED_AT);

        MemberRepository members = mock(MemberRepository.class);
        RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
        AuthCrypto crypto = mock(AuthCrypto.class);
        TokenService tokens = mock(TokenService.class);
        AuthPolicy policy = new AuthPolicy(600, 604800, 2592000, 8, "v1", "v1", 5, true, graceSeconds);
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        when(crypto.token()).thenReturn("dummy");
        when(crypto.hash(RAW)).thenReturn(HASH);
        when(refreshTokens.findMemberIdByHash(HASH)).thenReturn(Optional.of(1L));
        when(refreshTokens.findByHashForUpdate(HASH)).thenReturn(Optional.of(stored));
        when(members.findByIdForUpdate(1L)).thenReturn(Optional.of(member));
        var service = new AccountAuthService(members, mock(MemberConsentRepository.class),
                mock(AuthChallengeRepository.class), refreshTokens, new BCryptPasswordEncoder(), crypto, tokens,
                policy, Clock.fixed(now, ZoneOffset.UTC), manager);
        return new Fixture(service, member, stored, refreshTokens, tokens, now);
    }

    private record Fixture(AccountAuthService service, Member member, RefreshToken stored,
                           RefreshTokenRepository refreshTokens, TokenService tokens, Instant now) {}
}
