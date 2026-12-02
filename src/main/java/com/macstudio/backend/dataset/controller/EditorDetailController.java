package com.macstudio.backend.dataset.controller;

import com.macstudio.backend.chart.dto.ChartDetailResponse;
import com.macstudio.backend.dataset.dto.DatasetDetailResponse;
import com.macstudio.backend.dataset.service.EditorDetailQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
public class EditorDetailController {
    private final EditorDetailQueryService details;

    public EditorDetailController(EditorDetailQueryService details) {
        this.details = details;
    }

    @GetMapping("/datasets/{datasetId}")
    @Operation(tags = "Datasets", summary = "편집할 데이터셋 상세 조회")
    public ResponseEntity<DatasetDetailResponse> dataset(@AuthenticationPrincipal Jwt jwt,
            @PathVariable String datasetId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(details.dataset(jwt.getSubject(), datasetId));
    }

    @GetMapping("/charts/{chartId}")
    @Operation(tags = "Charts", summary = "편집할 차트 상세 조회")
    public ResponseEntity<ChartDetailResponse> chart(@AuthenticationPrincipal Jwt jwt,
            @PathVariable String chartId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(details.chart(jwt.getSubject(), chartId));
    }
}
