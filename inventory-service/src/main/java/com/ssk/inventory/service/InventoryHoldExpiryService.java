package com.ssk.inventory.service;

import com.ssk.inventory.model.InventoryHold;
import com.ssk.inventory.repository.InventoryHoldRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * Scheduler entry point — runs with NO tenant context so the Hibernate tenant
 * filter stays disabled and the scan sees holds across all tenants. Each inventoryHold
 * is then expired by {@link InventoryHoldExpiryWorker} in its own transaction with
 * the correct tenant bound.
 */
@Service
public class InventoryHoldExpiryService {

    private static final Logger log = LoggerFactory.getLogger(InventoryHoldExpiryService.class);

    private final InventoryHoldRepository inventoryHoldRepository;
    private final InventoryHoldExpiryWorker worker;

    public InventoryHoldExpiryService(InventoryHoldRepository inventoryHoldRepository,
                             InventoryHoldExpiryWorker worker) {
        this.inventoryHoldRepository = inventoryHoldRepository;
        this.worker = worker;
    }

    public int expireDueHolds() {
        List<InventoryHold> due = inventoryHoldRepository.findByStatusAndExpiresAtBefore(
                InventoryHold.Status.HELD, Instant.now());
        int expired = 0;
        for (InventoryHold inventoryHold : due) {
            try {
                if (worker.expireOne(inventoryHold.getId(), inventoryHold.getTenantId())) {
                    expired++;
                }
            } catch (Exception ex) {
                log.error("Failed to expire inventory inventoryHold {}: {}", inventoryHold.getId(), ex.getMessage());
            }
        }
        return expired;
    }
}
