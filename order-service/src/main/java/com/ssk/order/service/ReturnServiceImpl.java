package com.ssk.order.service;

import com.ssk.context.TenantContext;
import com.ssk.dto.ApiResponse;
import com.ssk.exception.ConflictException;
import com.ssk.exception.NotFoundException;
import com.ssk.event.LocalEventBus;
import com.ssk.order.client.InventoryClient;
import com.ssk.order.client.PaymentClient;
import com.ssk.order.dto.ReturnRequest;
import com.ssk.order.dto.ReturnResponse;
import com.ssk.order.event.ReturnDecidedEvent;
import com.ssk.order.model.Order;
import com.ssk.order.model.ReturnCase;
import com.ssk.order.repository.OrderRepository;
import com.ssk.order.repository.ReturnCaseRepository;
import feign.FeignException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
public class ReturnServiceImpl implements ReturnService {

    private static final Logger log = LoggerFactory.getLogger(ReturnServiceImpl.class);

    private final ReturnCaseRepository returnCaseRepository;
    private final OrderRepository orderRepository;
    private final PaymentClient paymentClient;
    private final InventoryClient inventoryClient;
    private final LocalEventBus eventBus;

    public ReturnServiceImpl(
            ReturnCaseRepository returnCaseRepository,
            OrderRepository orderRepository,
            PaymentClient paymentClient,
            InventoryClient inventoryClient,
            LocalEventBus eventBus) {
        this.returnCaseRepository = returnCaseRepository;
        this.orderRepository = orderRepository;
        this.paymentClient = paymentClient;
        this.inventoryClient = inventoryClient;
        this.eventBus = eventBus;
    }

    @Override
    @Transactional
    public ReturnResponse createReturn(ReturnRequest request) {
        String tenantId = TenantContext.requireTenantId();
        Order order = orderRepository.findByOrderNumberAndTenantId(request.orderNumber(), tenantId)
                .orElseThrow(() -> new NotFoundException("Order not found: " + request.orderNumber()));
        if (returnCaseRepository.existsByOrderNumberAndTenantIdAndStatus(
                request.orderNumber(), tenantId, ReturnCase.Status.PENDING)) {
            throw new ConflictException("A pending return already exists for order " + request.orderNumber());
        }
        ReturnCase returnCase = new ReturnCase();
        returnCase.setOrderNumber(order.getOrderNumber());
        returnCase.setReason(request.reason());
        returnCase.setRequestedBy(currentUser());
        return ReturnResponse.from(returnCaseRepository.save(returnCase));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ReturnResponse> getAllReturns() {
        return returnCaseRepository.findAllByTenantId(TenantContext.requireTenantId()).stream()
                .map(ReturnResponse::from)
                .toList();
    }

    @Override
    @Transactional
    public ReturnResponse approveReturn(Long id) {
        ReturnCase returnCase = requirePending(id);
        Order order = orderRepository
                .findByOrderNumberAndTenantId(returnCase.getOrderNumber(), TenantContext.requireTenantId())
                .orElseThrow(() -> new NotFoundException("Order not found: " + returnCase.getOrderNumber()));

        try {
            paymentClient.refundPayment(order.getOrderNumber());
        } catch (FeignException.NotFound ex) {
            throw new NotFoundException("Payment not found for order " + order.getOrderNumber());
        } catch (FeignException.Conflict ex) {
            throw new ConflictException("Payment for order " + order.getOrderNumber() + " is not refundable");
        }

        try {
            inventoryClient.restoreInventory(order.getSkuCode(), order.getQuantity());
        } catch (RuntimeException ex) {
            log.warn("Refund succeeded but inventory restore failed for order {}: {}",
                    order.getOrderNumber(), ex.getMessage());
        }

        returnCase.setStatus(ReturnCase.Status.APPROVED);
        returnCase.setDecidedBy(currentUser());
        returnCase.setDecidedAt(Instant.now());
        ReturnResponse response = ReturnResponse.from(returnCaseRepository.save(returnCase));
        eventBus.publish("return.decided", new ReturnDecidedEvent(
                returnCase.getOrderNumber(), "APPROVED", returnCase.getDecidedBy(),
                returnCase.getTenantId()));
        return response;
    }

    @Override
    @Transactional
    public ReturnResponse rejectReturn(Long id) {
        ReturnCase returnCase = requirePending(id);
        returnCase.setStatus(ReturnCase.Status.REJECTED);
        returnCase.setDecidedBy(currentUser());
        returnCase.setDecidedAt(Instant.now());
        ReturnResponse response = ReturnResponse.from(returnCaseRepository.save(returnCase));
        eventBus.publish("return.decided", new ReturnDecidedEvent(
                returnCase.getOrderNumber(), "REJECTED", returnCase.getDecidedBy(),
                returnCase.getTenantId()));
        return response;
    }

    private ReturnCase requirePending(Long id) {
        ReturnCase returnCase = returnCaseRepository
                .findByIdAndTenantId(id, TenantContext.requireTenantId())
                .orElseThrow(() -> new NotFoundException("Return case not found with id: " + id));
        if (returnCase.getStatus() != ReturnCase.Status.PENDING) {
            throw new ConflictException("Return case " + id + " is already " + returnCase.getStatus());
        }
        return returnCase;
    }

    private String currentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null ? auth.getName() : "system";
    }
}
