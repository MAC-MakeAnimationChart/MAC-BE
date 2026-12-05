package com.macstudio.backend.auth.service;

import com.macstudio.backend.global.exception.ApiException;
import com.macstudio.backend.auth.entity.AuthPurpose;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.*;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** SMTP 전송만 담당하며 DB 트랜잭션이나 인증 상태를 변경하지 않는다. */
@Component
public class VerificationMailSender {
    private final ObjectProvider<JavaMailSender> sender;
    private static final Logger log = LoggerFactory.getLogger(VerificationMailSender.class);
    private static final Pattern EMAIL_LOCAL_PART = Pattern.compile("[^\\s<>@\"',;:()]+@");
    private static final int MAX_LOGGED_REPLY = 300;
    private final String from;
    private final boolean fromValid;
    /** SMTP Bean과 발신 주소를 받는다. 미설정 상태에서는 실제 발송을 거절한다. */
    public VerificationMailSender(ObjectProvider<JavaMailSender> sender, @Value("${app.auth.mail-from:}") String from) {
        this.sender = sender; this.from = from == null ? "" : from.strip();
        this.fromValid = this.from.isEmpty() || isValidFromAddress(this.from);
        if (!fromValid) log.warn("app.auth.mail-from(MAIL_FROM)이 이메일 주소 형식이 아니어서 인증 메일을 보낼 수 없다.");
    }

    /** 발신 주소가 '@'를 포함한 단일 주소(표시 이름 포함 가능)인지 확인한다. 값은 로그에 남기지 않는다. */
    public static boolean isValidFromAddress(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            InternetAddress[] parsed = InternetAddress.parse(value.strip(), true);
            if (parsed.length != 1) return false;
            parsed[0].validate();
            return parsed[0].getAddress() != null && parsed[0].getAddress().indexOf('@') > 0;
        }
        catch (AddressException e) {
            return false;
        }
    }
    /** SMTP 요청을 제출하고 실패 시 내부 서버 정보 대신 공통 오류만 전달한다. */
    public void send(String email, String code, long expiresIn) {
        send(email, code, expiresIn, AuthPurpose.SIGNUP);
    }
    /** 인증 목적에 맞는 제목과 안내를 사용해 SMTP 요청을 제출한다. */
    public void send(String email, String code, long expiresIn, AuthPurpose purpose) {
        JavaMailSender mailSender = sender.getIfAvailable();
        if (mailSender == null || from.isBlank() || !fromValid) {
            log.warn("인증 메일 미발송: 메일 설정 누락 또는 오류 (smtpBean={}, mailFromSet={}, mailFromValid={})",
                    mailSender != null, !from.isBlank(), fromValid);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MAIL_NOT_CONFIGURED", "메일 발송 설정이 필요합니다.");
        }
        MimeMessage message = mailSender.createMimeMessage();
        try {
            var helper = new MimeMessageHelper(message, MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED,
                    StandardCharsets.UTF_8.name());
            helper.setFrom(from);
            helper.setTo(email);
            helper.setSubject(subject(purpose));
            helper.setText(plainText(code, expiresIn, purpose), htmlText(code, expiresIn, purpose));
            mailSender.send(message);
        }
        catch (MessagingException | MailException e) {
            logSendFailure(purpose, e);
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "MAIL_SEND_FAILED",
                    "메일 발송에 실패했습니다. 잠시 후 다시 시도해 주세요.");
        }
    }

    /** SMTP 응답 코드와 이메일 주소를 가린 서버 응답만 남긴다. 수신자·인증코드·자격 증명은 남기지 않는다. */
    private void logSendFailure(AuthPurpose purpose, Exception e) {
        Throwable smtp = smtpCause(e);
        Integer replyCode = replyCode(smtp);
        log.warn("인증 메일 발송 실패 (purpose={}, error={}, smtpReplyCode={}, smtpReply={})",
                purpose, smtp.getClass().getSimpleName(), replyCode == null ? "unknown" : replyCode,
                maskedReply(smtp.getMessage()));
    }

    /** Spring 예외 안쪽의 실제 JavaMail 예외를 찾는다. 응답 코드가 있는 예외를 우선한다. */
    private static Throwable smtpCause(Exception e) {
        Throwable best = e;
        java.util.ArrayDeque<Throwable> queue = new java.util.ArrayDeque<>();
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        queue.add(e);
        while (!queue.isEmpty()) {
            Throwable t = queue.poll();
            if (!seen.add(t)) continue;
            if (replyCode(t) != null) return t;
            if (t instanceof MessagingException && best == e) best = t;
            if (t.getCause() != null) queue.add(t.getCause());
            if (t instanceof MessagingException m && m.getNextException() != null) queue.add(m.getNextException());
            if (t instanceof MailSendException m) queue.addAll(m.getFailedMessages().values());
        }
        return best;
    }

    /** Angus SMTP 예외의 getReturnCode()를 컴파일 의존성 없이 읽는다. */
    private static Integer replyCode(Throwable t) {
        if (t == null) return null;
        try {
            Object code = t.getClass().getMethod("getReturnCode").invoke(t);
            return code instanceof Integer i && i > 0 ? i : null;
        }
        catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    /** 서버 응답 안의 이메일 로컬 파트를 가리고 길이를 제한한다. */
    static String maskedReply(String message) {
        if (message == null || message.isBlank()) return "";
        String oneLine = message.replaceAll("\\s+", " ").strip();
        String masked = EMAIL_LOCAL_PART.matcher(oneLine).replaceAll("***@");
        return masked.length() <= MAX_LOGGED_REPLY ? masked : masked.substring(0, MAX_LOGGED_REPLY) + "...";
    }

    /** HTML을 표시하지 않는 메일 클라이언트를 위한 동일 내용의 안전한 대체 본문. */
    private String plainText(String code, long expiresIn, AuthPurpose purpose) {
        if (purpose == AuthPurpose.PASSWORD_RESET) return """
                MAC Studio 비밀번호 재설정

                비밀번호 재설정을 요청하셨습니다.
                아래 인증코드를 화면에 입력해 주세요.

                인증코드: %s
                유효시간: %s

                인증코드는 한 번만 사용할 수 있으며 다른 사람에게 알려주면 안 됩니다.
                본인이 요청하지 않았다면 이 메일을 안전하게 무시해 주세요.
                """.formatted(code, expiryLabel(expiresIn));
        return """
                🎉 MAC Studio에 오신 걸 환영해요!

                반가워요! 👋
                데이터를 멋진 차트로 바꾸는 여정을 함께 시작해 볼까요?
                회원가입을 마치려면 아래 인증코드를 입력해 주세요.

                ✨ 인증코드: %s
                ⏰ 유효시간: %s

                🔐 인증코드는 한 번만 사용할 수 있으며 다른 사람에게 알려주면 안 됩니다.
                🛡️ 본인이 요청하지 않았다면 이 메일을 안전하게 무시해 주세요.

                곧 MAC Studio에서 만나요! 🚀
                """.formatted(code, expiryLabel(expiresIn));
    }

    /** 외부 이미지·스크립트 없이 주요 메일 클라이언트에서 읽기 쉬운 가입 인증 안내를 만든다. */
    private String htmlText(String code, long expiresIn, AuthPurpose purpose) {
        String title = purpose == AuthPurpose.PASSWORD_RESET
                ? "🔐 비밀번호 재설정" : "🎉 MAC Studio에 오신 걸 환영해요!";
        String introduction = purpose == AuthPurpose.PASSWORD_RESET
                ? "비밀번호 재설정을 요청하셨습니다.<br>아래 인증코드를 화면에 입력해 주세요."
                : "반가워요! 👋<br>데이터를 멋진 차트로 바꾸는 여정을 함께 시작해 볼까요?<br>회원가입을 마치려면 아래 인증코드를 화면에 입력해 주세요.";
        String codeLabel = purpose == AuthPurpose.PASSWORD_RESET ? "비밀번호 재설정 인증코드" : "✨ 이메일 인증코드";
        String closing = purpose == AuthPurpose.PASSWORD_RESET
                ? "인증이 끝나면 새 비밀번호를 설정할 수 있습니다."
                : "인증을 마치고 MAC Studio에서 만나요! 🚀";
        String ignore = purpose == AuthPurpose.PASSWORD_RESET
                ? "🛡️ 본인이 비밀번호 재설정을 요청하지 않았다면 별도 조치 없이 이 메일을 안전하게 무시해 주세요."
                : "🛡️ 본인이 회원가입을 요청하지 않았다면 별도 조치 없이 이 메일을 안전하게 무시해 주세요.";
        return """
                <!doctype html>
                <html lang="ko">
                  <body style="margin:0;padding:0;background:#f4f6f8;font-family:Arial,'Apple SD Gothic Neo','Noto Sans KR',sans-serif;color:#20252b;">
                    <table role="presentation" width="100%%" cellspacing="0" cellpadding="0" style="background:#f4f6f8;padding:32px 16px;">
                      <tr><td align="center">
                        <table role="presentation" width="100%%" cellspacing="0" cellpadding="0" style="max-width:560px;background:#ffffff;border:1px solid #e5e9ee;border-radius:16px;overflow:hidden;">
                          <tr>
                            <td style="padding:24px 32px;background:#171b21;color:#ffffff;font-size:22px;font-weight:700;letter-spacing:.3px;">
                              ✨ MAC Studio
                            </td>
                          </tr>
                          <tr>
                            <td style="padding:36px 32px 12px;font-size:24px;font-weight:700;line-height:1.4;">
                              %s
                            </td>
                          </tr>
                          <tr>
                            <td style="padding:0 32px;color:#59616b;font-size:15px;line-height:1.8;">
                              %s
                            </td>
                          </tr>
                          <tr>
                            <td style="padding:28px 32px 18px;">
                              <div style="padding:22px;text-align:center;background:#f1f5ff;border:1px solid #d9e3ff;border-radius:12px;">
                                <div style="margin-bottom:8px;color:#667085;font-size:13px;">%s</div>
                                <div style="font-size:34px;font-weight:800;letter-spacing:8px;color:#3156d3;">%s</div>
                              </div>
                            </td>
                          </tr>
                          <tr>
                            <td style="padding:0 32px 30px;color:#59616b;font-size:14px;line-height:1.8;">
                              ⏰ 이 코드는 <strong>%s</strong> 동안 유효하며 한 번만 사용할 수 있습니다.<br>
                              🔐 보안을 위해 인증코드를 다른 사람에게 알려주지 마세요.<br><br>
                              %s
                            </td>
                          </tr>
                          <tr>
                            <td style="padding:20px 32px;background:#fafbfc;border-top:1px solid #edf0f2;color:#7a828c;font-size:12px;line-height:1.7;">
                              %s<br>
                              이 메일은 발신 전용입니다.
                            </td>
                          </tr>
                        </table>
                      </td></tr>
                    </table>
                  </body>
                </html>
                """.formatted(title, introduction, codeLabel, code, expiryLabel(expiresIn), closing, ignore);
    }

    /** 메일함에서 회원가입과 비밀번호 재설정 목적을 즉시 구분할 수 있는 제목을 반환한다. */
    private String subject(AuthPurpose purpose) {
        return purpose == AuthPurpose.PASSWORD_RESET
                ? "🔐 MAC Studio 비밀번호 재설정 인증코드"
                : "🎉 MAC Studio에 오신 걸 환영해요!";
    }

    /** 초 단위 설정을 메일에서 읽기 쉬운 분/초 문구로 표시한다. */
    private String expiryLabel(long expiresIn) {
        return expiresIn > 0 && expiresIn % 60 == 0 ? (expiresIn / 60) + "분" : expiresIn + "초";
    }
}
