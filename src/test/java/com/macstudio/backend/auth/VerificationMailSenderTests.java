package com.macstudio.backend.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.macstudio.backend.auth.service.VerificationMailSender;
import com.macstudio.backend.auth.entity.AuthPurpose;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import com.macstudio.backend.global.exception.ApiException;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.SendFailedException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailSendException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;

@ExtendWith(OutputCaptureExtension.class)
class VerificationMailSenderTests {
    /** 실제 SMTP 대신 MIME 원문을 검사해 제목·텍스트·HTML 인증 안내가 함께 만들어지는지 확인한다. */
    @Test
    void createsMultipartVerificationEmail() throws Exception {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        when(provider.getIfAvailable()).thenReturn(javaMailSender);
        when(javaMailSender.createMimeMessage()).thenReturn(message);
        var sender = new VerificationMailSender(provider, "noreply@example.com");

        sender.send("member@example.com", "694623", 300);

        verify(javaMailSender).send(message);
        assertThat(message.getSubject()).isEqualTo("🎉 MAC Studio에 오신 걸 환영해요!");
        assertThat(message.getAllRecipients()[0].toString()).isEqualTo("member@example.com");
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        message.writeTo(raw);
        String source = raw.toString(StandardCharsets.UTF_8);
        assertThat(source).contains("multipart/mixed", "multipart/alternative", "text/plain", "text/html", "694623");
    }

    /** 비밀번호 재설정 메일은 가입 환영 문구 대신 목적이 분명한 안내를 사용한다. */
    @Test
    void createsPasswordResetEmail() throws Exception {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        when(provider.getIfAvailable()).thenReturn(javaMailSender);
        when(javaMailSender.createMimeMessage()).thenReturn(message);
        var sender = new VerificationMailSender(provider, "noreply@example.com");

        sender.send("member@example.com", "382910", 300, AuthPurpose.PASSWORD_RESET);

        verify(javaMailSender).send(message);
        assertThat(message.getSubject()).isEqualTo("🔐 MAC Studio 비밀번호 재설정 인증코드");
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        message.writeTo(raw);
        assertThat(raw.toString(StandardCharsets.UTF_8))
                .contains("multipart/alternative", "text/plain", "text/html", "382910");
    }

    /** 이메일 형식이 아닌 발신 주소는 SMTP에 접속하지 않고 설정 오류로 거절한다. */
    @Test
    void rejectsInvalidFromAddressWithoutContactingSmtp() {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        var sender = new VerificationMailSender(provider(javaMailSender), "MAC Studio");

        assertThatThrownBy(() -> sender.send("member@example.com", "123456", 300))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.code()).isEqualTo("MAIL_NOT_CONFIGURED"));
        verify(javaMailSender, never()).send(any(MimeMessage.class));
        assertThat(VerificationMailSender.isValidFromAddress("MAC Studio <noreply@example.com>")).isTrue();
        assertThat(VerificationMailSender.isValidFromAddress("noreply@example.com")).isTrue();
        assertThat(VerificationMailSender.isValidFromAddress("a@x.com, b@x.com")).isFalse();
    }

    /** 발신자 거부(553)는 응답 코드와 가린 응답만 기록하고 수신자·인증코드는 남기지 않는다. */
    @Test
    void logsSmtpReplyCodeWithoutPersonalData(CapturedOutput output) {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        when(javaMailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        var smtp = new SmtpReplyException(553, "553 5.7.1 <noreply@studiomac.co.kr>: Sender address rejected: not owned by user");
        doThrow(new MailSendException("Failed messages", null, Map.of(new Object(), smtp)))
                .when(javaMailSender).send(any(MimeMessage.class));
        var sender = new VerificationMailSender(provider(javaMailSender), "noreply@studiomac.co.kr");

        assertThatThrownBy(() -> sender.send("member@example.com", "482913", 300)).isInstanceOf(ApiException.class);

        assertThat(output).contains("smtpReplyCode=553", "***@studiomac.co.kr", "Sender address rejected")
                .doesNotContain("member@example.com", "482913", "noreply@studiomac.co.kr");
    }

    /** 로그인 거부(535)는 응답 코드가 없어도 서버 응답 문구로 원인을 구분할 수 있다. */
    @Test
    void logsAuthenticationFailureReply(CapturedOutput output) {
        JavaMailSender javaMailSender = mock(JavaMailSender.class);
        when(javaMailSender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        doThrow(new MailAuthenticationException(new AuthenticationFailedException(
                "535-5.7.8 Username and Password not accepted.")))
                .when(javaMailSender).send(any(MimeMessage.class));
        var sender = new VerificationMailSender(provider(javaMailSender), "noreply@example.com");

        assertThatThrownBy(() -> sender.send("member@example.com", "482913", 300)).isInstanceOf(ApiException.class);

        assertThat(output).contains("AuthenticationFailedException", "535-5.7.8 Username and Password not accepted")
                .doesNotContain("member@example.com", "482913");
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<JavaMailSender> provider(JavaMailSender javaMailSender) {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(javaMailSender);
        return provider;
    }

    /** Angus SMTPSendFailedException처럼 getReturnCode()를 제공하는 테스트용 예외. */
    public static class SmtpReplyException extends SendFailedException {
        private final int returnCode;
        SmtpReplyException(int returnCode, String message) { super(message); this.returnCode = returnCode; }
        public int getReturnCode() { return returnCode; }
    }
}
