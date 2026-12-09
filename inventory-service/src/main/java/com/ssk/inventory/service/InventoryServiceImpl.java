package com.ssk.inventory.service;

import com.ssk.context.TenantContext;
import com.ssk.exception.BadRequestException;
import com.ssk.exception.ConflictException;
import com.ssk.exception.NotFoundException;
import com.ssk.inventory.dto.InventoryRequest;
import com.ssk.inventory.dto.InventoryResponse;
import com.ssk.inventory.dto.InventoryHoldResponse;
import com.ssk.inventory.model.Inventory;
import com.ssk.inventory.model.InventoryHold;
import com.ssk.inventory.repository.InventoryRepository;
import com.ssk.inventory.repository.InventoryHoldRepository;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
public class InventoryServiceImpl implements InventoryService {

    private final InventoryRepository inventoryRepository;
    private final InventoryHoldRepository inventoryHoldRepository;

    public InventoryServiceImpl(InventoryRepository inventoryRepository,
                                InventoryHoldRepository inventoryHoldRepository) {
        this.inventoryRepository = inventoryRepository;
        this.inventoryHoldRepository = inventoryHoldRepository;
    }

    @Override
    @Transactional
    public InventoryResponse createInventory(InventoryRequest request) {
        String tenantId = TenantContext.requireTenantId();
        if (inventoryRepository.existsBySkuCodeAndTenantId(request.skuCode(), tenantId)) {
            throw new ConflictException("Inventory SKU already exists for this tenant");
        }

        Inventory inventory = new Inventory();
        inventory.setSkuCode(request.skuCode());
        inventory.setQuantity(request.quantity());
        return InventoryResponse.from(inventoryRepository.save(inventory));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isInventoryAvailable(String skuCode, int quantity) {
        if (quantity < 0) {
            throw new BadRequestException("Quantity cannot be negative");
        }
        String tenantId = TenantContext.requireTenantId();
        return inventoryRepository.findBySkuCodeAndTenantId(skuCode, tenantId)
                .map(item -> item.getQuantity() - item.getHeldQuantity() >= quantity)
                .orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<InventoryResponse> getAllInventory() {
        return inventoryRepository.findAllByTenantId(TenantContext.requireTenantId()).stream()
                .map(InventoryResponse::from)
                .toList();
    }

    @Override
    @Transactional
    public InventoryResponse deductInventory(String skuCode, Integer quantity) {
        return updateInventoryDelta(skuCode, -requirePositive(quantity));
    }

    @Override
    @Transactional
    public InventoryResponse restoreInventory(String skuCode, Integer quantity) {
        return updateInventoryDelta(skuCode, requirePositive(quantity));
    }

    @Override
    @Transactional
    public InventoryResponse updateInventory(InventoryRequest request) {
        Inventory existing = findTenantInventory(request.skuCode());
        existing.setQuantity(request.quantity());
        return InventoryResponse.from(inventoryRepository.save(existing));
    }

    private InventoryResponse updateInventoryDelta(String skuCode, int delta) {
        Inventory inventory = findTenantInventory(skuCode);
        int updatedQty = inventory.getQuantity() + delta;
        if (updatedQty < 0) {
            throw new ConflictException("Insufficient inventory for SKU: " + skuCode);
        }
        inventory.setQuantity(updatedQty);
        return InventoryResponse.from(inventoryRepository.save(inventory));
    }

    @Override
    @Transactional
    public InventoryHoldResponse createInventoryHold(String skuCode, int quantity, long ttlSeconds) {
        int requestedQuantity = requirePositive(quantity);
        long ttl = ttlSeconds > 0 ? ttlSeconds : 300;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Inventory inventory = findTenantInventory(skuCode);
                int available = inventory.getQuantity() - inventory.getHeldQuantity();
                if (available < requestedQuantity) {
                    throw new ConflictException("Insufficient available inventory for SKU: " + skuCode
                            + " (available=" + available + ", requested=" + requestedQuantity + ")");
                }
                inventory.setHeldQuantity(inventory.getHeldQuantity() + requestedQuantity);
                inventoryRepository.save(inventory);

                InventoryHold inventoryHold = new InventoryHold();
                inventoryHold.setSkuCode(skuCode);
                inventoryHold.setQuantity(requestedQuantity);
                inventoryHold.setExpiresAt(Instant.now().plusSeconds(ttl));
                return InventoryHoldResponse.from(inventoryHoldRepository.save(inventoryHold));
            } catch (ObjectOptimisticLockingFailureException ex) {
                if (attempt == 2) {
                    throw new ConflictException("Concurrent inventory update — please retry");
                }
            }
        }
        throw new ConflictException("Concurrent inventory update — please retry");
    }

    @Override
    @Transactional
    public InventoryHoldResponse confirmInventoryHold(Long inventoryHoldId) {
        InventoryHold inventoryHold = requireActiveInventoryHold(inventoryHoldId);
        adjustHeldQuantityAndInventory(inventoryHold, -inventoryHold.getQuantity(), -inventoryHold.getQuantity());
        inventoryHold.setStatus(InventoryHold.Status.CONFIRMED);
        return InventoryHoldResponse.from(inventoryHoldRepository.save(inventoryHold));
    }

    @Override
    @Transactional
    public InventoryHoldResponse releaseInventoryHold(Long inventoryHoldId) {
        InventoryHold inventoryHold = requireActiveInventoryHold(inventoryHoldId);
        adjustHeldQuantityAndInventory(inventoryHold, -inventoryHold.getQuantity(), 0);
        inventoryHold.setStatus(InventoryHold.Status.RELEASED);
        return InventoryHoldResponse.from(inventoryHoldRepository.save(inventoryHold));
    }

    @Override
    @Transactional(readOnly = true)
    public List<InventoryHoldResponse> getAllInventoryHolds() {
        return inventoryHoldRepository.findAllByTenantId(TenantContext.requireTenantId()).stream()
                .map(InventoryHoldResponse::from)
                .toList();
    }

    private InventoryHold requireActiveInventoryHold(Long inventoryHoldId) {
        InventoryHold inventoryHold = inventoryHoldRepository
                .findByIdAndTenantId(inventoryHoldId, TenantContext.requireTenantId())
                .orElseThrow(() -> new NotFoundException("Inventory inventoryHold not found with id: " + inventoryHoldId));
        if (inventoryHold.getStatus() != InventoryHold.Status.HELD) {
            throw new ConflictException("Inventory hold " + inventoryHoldId + " is already " + inventoryHold.getStatus());
        }
        if (inventoryHold.getExpiresAt().isBefore(Instant.now())) {
            throw new ConflictException("Inventory hold " + inventoryHoldId + " has expired");
        }
        return inventoryHold;
    }

    /** heldQuantityDelta applies to heldQuantity; inventoryDelta applies to sellable quantity. */
    private void adjustHeldQuantityAndInventory(InventoryHold inventoryHold, int heldQuantityDelta, int inventoryDelta) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                Inventory inventory = findTenantInventory(inventoryHold.getSkuCode());
                inventory.setHeldQuantity(inventory.getHeldQuantity() + heldQuantityDelta);
                int newQuantity = inventory.getQuantity() + inventoryDelta;
                if (newQuantity < 0) {
                    throw new ConflictException("Insufficient inventory to confirm inventoryHold for SKU: " + inventoryHold.getSkuCode());
                }
                inventory.setQuantity(newQuantity);
                inventoryRepository.save(inventory);
                return;
            } catch (ObjectOptimisticLockingFailureException ex) {
                if (attempt == 2) {
                    throw new ConflictException("Concurrent inventory update — please retry");
                }
            }
        }
        throw new ConflictException("Concurrent inventory update — please retry");
    }

    private Inventory findTenantInventory(String skuCode) {
        String tenantId = TenantContext.requireTenantId();
        return inventoryRepository.findBySkuCodeAndTenantId(skuCode, tenantId)
                .orElseThrow(() -> new NotFoundException("SKU not found or access denied"));
    }

    private int requirePositive(Integer quantity) {
        if (quantity == null || quantity <= 0) {
            throw new BadRequestException("Quantity must be greater than zero");
        }
        return quantity;
    }
}
