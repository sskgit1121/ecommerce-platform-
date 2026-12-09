package com.ssk.order.service;

import com.ssk.context.TenantContext;
import com.ssk.exception.NotFoundException;
import com.ssk.order.dto.DiscountRuleRequest;
import com.ssk.order.dto.DiscountRuleResponse;
import com.ssk.order.model.DiscountRule;
import com.ssk.order.repository.DiscountRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class DiscountRuleServiceImpl implements DiscountRuleService {

    private final DiscountRuleRepository discountRuleRepository;
    private final DiscountRuleCache discountRuleCache;

    public DiscountRuleServiceImpl(DiscountRuleRepository discountRuleRepository,
                                   DiscountRuleCache discountRuleCache) {
        this.discountRuleRepository = discountRuleRepository;
        this.discountRuleCache = discountRuleCache;
    }

    @Override
    @Transactional
    public DiscountRuleResponse createDiscountRule(DiscountRuleRequest request) {
        DiscountRule rule = new DiscountRule();
        rule.setName(request.name());
        rule.setSkuCode(request.skuCode());
        rule.setMinQuantity(request.minQuantity());
        rule.setDiscountPercent(request.discountPercent());
        rule.setActive(request.active() == null || request.active());
        DiscountRuleResponse response = DiscountRuleResponse.from(discountRuleRepository.save(rule));
        discountRuleCache.invalidateCurrentTenant();
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public List<DiscountRuleResponse> getAllDiscountRules() {
        return discountRuleRepository.findAllByTenantId(TenantContext.requireTenantId()).stream()
                .map(DiscountRuleResponse::from)
                .toList();
    }

    @Override
    @Transactional
    public DiscountRuleResponse deactivateDiscountRule(Long id) {
        DiscountRule rule = discountRuleRepository
                .findByIdAndTenantId(id, TenantContext.requireTenantId())
                .orElseThrow(() -> new NotFoundException("Discount rule not found with id: " + id));
        rule.setActive(false);
        DiscountRuleResponse response = DiscountRuleResponse.from(discountRuleRepository.save(rule));
        discountRuleCache.invalidateCurrentTenant();
        return response;
    }
}
