package com.voltra.platform.repository;

import com.voltra.platform.model.ChargerReport;
import com.voltra.platform.model.ReportStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ChargerReportRepository extends JpaRepository<ChargerReport, Long> {
    List<ChargerReport> findAllByOrderByCreatedAtDesc();
    List<ChargerReport> findByStatusOrderByCreatedAtDesc(ReportStatus status);
    List<ChargerReport> findByChargerIdOrderByCreatedAtDesc(Long chargerId);
}
