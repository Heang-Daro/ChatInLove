package org.dr.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.dr.dto.billing.BillingPlanDto;
import org.dr.dto.billing.CreateCheckoutRequest;
import org.dr.dto.billing.PaymentOrderResponse;
import org.dr.model.User;
import org.dr.service.billing.BillingService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Thin REST controller for user Premium checkout via Bakong KHQR (SRP).
 */
@RestController
@RequestMapping("/api/billing")
@RequiredArgsConstructor
public class BillingController {

    private final BillingService billingService;

    @GetMapping("/plans")
    public ResponseEntity<List<BillingPlanDto>> getPlans() {
        return ResponseEntity.ok(billingService.getPlans());
    }

    @PostMapping("/checkout")
    public ResponseEntity<PaymentOrderResponse> createCheckout(
            @AuthenticationPrincipal User user,
            @Valid @RequestBody CreateCheckoutRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(billingService.createKhqrCheckout(user.getId(), request.planCode()));
    }

    @GetMapping("/orders/my")
    public ResponseEntity<List<PaymentOrderResponse>> getMyOrders(@AuthenticationPrincipal User user) {
        return ResponseEntity.ok(billingService.getMyOrders(user.getId()));
    }

    @GetMapping("/orders/{orderId}")
    public ResponseEntity<PaymentOrderResponse> getOrder(
            @AuthenticationPrincipal User user,
            @PathVariable String orderId) {
        return ResponseEntity.ok(billingService.getOrderForUser(user.getId(), orderId));
    }

    @PostMapping("/orders/{orderId}/verify")
    public ResponseEntity<Map<String, Object>> verifyOrder(
            @AuthenticationPrincipal User user,
            @PathVariable String orderId) {
        return ResponseEntity.ok(billingService.verifyOrder(user.getId(), orderId));
    }
}
