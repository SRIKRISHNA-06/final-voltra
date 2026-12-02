package com.voltra.platform.service;

import com.voltra.platform.model.User;
import java.math.BigDecimal;
import java.util.List;

public interface UpiPaymentGateway {
    record GatewayOrderResult(String pspOrderId, String paymentSessionId, String upiIntentUri) {}

    record GatewayPaymentResult(
            String pspPaymentId,
            String status,
            BigDecimal amount,
            String currency,
            String bankReferenceUtr,
            String errorMessage
    ) {}

    record GatewayRefundResult(String pspRefundId, String status, String refundArn) {}

    boolean isEnabled();
    boolean isConfigured();
    boolean isSandbox();
    GatewayOrderResult createUpiOrder(String merchantOrderId, BigDecimal amountInr, User driver);
    List<GatewayPaymentResult> fetchOrderPayments(String merchantOrderId);
    GatewayRefundResult initiateRefund(String merchantOrderId, BigDecimal amountInr, String refundId, String note);
    boolean verifyWebhookSignature(String timestampHeader, String rawPayload, String signatureHeader);
}

