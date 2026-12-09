package com.ssk.inventory.config;

import com.ssk.inventory.service.InventoryHoldExpiryService;
import com.ssk.scheduler.SimpleTaskScheduler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@Configuration
public class InventoryHoldSchedulerConfig {

    private static final Logger log = LoggerFactory.getLogger(InventoryHoldSchedulerConfig.class);
    private static final long INTERVAL_SECONDS = 30;

    @Bean(destroyMethod = "close")
    public SimpleTaskScheduler inventoryHoldScheduler() {
        return new SimpleTaskScheduler(1);
    }

    /** Starts the periodic expiry sweep 10s after boot, every 30s. */
    @Bean
    public String inventoryHoldExpiryJob(SimpleTaskScheduler scheduler, InventoryHoldExpiryService expiryService) {
        AtomicReference<ScheduledFuture<?>> ref = new AtomicReference<>();
        ref.set(scheduler.scheduleAtFixedRate(() -> {
            try {
                int n = expiryService.expireDueHolds();
                if (n > 0) {
                    log.info("Expired {} inventory hold(s)", n);
                }
            } catch (Exception ex) {
                log.error("Hold expiry sweep failed: {}", ex.getMessage());
            }
        }, TimeUnit.SECONDS.toMillis(10), TimeUnit.SECONDS.toMillis(INTERVAL_SECONDS)));
        return "inventoryHoldExpiryJob";
    }
}
