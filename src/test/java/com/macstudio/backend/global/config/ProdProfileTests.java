package com.macstudio.backend.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 실제 application-prod.yml을 읽어 프록시 뒤 사용자 IP와 필수 환경 변수 검사를 확인한다. */
@ActiveProfiles({"test", "prod"})
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = ProdProfileTests.App.class,
        properties = {"DB_URL=jdbc:mysql://unused/mac_prod", "DB_USERNAME=unused", "DB_PASSWORD=unused",
                "AUTH_HMAC_SECRET_BASE64=unused", "MAIL_HOST=localhost", "MAIL_FROM=test@example.com",
                "MAIL_USERNAME=test@example.com", "MAIL_PASSWORD=unused",
                "S3_BUCKET=unused"})
class ProdProfileTests {
    @LocalServerPort
    private int port;

    /** 사용자가 앞에 붙인 위조 값이 아니라 프록시가 마지막에 추가한 주소를 사용한다. */
    @Test
    void usesAddressAppendedByTrustedProxy() throws Exception {
        assertThat(remoteAddress("203.0.113.10")).isEqualTo("203.0.113.10");
        assertThat(remoteAddress("198.51.100.1, 203.0.113.11")).isEqualTo("203.0.113.11");
    }

    @Test
    void reportsOnlyMissingVariableNames() {
        var environment = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:secret-host")
                .withProperty("app.storage.enabled", "true");
        assertThatThrownBy(() -> ProdEnvironmentCheck.verify(environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContainingAll("DB_PASSWORD", "JWT_SECRET_BASE64", "MAIL_HOST", "S3_BUCKET",
                        "MAIL_USERNAME", "MAIL_PASSWORD")
                .hasMessageNotContaining("DB_URL")
                .hasMessageNotContaining("secret-host");
        for (String property : new String[]{"spring.datasource.username", "spring.datasource.password",
                "app.jwt.secret-base64", "app.auth.hmac-secret-base64", "spring.mail.host", "app.auth.mail-from",
                "app.storage.bucket", "spring.mail.username", "spring.mail.password"}) {
            environment.setProperty(property, "value");
        }
        environment.setProperty("app.auth.mail-from", "noreply@example.com");
        assertThatCode(() -> ProdEnvironmentCheck.verify(environment)).doesNotThrowAnyException();
    }

    /** 이메일 형식이 아닌 MAIL_FROM은 값 노출 없이 시작 단계에서 거절한다. */
    @Test
    void rejectsMailFromThatIsNotAnEmailAddress() {
        var environment = new MockEnvironment();
        for (String property : new String[]{"spring.datasource.url", "spring.datasource.username",
                "spring.datasource.password", "app.jwt.secret-base64", "app.auth.hmac-secret-base64",
                "spring.mail.host", "spring.mail.username", "spring.mail.password"}) {
            environment.setProperty(property, "value");
        }
        environment.setProperty("app.auth.mail-from", "SecretSender");
        assertThatThrownBy(() -> ProdEnvironmentCheck.verify(environment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MAIL_FROM")
                .hasMessageNotContaining("SecretSender");
        environment.setProperty("app.auth.mail-from", "MAC Studio <noreply@example.com>");
        assertThatCode(() -> ProdEnvironmentCheck.verify(environment)).doesNotThrowAnyException();
    }

    /** SMTP 인증을 끈 중계 서버는 계정 없이도 시작할 수 있다. */
    @Test
    void allowsMissingSmtpCredentialsWhenAuthIsDisabled() {
        var environment = new MockEnvironment();
        for (String property : new String[]{"spring.datasource.url", "spring.datasource.username",
                "spring.datasource.password", "app.jwt.secret-base64", "app.auth.hmac-secret-base64",
                "spring.mail.host"}) {
            environment.setProperty(property, "value");
        }
        environment.setProperty("app.auth.mail-from", "noreply@example.com");
        environment.setProperty("spring.mail.properties.mail.smtp.auth", "false");
        assertThatCode(() -> ProdEnvironmentCheck.verify(environment)).doesNotThrowAnyException();
    }

    private String remoteAddress(String forwardedFor) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/remote-address"))
                .header("X-Forwarded-For", forwardedFor).build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(ProdEnvironmentCheck.class)
    static class App {
        @Bean
        SecurityFilterChain open(HttpSecurity http) throws Exception {
            return http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll()).build();
        }

        @Bean
        Echo echo() { return new Echo(); }
    }

    @RestController
    static class Echo {
        @GetMapping("/remote-address")
        String remoteAddress(HttpServletRequest request) { return request.getRemoteAddr(); }
    }
}
