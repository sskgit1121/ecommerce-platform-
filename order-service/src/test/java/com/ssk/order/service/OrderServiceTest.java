package com.ssk.order.service;

import com.ssk.context.TenantContext;
import com.ssk.dto.ApiResponse;
import com.ssk.order.client.InventoryClient;
import com.ssk.order.client.PaymentClient;
import com.ssk.order.client.ProductClient;
import com.ssk.order.client.ShipmentClient;
import com.ssk.order.dto.OrderRequest;
import com.ssk.order.dto.OrderResponse;
import com.ssk.order.model.Order;
import com.ssk.order.repository.OrderRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock private OrderRepository orderRepository;
    @Mock private com.ssk.order.service.DiscountRuleCache discountRuleCache;
    @Mock private InventoryClient inventoryClient;
    @Mock private ProductClient productClient;
    @Mock private PaymentClient paymentClient;
    @Mock private ShipmentClient shipmentClient;
    @Mock private com.ssk.event.LocalEventBus eventBus;

    @InjectMocks
    private OrderServiceImpl orderService;

    @AfterEach
    void cleanup() {
        TenantContext.clear();
    }

    @Test
    void placeOrderOrchestratesServicesEndToEnd() {
        TenantContext.setTenantId("tenant-1");
        OrderRequest request = new OrderRequest("p1", "SKU-1", 2, "CARD", "123 Main St", "u@test.com", null);

        when(productClient.getProductById("p1"))
                .thenReturn(ApiResponse.ok(new ProductClient.ProductResponse("p1", "Phone", BigDecimal.TEN, "Desc")));
        when(inventoryClient.isInventoryAvailable("SKU-1", 2)).thenReturn(ApiResponse.ok(true));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderResponse response = orderService.placeOrder(request);

        assertEquals("CONFIRMED", response.status());
        assertEquals(BigDecimal.valueOf(20), response.totalPrice());
        verify(inventoryClient).deductInventory("SKU-1", 2);
        verify(paymentClient).processPayment(any());
        verify(shipmentClient).createShipment(any());
        verify(eventBus).publish(eq("order.placed"), any());
    }

    @Test
    void placeOrderCompensatesInventoryWhenPaymentFails() {
        TenantContext.setTenantId("tenant-1");
        OrderRequest request = new OrderRequest("p1", "SKU-1", 3, "CARD", null, null, null);

        when(productClient.getProductById("p1"))
                .thenReturn(ApiResponse.ok(new ProductClient.ProductResponse("p1", "Phone", BigDecimal.TEN, "Desc")));
        when(inventoryClient.isInventoryAvailable("SKU-1", 3)).thenReturn(ApiResponse.ok(true));
        when(paymentClient.processPayment(any())).thenThrow(new IllegalStateException("Payment declined"));

        assertThrows(IllegalStateException.class, () -> orderService.placeOrder(request));
        verify(inventoryClient).deductInventory("SKU-1", 3);
        verify(inventoryClient).restoreInventory(eq("SKU-1"), eq(3));
    }
}
