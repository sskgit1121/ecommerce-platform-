package com.ssk.order.controller;

import com.ssk.dto.ApiResponse;
import com.ssk.order.dto.DiscountRuleRequest;
import com.ssk.order.dto.DiscountRuleResponse;
import com.ssk.order.service.DiscountRuleService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/pricing/rules")
public class PricingController {

    private final DiscountRuleService discountRuleService;

    public PricingController(DiscountRuleService discountRuleService) {
        this.discountRuleService = discountRuleService;
    }

    @PostMapping
    @PreAuthorize("hasAnyAuthority('order:write', 'internal:service')")
    public ResponseEntity<ApiResponse<DiscountRuleResponse>> createDiscountRule(@Valid @RequestBody DiscountRuleRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created("Discount rule created", discountRuleService.createDiscountRule(request)));
    }

    @GetMapping
    @PreAuthorize("hasAnyAuthority('order:read', 'internal:service')")
    public ResponseEntity<ApiResponse<List<DiscountRuleResponse>>> getAllDiscountRules() {
        return ResponseEntity.ok(ApiResponse.ok(discountRuleService.getAllDiscountRules()));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('order:write', 'internal:service')")
    public ResponseEntity<ApiResponse<DiscountRuleResponse>> deactivateDiscountRule(@PathVariable("id") Long id) {
        return ResponseEntity.ok(ApiResponse.ok("Discount rule deactivated",
                discountRuleService.deactivateDiscountRule(id)));
    }
}
