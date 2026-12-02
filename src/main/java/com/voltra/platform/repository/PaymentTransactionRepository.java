package com.voltra.platform.repository;

import com.voltra.platform.model.PaymentTransaction;
import com.voltra.platform.model.PaymentTransactionStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, Long> {
    Optional<PaymentTransaction> findByBookingId(Long bookingId);
    Optional<PaymentTransaction> findByMerchantOrderId(String merchantOrderId);
    Optional<PaymentTransaction> findByPspOrderId(String pspOrderId);
    Optional<PaymentTransaction> findByBankReferenceUtr(String bankReferenceUtr);
    Optional<PaymentTransaction> findByClaimedUtr(String claimedUtr);
    boolean existsByBankReferenceUtr(String bankReferenceUtr);
    boolean existsByClaimedUtrAndBookingIdNot(String claimedUtr, Long bookingId);
    boolean existsByPspPaymentId(String pspPaymentId);
    List<PaymentTransaction> findByDriverIdOrderByCreatedAtDesc(Long driverId);
    List<PaymentTransaction> findByStatusOrderByCreatedAtDesc(PaymentTransactionStatus status);
    List<PaymentTransaction> findAllByOrderByCreatedAtDesc();
}
