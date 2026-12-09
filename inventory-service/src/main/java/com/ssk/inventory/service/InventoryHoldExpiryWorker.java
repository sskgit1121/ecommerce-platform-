package com.ssk.inventory.service;

import com.ssk.inventory.model.InventoryHold;
import com.ssk.inventory.repository.InventoryHoldRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;

/**
 * Per-inventoryHold expiry in its own transaction — separate bean so the
 * {@code @Transactional} proxy actually applies when invoked by
 * {@link InventoryHoldExpiryService#expireDueHolds()}.
 */
@Service
public class InventoryHoldExpiryWorker {

    private final InventoryHoldRepository inventoryHoldRepository;
    private final InventoryHoldExpirySupport support;

    public InventoryHoldExpiryWorker(InventoryHoldRepository inventoryHoldRepository,
                                 InventoryHoldExpirySupport support) {
        this.inventoryHoldRepository = inventoryHoldRepository;
        this.support = support;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean expireOne(Long inventoryHoldId, String tenantId) {
        com.ssk.context.TenantContext.setTenantId(tenantId);
        // The tenant must stay bound until the transaction commits — entity
        // @PreUpdate guards read TenantContext during flush, which happens
        // after this method returns. Clear only after completion.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                com.ssk.context.TenantContext.clear();
            }
        });
        try {
            InventoryHold inventoryHold = inventoryHoldRepository
                    .findByIdAndTenantId(inventoryHoldId, tenantId)
                    .orElse(null);
            if (inventoryHold == null || inventoryHold.getStatus() != InventoryHold.Status.HELD
                    || inventoryHold.getExpiresAt().isAfter(Instant.now())) {
                return false;
            }
            support.releaseHeldQuantity(inventoryHold);
            inventoryHold.setStatus(InventoryHold.Status.EXPIRED);
            inventoryHoldRepository.save(inventoryHold);
            return true;
        } catch (RuntimeException ex) {
            com.ssk.context.TenantContext.clear();
            throw ex;
        }
    }
}
