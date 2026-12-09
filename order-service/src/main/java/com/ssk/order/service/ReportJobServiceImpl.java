package com.ssk.order.service;

import com.ssk.context.TenantContext;
import com.ssk.exception.ConflictException;
import com.ssk.exception.NotFoundException;
import com.ssk.order.dto.ReportJobResponse;
import com.ssk.order.model.ReportJob;
import com.ssk.order.repository.ReportJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class ReportJobServiceImpl implements ReportJobService {

    private static final Logger log = LoggerFactory.getLogger(ReportJobServiceImpl.class);

    private final ReportJobRepository reportJobRepository;
    private final ReportJobWorker worker;

    public ReportJobServiceImpl(ReportJobRepository reportJobRepository,
                                ReportJobWorker worker) {
        this.reportJobRepository = reportJobRepository;
        this.worker = worker;
    }

    @Override
    @Transactional
    public ReportJobResponse createReportJob(ReportJob.ReportType reportType) {
        String tenantId = TenantContext.requireTenantId();
        ReportJob job = new ReportJob();
        job.setJobToken(UUID.randomUUID().toString());
        job.setReportType(reportType);
        job.setStatus(ReportJob.Status.SUBMITTED);
        job.setCreatedBy(currentUser());
        return ReportJobResponse.from(reportJobRepository.save(job));
    }

    @Override
    @Transactional(readOnly = true)
    public ReportJobResponse getReportJobStatus(String jobToken) {
        return ReportJobResponse.from(requireJob(jobToken));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<ReportJobResponse> getReportJobHistory(Pageable pageable) {
        return reportJobRepository
                .findAllByTenantIdOrderByCreatedAtDesc(TenantContext.requireTenantId(), pageable)
                .map(ReportJobResponse::from);
    }

    @Override
    @Transactional
    public ReportJob downloadReportJob(String jobToken) {
        ReportJob job = requireJob(jobToken);
        if (job.getStatus() != ReportJob.Status.COMPLETED || job.getFileData() == null) {
            throw new ConflictException("Report job " + jobToken + " is not ready (status=" + job.getStatus() + ")");
        }
        job.setDownloadCount(job.getDownloadCount() + 1);
        return reportJobRepository.save(job);
    }

    @Override
    public int processPendingJobs() {
        // No tenant context here — the tenant filter stays disabled so the
        // scan sees SUBMITTED jobs across all tenants. Each phase below is a
        // separate proxied transaction on the worker.
        List<ReportJob> pending = reportJobRepository.findByStatus(ReportJob.Status.SUBMITTED);
        int processed = 0;
        for (ReportJob job : pending) {
            try {
                if (!worker.claim(job.getId(), job.getTenantId())) {
                    continue;
                }
                byte[] pdf;
                try {
                    pdf = worker.generate(job.getReportType(), job.getTenantId());
                } catch (Exception ex) {
                    worker.fail(job.getId(), job.getTenantId(), ex.getMessage());
                    continue;
                }
                worker.complete(job.getId(), job.getTenantId(), pdf,
                        "report-" + job.getJobToken().substring(0, 8) + ".pdf");
                processed++;
            } catch (Exception ex) {
                log.error("Failed to process report job {}: {}", job.getId(), ex.getMessage());
            }
        }
        return processed;
    }

    private ReportJob requireJob(String jobToken) {
        return reportJobRepository
                .findByJobTokenAndTenantId(jobToken, TenantContext.requireTenantId())
                .orElseThrow(() -> new NotFoundException("Report job not found: " + jobToken));
    }

    private String currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null ? auth.getName() : "system";
    }
}
