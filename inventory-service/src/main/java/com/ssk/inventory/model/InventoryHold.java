package com.ssk.inventory.model;

import com.ssk.context.TenantContext;
import jakarta.persistence.*;

import java.time.Instant;

import org.hibernate.annotations.Filter;

/**
 * Temporary inventory reservation ("seat hold") — quantity is set aside for a
 * limited time; the holder must confirm (deduct) or release before expiry.
 * Mirrors the BookMyShow seat-lock pattern on top of inventory levels.
 */
@Entity
@Table(name = "t_inventory_holds", indexes = {
        @Index(name = "idx_inventory_holds_tenant", columnList = "tenant_id"),
        @Index(name = "idx_inventory_holds_status_expiry", columnList = "status,expires_at")
})
@Filter(name = "tenantFilter", condition = "tenant_id = :tenantId")
public class InventoryHold {

    public enum Status {
        HELD, CONFIRMED, RELEASED, EXPIRED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private String tenantId;

    @Column(name = "sku_code", nullable = false)
    private String skuCode;

    @Column(name = "quantity", nullable = false)
    private Integer quantity;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status = Status.HELD;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    public void autoAssignTenantContext() {
        String currentTenant = TenantContext.requireTenantId();
        if (this.tenantId != null && !this.tenantId.isBlank() && !this.tenantId.equals(currentTenant)) {
            throw new IllegalStateException("Cannot create inventory hold for another tenant");
        }
        this.tenantId = currentTenant;
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public Long getId() { return id; }
    public String getTenantId() { return tenantId; }
    public String getSkuCode() { return skuCode; }
    public void setSkuCode(String skuCode) { this.skuCode = skuCode; }
    public Integer getQuantity() { return quantity; }
    public void setQuantity(Integer quantity) { this.quantity = quantity; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public Instant getCreatedAt() { return createdAt; }
}
