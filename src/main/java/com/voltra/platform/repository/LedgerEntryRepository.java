package com.voltra.platform.repository;

import com.voltra.platform.model.LedgerEntry;
import com.voltra.platform.model.PaymentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {
    List<LedgerEntry> findByDriverIdOrderByCreatedAtDesc(Long driverId);
    List<LedgerEntry> findByHostIdOrderByCreatedAtDesc(Long hostId);
    List<LedgerEntry> findAllByOrderByCreatedAtDesc();
    Optional<LedgerEntry> findFirstByBookingIdAndStatusOrderByIdDesc(Long bookingId, PaymentStatus status);
}
