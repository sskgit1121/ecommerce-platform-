package com.ssk.inventory.dto;

import com.ssk.inventory.model.InventoryHold;

import java.time.Instant;

public record InventoryHoldResponse(
        Long id,
        String tenantId,
        String skuCode,
        Integer quantity,
        InventoryHold.Status status,
        Instant expiresAt,
        Instant createdAt
) {
    public static InventoryHoldResponse from(InventoryHold hold) {
        return new InventoryHoldResponse(
                hold.getId(),
                hold.getTenantId(),
                hold.getSkuCode(),
                hold.getQuantity(),
                hold.getStatus(),
                hold.getExpiresAt(),
                hold.getCreatedAt()
        );
    }
}
