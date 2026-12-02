package com.voltra.platform.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "payment_transactions")
public class PaymentTransaction {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "booking_id", nullable = false)
    private Booking booking;

    @Column(nullable = false)
    private Long driverId;

    @Column(nullable = false)
    private Long hostId;

    @Column(nullable = false, unique = true, length = 80)
    private String merchantOrderId;

    @Column(length = 80)
    private String pspOrderId;

    @Column(length = 255)
    private String pspPaymentSessionId;

    @Column(unique = true, length = 80)
    private String pspPaymentId;

    @Column(unique = true, length = 80)
    private String bankReferenceUtr;

    @Column(length = 80)
    private String claimedUtr;

    @Column(nullable = false, length = 80)
    private String expectedPayeeVpa;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 10)
    private String currency = "INR";

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PaymentTransactionStatus status = PaymentTransactionStatus.CREATED;

    @Column(nullable = false, length = 30)
    private String pspProvider = "CASHFREE_UPI";

    @Column(length = 40)
    private String verificationSource;

    @Column(length = 255)
    private String failureReason;

    @Column(length = 512)
    private String upiIntentUri;

    @Column
    private LocalDateTime verifiedAt;

    @Column(nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(nullable = false)
    private LocalDateTime updatedAt = LocalDateTime.now();

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Booking getBooking() { return booking; }
    public void setBooking(Booking booking) { this.booking = booking; }
    public Long getDriverId() { return driverId; }
    public void setDriverId(Long driverId) { this.driverId = driverId; }
    public Long getHostId() { return hostId; }
    public void setHostId(Long hostId) { this.hostId = hostId; }
    public String getMerchantOrderId() { return merchantOrderId; }
    public void setMerchantOrderId(String merchantOrderId) { this.merchantOrderId = merchantOrderId; }
    public String getPspOrderId() { return pspOrderId; }
    public void setPspOrderId(String pspOrderId) { this.pspOrderId = pspOrderId; }
    public String getPspPaymentSessionId() { return pspPaymentSessionId; }
    public void setPspPaymentSessionId(String pspPaymentSessionId) { this.pspPaymentSessionId = pspPaymentSessionId; }
    public String getPspPaymentId() { return pspPaymentId; }
    public void setPspPaymentId(String pspPaymentId) { this.pspPaymentId = pspPaymentId; }
    public String getBankReferenceUtr() { return bankReferenceUtr; }
    public void setBankReferenceUtr(String bankReferenceUtr) { this.bankReferenceUtr = bankReferenceUtr; }
    public String getClaimedUtr() { return claimedUtr; }
    public void setClaimedUtr(String claimedUtr) { this.claimedUtr = claimedUtr; }
    public String getExpectedPayeeVpa() { return expectedPayeeVpa; }
    public void setExpectedPayeeVpa(String expectedPayeeVpa) { this.expectedPayeeVpa = expectedPayeeVpa; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public PaymentTransactionStatus getStatus() { return status; }
    public void setStatus(PaymentTransactionStatus status) { this.status = status; }
    public String getPspProvider() { return pspProvider; }
    public void setPspProvider(String pspProvider) { this.pspProvider = pspProvider; }
    public String getVerificationSource() { return verificationSource; }
    public void setVerificationSource(String verificationSource) { this.verificationSource = verificationSource; }
    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String failureReason) { this.failureReason = failureReason; }
    public String getUpiIntentUri() { return upiIntentUri; }
    public void setUpiIntentUri(String upiIntentUri) { this.upiIntentUri = upiIntentUri; }
    public LocalDateTime getVerifiedAt() { return verifiedAt; }
    public void setVerifiedAt(LocalDateTime verifiedAt) { this.verifiedAt = verifiedAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
