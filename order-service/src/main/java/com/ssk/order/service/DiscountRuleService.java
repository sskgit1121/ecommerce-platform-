package com.ssk.order.service;

import com.ssk.order.dto.DiscountRuleRequest;
import com.ssk.order.dto.DiscountRuleResponse;

import java.util.List;

public interface DiscountRuleService {

    DiscountRuleResponse createDiscountRule(DiscountRuleRequest request);

    List<DiscountRuleResponse> getAllDiscountRules();

    DiscountRuleResponse deactivateDiscountRule(Long id);
}
