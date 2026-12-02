package com.voltra.platform.controller;

import com.voltra.platform.dto.AuthDtos.KycSubmissionRequest;
import com.voltra.platform.dto.AuthDtos.UserProfileDto;
import com.voltra.platform.dto.PlatformDtos.*;
import com.voltra.platform.model.User;
import com.voltra.platform.security.RateLimiterService;
import com.voltra.platform.service.AuthService;
import com.voltra.platform.service.VoltraPlatformService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class VoltraController {
    private final VoltraPlatformService service;
    private final AuthService authService;
    private final RateLimiterService rateLimiter;

    public VoltraController(VoltraPlatformService service,
                            AuthService authService,
                            RateLimiterService rateLimiter) {
        this.service = service;
        this.authService = authService;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/chargers")
    public ResponseEntity<List<StationDto>> getChargers(@RequestParam(required = false) String q) {
        return ResponseEntity.ok(service.listApprovedStations(q));
    }

    @GetMapping("/chargers/{id}/slots")
    public ResponseEntity<List<SlotWindowDto>> getChargerSlots(@PathVariable Long id) {
        return ResponseEntity.ok(service.getStationSlotWindows(id));
    }

    @GetMapping("/chargers/{id}/reviews")
    public ResponseEntity<List<ReviewDto>> getChargerReviews(@PathVariable Long id) {
        return ResponseEntity.ok(service.getStationReviews(id));
    }

    @PostMapping("/payments/upi/webhook")
    public ResponseEntity<Map<String, String>> cashfreeUpiWebhook(
            @RequestBody String rawPayload,
            @RequestHeader(value = "x-webhook-timestamp", required = false) String timestamp,
            @RequestHeader(value = "x-webhook-signature", required = false) String signature) {
        service.handleCashfreeWebhook(timestamp, rawPayload, signature);
        return ResponseEntity.ok(Map.of("status", "ok"));
    }

    // IoT / Hardware Charger Controller Endpoints (authenticated via per-charger X-Device-Api-Key)
    @GetMapping("/iot/chargers/{id}/status")
    public ResponseEntity<IotChargerStatusResponse> getIotChargerStatus(
            @RequestHeader(value = "X-Device-Api-Key", required = false) String apiKey,
            @PathVariable Long id) {
        return ResponseEntity.ok(service.iotGetChargerStatus(apiKey, id));
    }

    @PostMapping("/iot/verify-pin")
    public ResponseEntity<BookingDto> iotVerifyPin(
            @RequestHeader(value = "X-Device-Api-Key", required = false) String apiKey,
            @Valid @RequestBody IotVerifyPinRequest req) {
        return ResponseEntity.ok(service.iotVerifyPinAndStartCharge(apiKey, req));
    }

    @PostMapping("/iot/meter")
    public ResponseEntity<BookingDto> submitMeterTelemetry(
            @RequestHeader(value = "X-Device-Api-Key", required = false) String apiKey,
            @Valid @RequestBody MeterTelemetryRequest req) {
        return ResponseEntity.ok(service.recordMeterTelemetry(apiKey, req));
    }

    @PostMapping("/iot/stop")
    public ResponseEntity<BookingDto> iotStopCharging(
            @RequestHeader(value = "X-Device-Api-Key", required = false) String apiKey,
            @Valid @RequestBody IotStopRequest req) {
        return ResponseEntity.ok(service.iotStopSession(apiKey, req));
    }

    // DRIVER Endpoints
    @PreAuthorize("hasRole('DRIVER')")
    @GetMapping("/driver/bookings")
    public ResponseEntity<List<BookingDto>> getMyBookings(@AuthenticationPrincipal User driver) {
        return ResponseEntity.ok(service.getDriverBookings(driver));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @PostMapping("/driver/bookings")
    public ResponseEntity<BookingOrderResponse> createBooking(@AuthenticationPrincipal User driver,
                                                              @Valid @RequestBody BookingCreateRequest req) {
        return ResponseEntity.ok(service.initiateBookingWithPaymentOrder(driver, req));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @GetMapping("/driver/bookings/{id}/payment-order")
    public ResponseEntity<BookingOrderResponse> getBookingPaymentOrder(@AuthenticationPrincipal User driver,
                                                                       @PathVariable Long id) {
        return ResponseEntity.ok(service.getBookingPaymentOrder(driver, id));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @PostMapping({"/driver/payments/verify", "/driver/payments/submit-utr"})
    public ResponseEntity<?> submitUtrClaim(@AuthenticationPrincipal User driver,
                                            @Valid @RequestBody PaymentVerifyRequest req) {
        if (!rateLimiter.allowSensitiveAction("utr:" + driver.getId())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("status", 429, "message", "Too many payment verification attempts. Please wait a minute."));
        }
        return ResponseEntity.ok(service.submitCustomerUtrClaim(driver, req));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @PostMapping("/driver/payments/sync")
    public ResponseEntity<?> syncPayment(@AuthenticationPrincipal User driver,
                                         @Valid @RequestBody PaymentSyncRequest req) {
        if (!rateLimiter.allowSensitiveAction("sync:" + driver.getId())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("status", 429, "message", "Too many payment status checks. Please wait a moment."));
        }
        return ResponseEntity.ok(service.syncPaymentWithGateway(driver, req.bookingId));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @PostMapping("/driver/bookings/{id}/regenerate-pin")
    public ResponseEntity<?> regeneratePin(@AuthenticationPrincipal User driver, @PathVariable Long id) {
        if (!rateLimiter.allowOtpAttempt("regen:" + driver.getId())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("status", 429, "message", "Too many PIN regeneration requests."));
        }
        return ResponseEntity.ok(service.regenerateDriverOtp(driver, id));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @PostMapping("/driver/bookings/{id}/start")
    public ResponseEntity<BookingDto> startChargingDisabledForDriverOnly(@AuthenticationPrincipal User driver,
                                                                        @PathVariable Long id) {
        return ResponseEntity.ok(service.rejectDriverOnlyStart(driver, id));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @PostMapping("/driver/bookings/{id}/complete")
    public ResponseEntity<BookingDto> completeCharging(@AuthenticationPrincipal User driver,
                                                       @PathVariable Long id) {
        return ResponseEntity.ok(service.completeCharge(driver, id));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @PostMapping("/driver/bookings/{id}/cancel")
    public ResponseEntity<BookingDto> cancelBooking(@AuthenticationPrincipal User driver,
                                                    @PathVariable Long id,
                                                    @Valid @RequestBody(required = false) CancelBookingRequest req) {
        return ResponseEntity.ok(service.cancelDriverBooking(driver, id, req != null ? req.reason : null));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @GetMapping("/driver/transactions")
    public ResponseEntity<List<PaymentTransactionDto>> getDriverTransactions(@AuthenticationPrincipal User driver) {
        return ResponseEntity.ok(service.getDriverTransactions(driver));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @PostMapping("/driver/reviews")
    public ResponseEntity<ReviewDto> submitReview(@AuthenticationPrincipal User driver,
                                                  @Valid @RequestBody ReviewCreateRequest req) {
        return ResponseEntity.ok(service.submitReview(driver, req));
    }

    @PreAuthorize("hasRole('DRIVER')")
    @PostMapping("/driver/chargers/{id}/report")
    public ResponseEntity<?> reportCharger(@AuthenticationPrincipal User driver,
                                           @PathVariable Long id,
                                           @Valid @RequestBody ChargerReportRequest req) {
        if (!rateLimiter.allowSensitiveAction("report:" + driver.getId())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("status", 429, "message", "Too many reports submitted recently."));
        }
        return ResponseEntity.ok(service.submitChargerReport(driver, id, req));
    }

    // HOST Endpoints
    @PreAuthorize("hasRole('HOST')")
    @PostMapping("/host/kyc")
    public ResponseEntity<UserProfileDto> submitKyc(@AuthenticationPrincipal User host,
                                                    @Valid @RequestBody KycSubmissionRequest req) {
        return ResponseEntity.ok(service.submitHostKyc(host, req, authService));
    }

    @PreAuthorize("hasRole('HOST')")
    @GetMapping("/host/chargers")
    public ResponseEntity<List<StationDto>> getHostChargers(@AuthenticationPrincipal User host) {
        return ResponseEntity.ok(service.listHostStations(host));
    }

    @PreAuthorize("hasRole('HOST')")
    @PostMapping("/host/chargers")
    public ResponseEntity<StationDto> addHostCharger(@AuthenticationPrincipal User host,
                                                     @Valid @RequestBody StationRequest req) {
        return ResponseEntity.ok(service.createHostStation(host, req));
    }

    @PreAuthorize("hasRole('HOST')")
    @PutMapping("/host/chargers/{id}")
    public ResponseEntity<StationDto> updateHostCharger(@AuthenticationPrincipal User host,
                                                        @PathVariable Long id,
                                                        @Valid @RequestBody StationRequest req) {
        return ResponseEntity.ok(service.updateHostStation(host, id, req));
    }

    @PreAuthorize("hasRole('HOST')")
    @PatchMapping("/host/chargers/{id}/toggle")
    public ResponseEntity<StationDto> toggleHostCharger(@AuthenticationPrincipal User host,
                                                        @PathVariable Long id) {
        return ResponseEntity.ok(service.toggleStationStatus(host, id));
    }

    @PreAuthorize("hasRole('HOST')")
    @PostMapping("/host/chargers/{id}/device-key")
    public ResponseEntity<DeviceKeyIssuedResponse> issueChargerDeviceKey(@AuthenticationPrincipal User host,
                                                                         @PathVariable Long id) {
        return ResponseEntity.ok(service.issueStationDeviceKey(host, id));
    }

    @PreAuthorize("hasRole('HOST')")
    @GetMapping("/host/bookings")
    public ResponseEntity<List<BookingDto>> getHostBookings(@AuthenticationPrincipal User host) {
        return ResponseEntity.ok(service.getHostBookings(host));
    }

    @PreAuthorize("hasRole('HOST')")
    @PostMapping("/host/bookings/{id}/approve")
    public ResponseEntity<BookingDto> approveBooking(@AuthenticationPrincipal User host,
                                                     @PathVariable Long id) {
        return ResponseEntity.ok(service.decideBooking(host, id, true));
    }

    @PreAuthorize("hasRole('HOST')")
    @PostMapping("/host/bookings/{id}/reject")
    public ResponseEntity<BookingDto> rejectBooking(@AuthenticationPrincipal User host,
                                                    @PathVariable Long id) {
        return ResponseEntity.ok(service.decideBooking(host, id, false));
    }

    @PreAuthorize("hasRole('HOST')")
    @PostMapping("/host/bookings/{id}/cancel")
    public ResponseEntity<BookingDto> hostCancelBooking(@AuthenticationPrincipal User host,
                                                        @PathVariable Long id,
                                                        @Valid @RequestBody(required = false) CancelBookingRequest req) {
        return ResponseEntity.ok(service.hostCancelBooking(host, id, req != null ? req.reason : null));
    }

    @PreAuthorize("hasRole('HOST')")
    @PostMapping("/host/bookings/{id}/verify-pin")
    public ResponseEntity<?> hostVerifyPin(@AuthenticationPrincipal User host,
                                           @PathVariable Long id,
                                           @Valid @RequestBody OtpVerifyRequest req) {
        if (!rateLimiter.allowOtpAttempt("hostpin:" + id)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("status", 429, "message", "Too many PIN verification attempts."));
        }
        return ResponseEntity.ok(service.hostVerifyPinAndStartCharge(host, id, req.otp));
    }

    @PreAuthorize("hasRole('HOST')")
    @PostMapping("/host/bookings/{id}/complete")
    public ResponseEntity<BookingDto> hostCompleteBooking(@AuthenticationPrincipal User host,
                                                          @PathVariable Long id) {
        return ResponseEntity.ok(service.hostCompleteCharge(host, id));
    }

    @PreAuthorize("hasRole('HOST')")
    @GetMapping("/host/earnings")
    public ResponseEntity<HostEarningsSummaryDto> getHostEarnings(@AuthenticationPrincipal User host) {
        return ResponseEntity.ok(service.getHostEarningsSummary(host));
    }

    @PreAuthorize("hasRole('HOST')")
    @PostMapping("/host/payouts")
    public ResponseEntity<HostPayoutDto> requestPayout(@AuthenticationPrincipal User host,
                                                        @Valid @RequestBody PayoutRequestDto req) {
        return ResponseEntity.ok(service.requestHostPayout(host, req));
    }

    // ADMIN Endpoints
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/users")
    public ResponseEntity<List<UserProfileDto>> adminUsers() {
        return ResponseEntity.ok(service.adminListUsers(authService));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/users/{id}/kyc/approve")
    public ResponseEntity<UserProfileDto> adminApproveKyc(@PathVariable Long id,
                                                          @RequestBody(required = false) Map<String, String> body) {
        return ResponseEntity.ok(service.adminDecideKyc(id, true, body != null ? body.get("notes") : null, authService));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/users/{id}/kyc/reject")
    public ResponseEntity<UserProfileDto> adminRejectKyc(@PathVariable Long id,
                                                         @RequestBody(required = false) Map<String, String> body) {
        return ResponseEntity.ok(service.adminDecideKyc(id, false, body != null ? body.get("notes") : null, authService));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/users/{id}/suspend")
    public ResponseEntity<UserProfileDto> adminSuspendUser(@AuthenticationPrincipal User admin, @PathVariable Long id) {
        return ResponseEntity.ok(service.adminSetUserSuspended(admin, id, true, authService));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/users/{id}/unsuspend")
    public ResponseEntity<UserProfileDto> adminUnsuspendUser(@AuthenticationPrincipal User admin, @PathVariable Long id) {
        return ResponseEntity.ok(service.adminSetUserSuspended(admin, id, false, authService));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/chargers")
    public ResponseEntity<List<StationDto>> adminStations() {
        return ResponseEntity.ok(service.adminListAllStations());
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/chargers/{id}/approve")
    public ResponseEntity<StationDto> adminApproveStation(@PathVariable Long id) {
        return ResponseEntity.ok(service.adminDecideStation(id, true));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/chargers/{id}/reject")
    public ResponseEntity<StationDto> adminRejectStation(@PathVariable Long id) {
        return ResponseEntity.ok(service.adminDecideStation(id, false));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/chargers/{id}/suspend")
    public ResponseEntity<StationDto> adminSuspendStation(@PathVariable Long id) {
        return ResponseEntity.ok(service.adminSetStationSuspended(id, true));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/chargers/{id}/unsuspend")
    public ResponseEntity<StationDto> adminUnsuspendStation(@PathVariable Long id) {
        return ResponseEntity.ok(service.adminSetStationSuspended(id, false));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/bookings")
    public ResponseEntity<List<BookingDto>> adminBookings() {
        return ResponseEntity.ok(service.adminListAllBookings());
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/payments")
    public ResponseEntity<List<PaymentTransactionDto>> adminPayments(@RequestParam(required = false) String status) {
        return ResponseEntity.ok(service.adminListPayments(status));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/admin/payments/{id}/confirm")
    public ResponseEntity<PaymentTransactionDto> adminConfirmPayment(@AuthenticationPrincipal User admin,
                                                                     @PathVariable Long id,
                                                                     @Valid @RequestBody(required = false) AdminPaymentDecisionRequest req) {
        return ResponseEntity.ok(service.adminConfirmPayment(admin, id, req));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/admin/payments/{id}/reject")
    public ResponseEntity<PaymentTransactionDto> adminRejectPayment(@AuthenticationPrincipal User admin,
                                                                    @PathVariable Long id,
                                                                    @Valid @RequestBody(required = false) AdminPaymentDecisionRequest req) {
        return ResponseEntity.ok(service.adminRejectPayment(admin, id, req));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/admin/bookings/{id}/settle-refund")
    public ResponseEntity<BookingDto> adminSettleRefund(@AuthenticationPrincipal User admin,
                                                        @PathVariable Long id,
                                                        @Valid @RequestBody AdminPaymentDecisionRequest req) {
        return ResponseEntity.ok(service.adminSettleRefund(admin, id, req));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/payouts")
    public ResponseEntity<List<HostPayoutDto>> adminPayouts(@RequestParam(required = false) String status) {
        return ResponseEntity.ok(service.adminListPayouts(status));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/payouts/{id}/settle")
    public ResponseEntity<HostPayoutDto> adminSettlePayout(@AuthenticationPrincipal User admin,
                                                           @PathVariable Long id,
                                                           @Valid @RequestBody AdminPayoutDecisionRequest req) {
        return ResponseEntity.ok(service.adminSettlePayout(admin, id, req));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/payouts/{id}/reject")
    public ResponseEntity<HostPayoutDto> adminRejectPayout(@AuthenticationPrincipal User admin,
                                                           @PathVariable Long id,
                                                           @Valid @RequestBody(required = false) AdminPayoutDecisionRequest req) {
        return ResponseEntity.ok(service.adminRejectPayout(admin, id, req));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/reports")
    public ResponseEntity<List<ChargerReportDto>> adminReports(@RequestParam(required = false) String status) {
        return ResponseEntity.ok(service.adminListReports(status));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/admin/reports/{id}")
    public ResponseEntity<ChargerReportDto> adminResolveReport(@PathVariable Long id,
                                                               @Valid @RequestBody AdminReportDecisionRequest req) {
        return ResponseEntity.ok(service.adminResolveReport(id, req));
    }
}
