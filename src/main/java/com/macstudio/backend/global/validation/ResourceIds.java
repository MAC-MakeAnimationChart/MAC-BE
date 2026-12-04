package com.macstudio.backend.global.validation;

import com.macstudio.backend.global.exception.ApiException;
import org.springframework.http.HttpStatus;

/** JWT 주체와 리소스 경로의 양수 BIGINT 식별자를 검증한다. */
public final class ResourceIds {
    private ResourceIds() {}

    public static long member(String subject) {
        return positive(subject, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
    }

    public static long dataset(String value) {
        return positive(value, HttpStatus.BAD_REQUEST, "INVALID_DATASET_ID");
    }

    public static long chart(String value) {
        return positive(value, HttpStatus.BAD_REQUEST, "INVALID_CHART_ID");
    }

    private static long positive(String value, HttpStatus status, String code) {
        try {
            long id = Long.parseLong(value);
            if (id > 0) return id;
        } catch (NumberFormatException ignored) {
            // 잘못된 식별자 원문을 응답에 포함하지 않는다.
        }
        throw new ApiException(status, code, "식별자 또는 인증 정보를 확인해 주세요.");
    }
}
