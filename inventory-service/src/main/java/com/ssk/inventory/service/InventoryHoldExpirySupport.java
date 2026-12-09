package com.ssk.inventory.service;

import com.ssk.context.TenantContext;
import com.ssk.exception.ConflictException;
import com.ssk.inventory.model.Inventory;
import com.ssk.inventory.model.InventoryHold;
import com.ssk.inventory.repository.InventoryRepository;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;

/** Shared optimistic-lock retry for releasing held quantity back to inventory. */
@Service
public class InventoryHoldExpirySupport {

    private final InventoryRepository inventoryRepository;

    public InventoryHoldExpirySupport(InventoryRepository inventoryRepository) {
        this.inventoryRepository = inventoryRepository;
    }

    public void releaseHeldQuantity(InventoryHold inventoryHold) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Inventory inventory = inventoryRepository
                        .findBySkuCodeAndTenantId(inventoryHold.getSkuCode(), TenantContext.requireTenantId())
                        .orElse(null);
                if (inventory == null) {
                    return;
                }
                int newHeld = inventory.getHeldQuantity() - inventoryHold.getQuantity();
                inventory.setHeldQuantity(Math.max(0, newHeld));
                inventoryRepository.save(inventory);
                return;
            } catch (ObjectOptimisticLockingFailureException ex) {
                if (attempt == 2) {
                    throw new ConflictException("Concurrent inventory update while expiring inventory hold " + inventoryHold.getId());
                }
            }
        }
    }
}
