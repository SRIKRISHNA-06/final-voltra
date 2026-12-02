package com.voltra.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voltra.platform.model.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;

/**
 * Cashfree Payment Gateway client for server-side UPI order creation,
 * payment status verification, webhook signature validation, and refunds.
 * Real payments remain disabled until configured.
 */
@Service
public class CashfreeUpiGateway implements UpiPaymentGateway {

    private final boolean enabled;
    private final String env;
    private final String clientId;
    private final String clientSecret;
    private final String webhookSecret;
    private final String apiVersion;
    private final ObjectMapper objectMapper;

    public CashfreeUpiGateway(
            @Value("${voltra.cashfree.enabled:false}") boolean enabled,
            @Value("${voltra.cashfree.env:SANDBOX}") String env,
            @Value("${voltra.cashfree.client-id:}") String clientId,
            @Value("${voltra.cashfree.client-secret:}") String clientSecret,
            @Value("${voltra.cashfree.webhook-secret:}") String webhookSecret,
            @Value("${voltra.cashfree.api-version:2025-01-01}") String apiVersion,
            ObjectMapper objectMapper) {
        this.enabled = enabled;
        this.env = env;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.webhookSecret = webhookSecret;
        this.apiVersion = apiVersion;
        this.objectMapper = objectMapper;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public boolean isConfigured() {
        return enabled
                && clientId != null && !clientId.isBlank()
                && clientSecret != null && !clientSecret.isBlank();
    }

    public boolean isSandbox() {
        return !"PRODUCTION".equalsIgnoreCase(env);
    }

    public String getBaseUrl() {
        return isSandbox() ? "https://sandbox.cashfree.com/pg" : "https://api.cashfree.com/pg";
    }

    public GatewayOrderResult createUpiOrder(String merchantOrderId, BigDecimal amountInr, User driver) {
        if (!isConfigured()) {
            throw new IllegalStateException("Cashfree UPI gateway is not configured on this server.");
        }
        try {
            String phone = normalizeIndianPhone(driver.getPhone());
            Map<String, Object> customer = new LinkedHashMap<>();
            customer.put("customer_id", "driver_" + driver.getId());
            customer.put("customer_name", driver.getFullName() != null ? driver.getFullName() : "VOLTRA Driver");
            customer.put("customer_email", driver.getEmail());
            customer.put("customer_phone", phone);

            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("payment_methods", "upi");

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("order_id", merchantOrderId);
            payload.put("order_amount", amountInr.setScale(2, RoundingMode.HALF_UP));
            payload.put("order_currency", "INR");
            payload.put("customer_details", customer);
            payload.put("order_meta", meta);

            JsonNode orderNode = postJson(getBaseUrl() + "/orders", payload);
            String cfOrderId = orderNode.path("cf_order_id").asText(merchantOrderId);
            String sessionId = orderNode.path("payment_session_id").asText("");
            String upiUri = null;

            if (!sessionId.isBlank()) {
                Map<String, Object> upiObj = new LinkedHashMap<>();
                upiObj.put("channel", "link");
                Map<String, Object> methodObj = new LinkedHashMap<>();
                methodObj.put("upi", upiObj);
                Map<String, Object> sessionReq = new LinkedHashMap<>();
                sessionReq.put("payment_session_id", sessionId);
                sessionReq.put("payment_method", methodObj);

                JsonNode sessionNode = postJson(getBaseUrl() + "/orders/sessions", sessionReq);
                upiUri = extractUpiUri(sessionNode);
            }
            return new GatewayOrderResult(cfOrderId, sessionId, upiUri);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Cashfree order creation failed: " + e.getMessage());
        }
    }

    public List<GatewayPaymentResult> fetchOrderPayments(String merchantOrderId) {
        if (!isConfigured()) {
            throw new IllegalStateException("Cashfree UPI gateway is not configured on this server.");
        }
        try {
            String body = executeHttp("GET", getBaseUrl() + "/orders/" + merchantOrderId + "/payments", null);
            JsonNode arr = objectMapper.readTree(body);
            List<GatewayPaymentResult> list = new ArrayList<>();
            if (arr.isArray()) {
                for (JsonNode p : arr) {
                    BigDecimal amt = p.hasNonNull("payment_amount")
                            ? p.get("payment_amount").decimalValue()
                            : BigDecimal.ZERO;
                    String err = p.hasNonNull("error_details")
                            ? p.path("error_details").path("error_description").asText(null)
                            : null;
                    list.add(new GatewayPaymentResult(
                            p.path("cf_payment_id").asText(null),
                            p.path("payment_status").asText(""),
                            amt,
                            p.path("payment_currency").asText("INR"),
                            p.path("bank_reference").asText(null),
                            err
                    ));
                }
            }
            return list;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Unable to query Cashfree payment status: " + e.getMessage());
        }
    }

    public GatewayRefundResult initiateRefund(String merchantOrderId, BigDecimal amountInr, String refundId, String note) {
        if (!isConfigured()) {
            throw new IllegalStateException("Cashfree UPI gateway is not configured for refunds.");
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("refund_amount", amountInr.setScale(2, RoundingMode.HALF_UP));
            payload.put("refund_id", refundId);
            payload.put("refund_note", note != null ? note : "VOLTRA booking refund");

            JsonNode node = postJson(getBaseUrl() + "/orders/" + merchantOrderId + "/refunds", payload);
            return new GatewayRefundResult(
                    node.path("cf_refund_id").asText(refundId),
                    node.path("refund_status").asText("PENDING"),
                    node.path("refund_arn").asText(null)
            );
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Cashfree refund initiation failed: " + e.getMessage());
        }
    }

    public boolean verifyWebhookSignature(String timestampHeader, String rawPayload, String signatureHeader) {
        String secret = (webhookSecret != null && !webhookSecret.isBlank()) ? webhookSecret : clientSecret;
        if (secret == null || secret.isBlank()
                || timestampHeader == null || timestampHeader.isBlank()
                || rawPayload == null || signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }
        try {
            long ts = Long.parseLong(timestampHeader.trim());
            long tsMs = ts < 1_000_000_000_000L ? ts * 1000L : ts;
            long skewMs = Math.abs(System.currentTimeMillis() - tsMs);
            if (skewMs > Duration.ofMinutes(5).toMillis()) {
                return false;
            }
            String signedContent = timestampHeader.trim() + rawPayload;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expected = Base64.getEncoder().encodeToString(mac.doFinal(signedContent.getBytes(StandardCharsets.UTF_8)));
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    signatureHeader.trim().getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception e) {
            return false;
        }
    }

    private JsonNode postJson(String url, Map<String, Object> payload) throws Exception {
        String json = objectMapper.writeValueAsString(payload);
        String body = executeHttp("POST", url, json);
        return objectMapper.readTree(body);
    }

    private String executeHttp(String method, String url, String jsonBody) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) URI.create(url).toURL().openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(15_000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("x-api-version", apiVersion);
        conn.setRequestProperty("x-client-id", clientId);
        conn.setRequestProperty("x-client-secret", clientSecret);
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        InputStream stream = (status >= 200 && status < 300) ? conn.getInputStream() : conn.getErrorStream();
        String body = stream != null ? new String(stream.readAllBytes(), StandardCharsets.UTF_8) : "";
        if (status < 200 || status >= 300) {
            throw new IllegalStateException("Cashfree API rejected request (HTTP " + status + ").");
        }
        return body;
    }

    private String extractUpiUri(JsonNode sessionNode) {
        JsonNode payload = sessionNode.path("data").path("payload");
        if (payload.hasNonNull("default")) return payload.get("default").asText();
        if (payload.hasNonNull("gpay")) return payload.get("gpay").asText();
        if (payload.hasNonNull("phonepe")) return payload.get("phonepe").asText();
        if (payload.hasNonNull("paytm")) return payload.get("paytm").asText();
        if (payload.hasNonNull("qrcode")) return payload.get("qrcode").asText();
        return null;
    }

    private String normalizeIndianPhone(String raw) {
        if (raw == null) return "9999999999";
        String digits = raw.replaceAll("\\D", "");
        if (digits.length() >= 10) {
            return digits.substring(digits.length() - 10);
        }
        return "9999999999";
    }
}
