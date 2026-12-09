package com.ssk.inventory.service;

import com.ssk.inventory.dto.InventoryRequest;
import com.ssk.inventory.dto.InventoryResponse;
import com.ssk.inventory.dto.InventoryHoldResponse;

import java.util.List;

public interface InventoryService {

    InventoryResponse createInventory(InventoryRequest request);

    boolean isInventoryAvailable(String skuCode, int quantity);

    List<InventoryResponse> getAllInventory();

    InventoryResponse deductInventory(String skuCode, Integer quantity);

    InventoryResponse restoreInventory(String skuCode, Integer quantity);

    InventoryResponse updateInventory(InventoryRequest request);

    InventoryHoldResponse createInventoryHold(String skuCode, int quantity, long ttlSeconds);

    InventoryHoldResponse confirmInventoryHold(Long inventoryHoldId);

    InventoryHoldResponse releaseInventoryHold(Long inventoryHoldId);

    java.util.List<InventoryHoldResponse> getAllInventoryHolds();
}
