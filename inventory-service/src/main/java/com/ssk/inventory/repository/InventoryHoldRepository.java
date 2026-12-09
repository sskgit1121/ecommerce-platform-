package com.ssk.inventory.repository;

import com.ssk.inventory.model.InventoryHold;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface InventoryHoldRepository extends JpaRepository<InventoryHold, Long> {

    List<InventoryHold> findAllByTenantId(String tenantId);

    Optional<InventoryHold> findByIdAndTenantId(Long id, String tenantId);

    List<InventoryHold> findByStatusAndExpiresAtBefore(InventoryHold.Status status, Instant before);
}
