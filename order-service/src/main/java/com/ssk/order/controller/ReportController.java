package com.ssk.order.controller;

import com.ssk.dto.ApiResponse;
import com.ssk.order.dto.ReportJobRequest;
import com.ssk.order.dto.ReportJobResponse;
import com.ssk.order.model.ReportJob;
import com.ssk.order.service.ReportJobService;
import com.ssk.order.service.ReportService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/orders/reports")
@Validated
public class ReportController {

    private final ReportService reportService;
    private final ReportJobService reportJobService;

    public ReportController(ReportService reportService, ReportJobService reportJobService) {
        this.reportService = reportService;
        this.reportJobService = reportJobService;
    }

    /** Synchronous small-report download — unchanged. */
    @GetMapping(value = "/sales.pdf", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("hasAnyAuthority('order:read', 'internal:service')")
    public ResponseEntity<byte[]> downloadSalesReport() {
        byte[] pdf = reportService.generateSalesReportPdf();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=sales-report.pdf")
                .contentType(MediaType.APPLICATION_PDF)
                .body(pdf);
    }

    /** Async job submission — returns 202 with a jobToken to poll. */
    @PostMapping("/jobs")
    @PreAuthorize("hasAnyAuthority('order:read', 'internal:service')")
    public ResponseEntity<ApiResponse<ReportJobResponse>> createReportJob(
            @Valid @RequestBody ReportJobRequest request) {
        ReportJobResponse job = reportJobService.createReportJob(request.reportType());
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok("Report job submitted", job));
    }

    /** Poll job status — SUBMITTED → PROCESSING → COMPLETED | FAILED. */
    @GetMapping("/jobs/{jobToken}/status")
    @PreAuthorize("hasAnyAuthority('order:read', 'internal:service')")
    public ResponseEntity<ApiResponse<ReportJobResponse>> getReportJobStatus(@PathVariable String jobToken) {
        return ResponseEntity.ok(ApiResponse.ok(reportJobService.getReportJobStatus(jobToken)));
    }

    /** Paginated download history for the tenant. */
    @GetMapping("/jobs")
    @PreAuthorize("hasAnyAuthority('order:read', 'internal:service')")
    public ResponseEntity<ApiResponse<Page<ReportJobResponse>>> getReportJobHistory(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        return ResponseEntity.ok(ApiResponse.ok(reportJobService.getReportJobHistory(pageable)));
    }

    /** Fetch the generated artifact (our stand-in for the ncase presigned URL). */
    @GetMapping("/jobs/{jobToken}/download")
    @PreAuthorize("hasAnyAuthority('order:read', 'internal:service')")
    public ResponseEntity<byte[]> downloadReportJob(@PathVariable String jobToken) {
        ReportJob job = reportJobService.downloadReportJob(jobToken);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=" + (job.getFileName() != null ? job.getFileName() : "report.pdf"))
                .contentType(MediaType.APPLICATION_PDF)
                .body(job.getFileData());
    }
}
