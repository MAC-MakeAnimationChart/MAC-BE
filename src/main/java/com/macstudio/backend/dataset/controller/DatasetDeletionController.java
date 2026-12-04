package com.macstudio.backend.dataset.controller;

import com.macstudio.backend.dataset.service.DatasetDeletionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@SecurityRequirement(name = "bearerAuth")
public class DatasetDeletionController {
    private final DatasetDeletionService deletions;

    public DatasetDeletionController(DatasetDeletionService deletions) {
        this.deletions = deletions;
    }

    @DeleteMapping("/datasets/{datasetId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(tags = "Datasets", summary = "데이터셋과 하위 차트 삭제")
    public void deleteDataset(@AuthenticationPrincipal Jwt jwt, @PathVariable String datasetId) {
        deletions.deleteDataset(jwt.getSubject(), datasetId);
    }

    @DeleteMapping("/charts/{chartId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(tags = "Charts", summary = "선택 차트 삭제")
    public void deleteChart(@AuthenticationPrincipal Jwt jwt, @PathVariable String chartId) {
        deletions.deleteChart(jwt.getSubject(), chartId);
    }
}
