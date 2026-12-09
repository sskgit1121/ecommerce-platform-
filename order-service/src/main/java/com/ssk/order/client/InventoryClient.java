package com.ssk.order.client;

import com.ssk.dto.ApiResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "inventory-service")
public interface InventoryClient {

    @GetMapping("/api/v1/erp/inventory/check")
    ApiResponse<Boolean> isInventoryAvailable(@RequestParam("skuCode") String skuCode, @RequestParam("quantity") int quantity);

    @PostMapping("/api/v1/erp/inventory/deduct/{skuCode}/{quantity}")
    ApiResponse<Object> deductInventory(@PathVariable("skuCode") String skuCode, @PathVariable("quantity") int quantity);

    @PostMapping("/api/v1/erp/inventory/restore/{skuCode}/{quantity}")
    ApiResponse<Object> restoreInventory(@PathVariable("skuCode") String skuCode, @PathVariable("quantity") int quantity);
}
