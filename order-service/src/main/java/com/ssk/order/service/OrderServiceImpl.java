package com.ssk.order.service;

import com.ssk.context.TenantContext;
import com.ssk.dto.ApiResponse;
import com.ssk.exception.BadRequestException;
import com.ssk.exception.ConflictException;
import com.ssk.exception.NotFoundException;
import com.ssk.event.LocalEventBus;
import com.ssk.order.client.InventoryClient;
import com.ssk.order.client.PaymentClient;
import com.ssk.order.client.ProductClient;
import com.ssk.order.client.ShipmentClient;
import com.ssk.order.dto.OrderRequest;
import com.ssk.order.dto.OrderResponse;
import com.ssk.order.event.OrderPlacedEvent;
import com.ssk.order.model.DiscountRule;
import com.ssk.order.model.Order;
import com.ssk.order.repository.OrderRepository;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Service
public class OrderServiceImpl implements OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderServiceImpl.class);

    private final OrderRepository orderRepository;
    private final DiscountRuleCache discountRuleCache;
    private final InventoryClient inventoryClient;
    private final ProductClient productClient;
    private final PaymentClient paymentClient;
    private final ShipmentClient shipmentClient;
    private final LocalEventBus eventBus;

    public OrderServiceImpl(
            OrderRepository orderRepository,
            DiscountRuleCache discountRuleCache,
            InventoryClient inventoryClient,
            ProductClient productClient,
            PaymentClient paymentClient,
            ShipmentClient shipmentClient,
            LocalEventBus eventBus) {
        this.orderRepository = orderRepository;
        this.discountRuleCache = discountRuleCache;
        this.inventoryClient = inventoryClient;
        this.productClient = productClient;
        this.paymentClient = paymentClient;
        this.shipmentClient = shipmentClient;
        this.eventBus = eventBus;
    }

    @Override
    @CircuitBreaker(name = "inventoryServiceBreaker", fallbackMethod = "inventoryFallback")
    @Retry(name = "orderRetry")
    @Transactional
    public OrderResponse placeOrder(OrderRequest request) {
        if (request.idempotencyKey() != null && !request.idempotencyKey().isBlank()) {
            var existing = orderRepository.findByIdempotencyKeyAndTenantId(
                    request.idempotencyKey(), TenantContext.requireTenantId());
            if (existing.isPresent()) {
                Order order = existing.get();
                return OrderResponse.from(order, "CONFIRMED",
                        "Duplicate request — returning existing order. Tracking ID: " + order.getOrderNumber());
            }
        }
        ApiResponse<ProductClient.ProductResponse> productWrapper;
        try {
            productWrapper = productClient.getProductById(request.productId());
        } catch (FeignException.NotFound ex) {
            throw new NotFoundException("Product code " + request.productId() + " does not exist in catalog.");
        }
        ProductClient.ProductResponse product = productWrapper != null && productWrapper.data() != null
                ? productWrapper.data().result() : null;
        if (product == null) {
            throw new NotFoundException("Product code " + request.productId() + " does not exist in catalog.");
        }

        ApiResponse<Boolean> stockWrapper = inventoryClient.isInventoryAvailable(request.skuCode(), request.quantity());
        boolean inStock = stockWrapper != null && stockWrapper.data() != null
                && Boolean.TRUE.equals(stockWrapper.data().result());
        if (!inStock) {
            throw new ConflictException("Requested quantity for SKU " + request.skuCode() + " is out of stock.");
        }

        String orderNumber = UUID.randomUUID().toString();
        BigDecimal subtotal = product.price().multiply(BigDecimal.valueOf(request.quantity()));
        BigDecimal discountPercent = resolveDiscountPercent(request.skuCode(), request.quantity());
        BigDecimal totalPrice = applyDiscount(subtotal, discountPercent);

        // Deduct inventory and process payment with Saga compensation if payment fails.
        inventoryClient.deductInventory(request.skuCode(), request.quantity());
        try {
            paymentClient.processPayment(new PaymentClient.PaymentPayload(
                    orderNumber,
                    totalPrice,
                    request.paymentMethod() != null ? request.paymentMethod() : "CARD"
            ));
        } catch (RuntimeException ex) {
            compensateInventory(request.skuCode(), request.quantity());
            throw ex;
        }

        Order order = new Order();
        order.setOrderNumber(orderNumber);
        order.setSkuCode(request.skuCode());
        order.setQuantity(request.quantity());
        order.setPrice(totalPrice);
        order.setDiscountPercent(discountPercent);
        order.setIdempotencyKey(request.idempotencyKey());
        Order saved;
        try {
            saved = orderRepository.save(order);
        } catch (RuntimeException ex) {
            compensatePayment(orderNumber);
            compensateInventory(request.skuCode(), request.quantity());
            if (request.idempotencyKey() != null && !request.idempotencyKey().isBlank()) {
                var raced = orderRepository.findByIdempotencyKeyAndTenantId(
                        request.idempotencyKey(), TenantContext.requireTenantId());
                if (raced.isPresent()) {
                    Order winner = raced.get();
                    return OrderResponse.from(winner, "CONFIRMED",
                            "Duplicate request — returning existing order. Tracking ID: " + winner.getOrderNumber());
                }
            }
            throw ex;
        }

        dispatchFulfillment(saved, request);
        eventBus.publish("order.placed", new OrderPlacedEvent(
                saved.getOrderNumber(), saved.getSkuCode(), saved.getQuantity(),
                saved.getPrice(), request.customerEmail(), saved.getTenantId()));

        return OrderResponse.from(saved, "CONFIRMED", "Order placed successfully. Tracking ID: " + orderNumber);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse getOrderById(Long id) {
        Order order = orderRepository.findByIdAndTenantId(id, TenantContext.requireTenantId())
                .orElseThrow(() -> new NotFoundException("Order not found with id: " + id));
        return OrderResponse.from(order, "CONFIRMED", "Order retrieved");
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> getAllOrders() {
        return orderRepository.findAllByTenantId(TenantContext.requireTenantId()).stream()
                .map(order -> OrderResponse.from(order, "CONFIRMED", null))
                .toList();
    }

    public OrderResponse inventoryFallback(OrderRequest request, Throwable throwable) {
        if (throwable instanceof NotFoundException
                || throwable instanceof BadRequestException
                || throwable instanceof ConflictException) {
            throw (RuntimeException) throwable;
        }
        return new OrderResponse(
                null,
                TenantContext.getTenantId(),
                null,
                request != null ? request.skuCode() : null,
                request != null ? request.quantity() : 0,
                BigDecimal.ZERO,
                null,
                "DELAYED",
                "Order processing delayed: downstream service unavailable (" + throwable.getMessage() + ")"
        );
    }

    private void compensatePayment(String orderNumber) {
        try {
            paymentClient.refundPayment(orderNumber);
        } catch (Exception ex) {
            log.error("Failed to refund payment for order {}", orderNumber, ex);
        }
    }

    private void compensateInventory(String skuCode, int quantity) {
        try {
            inventoryClient.restoreInventory(skuCode, quantity);
        } catch (Exception ex) {
            log.error("Failed to compensate inventory for SKU {} quantity {}", skuCode, quantity, ex);
        }
    }

    private BigDecimal resolveDiscountPercent(String skuCode, int quantity) {
        return discountRuleCache
                .activeRules(TenantContext.requireTenantId())
                .stream()
                .filter(rule -> rule.getSkuCode() == null || rule.getSkuCode().isBlank()
                        || rule.getSkuCode().equalsIgnoreCase(skuCode))
                .filter(rule -> rule.getMinQuantity() == null || quantity >= rule.getMinQuantity())
                .map(DiscountRule::getDiscountPercent)
                .filter(pct -> pct != null && pct.signum() > 0)
                .max(BigDecimal::compareTo)
                .orElse(BigDecimal.ZERO);
    }

    private BigDecimal applyDiscount(BigDecimal subtotal, BigDecimal discountPercent) {
        if (discountPercent == null || discountPercent.signum() <= 0) {
            return subtotal;
        }
        return subtotal
                .multiply(BigDecimal.valueOf(100).subtract(discountPercent))
                .divide(BigDecimal.valueOf(100), 2, java.math.RoundingMode.HALF_UP);
    }

    private void dispatchFulfillment(Order order, OrderRequest request) {
        if (request.destinationAddress() != null && !request.destinationAddress().isBlank()) {
            try {
                shipmentClient.createShipment(new ShipmentClient.ShipmentPayload(
                        order.getOrderNumber(), request.destinationAddress()));
            } catch (Exception ex) {
                log.warn("Shipment creation deferred for order {}: {}", order.getOrderNumber(), ex.getMessage());
            }
        }
    }
}
