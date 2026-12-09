package com.ssk.order.config;

import com.ssk.order.service.ReportJobService;
import com.ssk.scheduler.SimpleTaskScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Polls for SUBMITTED report jobs every 15s. Same shape as inventory's
 * InventoryHoldSchedulerConfig — one scheduler per service that owns the work.
 */
@Configuration
public class ReportJobSchedulerConfig {

    private static final Logger log = LoggerFactory.getLogger(ReportJobSchedulerConfig.class);
    private static final long INTERVAL_SECONDS = 15;

    @Bean(destroyMethod = "close")
    public SimpleTaskScheduler reportJobScheduler() {
        return new SimpleTaskScheduler(1);
    }

    @Bean
    public String reportJobPoller(SimpleTaskScheduler reportJobScheduler, ReportJobService reportJobService) {
        AtomicReference<ScheduledFuture<?>> ref = new AtomicReference<>();
        ref.set(reportJobScheduler.scheduleAtFixedRate(() -> {
            try {
                int n = reportJobService.processPendingJobs();
                if (n > 0) {
                    log.info("Processed {} report job(s)", n);
                }
            } catch (Exception ex) {
                log.error("Report job sweep failed: {}", ex.getMessage());
            }
        }, TimeUnit.SECONDS.toMillis(10), TimeUnit.SECONDS.toMillis(INTERVAL_SECONDS)));
        return "reportJobPoller";
    }
}
