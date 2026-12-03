package com.macstudio.backend.global.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

/** 운영 필수 설정이 빠진 채 시작되어 첫 요청에서야 실패하는 상황을 막는다. */
@Configuration(proxyBeanMethods = false)
@Profile("prod")
public class ProdEnvironmentCheck {
    private static final Map<String, String> REQUIRED = new LinkedHashMap<>();
    static {
        REQUIRED.put("spring.datasource.url", "DB_URL");
        REQUIRED.put("spring.datasource.username", "DB_USERNAME");
        REQUIRED.put("spring.datasource.password", "DB_PASSWORD");
        REQUIRED.put("app.jwt.secret-base64", "JWT_SECRET_BASE64");
        REQUIRED.put("app.auth.hmac-secret-base64", "AUTH_HMAC_SECRET_BASE64");
        REQUIRED.put("spring.mail.host", "MAIL_HOST");
        REQUIRED.put("app.auth.mail-from", "MAIL_FROM");
    }

    /** 다른 Bean이 만들어지기 전에 검사하여 DB 연결 오류보다 먼저 누락 목록을 알린다. */
    @Bean
    static BeanFactoryPostProcessor requiredProdSettings(Environment environment) {
        return factory -> verify(environment);
    }

    /** 값은 출력하지 않고 누락된 환경 변수 이름만 예외에 담는다. */
    static void verify(Environment environment) {
        List<String> missing = new ArrayList<>();
        REQUIRED.forEach((property, variable) -> {
            if (environment.getProperty(property, "").isBlank()) missing.add(variable);
        });
        if (environment.getProperty("app.storage.enabled", Boolean.class, false)
                && environment.getProperty("app.storage.bucket", "").isBlank()) {
            missing.add("S3_BUCKET");
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Missing required prod environment variables: " + String.join(", ", missing));
        }
    }
}
