package com.voltra.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voltra.platform.dto.AuthDtos.KycSubmissionRequest;
import com.voltra.platform.dto.AuthDtos.UserProfileDto;
import com.voltra.platform.dto.PlatformDtos.*;
import com.voltra.platform.model.*;
import com.voltra.platform.repository.*;
import com.voltra.platform.security.InputSanitizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class VoltraPlatformService {
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final List<BookingStatus> BLOCKING_STATUSES = List.of(
            BookingStatus.PENDING_PAYMENT,
            BookingStatus.PENDING_APPROVAL,
            BookingStatus.CONFIRMED,
            BookingStatus.CHARGING
    );

    private final ChargerStationRepository stationRepo;
    private final BookingRepository bookingRepo;
    private final LedgerEntryRepository ledgerRepo;
    private final HostPayoutRepository payoutRepo;
    private final PaymentTransactionRepository paymentTxRepo;
    private final ChargerReportRepository reportRepo;
    private final ReviewRepository reviewRepo;
    private final UserRepository userRepo;
    private final PasswordEncoder passwordEncoder;
    private final InputSanitizer sanitizer;
    private final UpiPaymentGateway cashfreeGateway;
    private final ObjectMapper objectMapper;
    private final Environment environment;
    private final BigDecimal commissionRate;
    private final String deviceApiKey;
    private final String merchantUpiVpa;
    private final String merchantPayeeName;
    private final SecureRandom secureRandom = new SecureRandom();

    public VoltraPlatformService(ChargerStationRepository stationRepo,
                                 BookingRepository bookingRepo,
                                 LedgerEntryRepository ledgerRepo,
                                 HostPayoutRepository payoutRepo,
                                 PaymentTransactionRepository paymentTxRepo,
                                 ChargerReportRepository reportRepo,
                                 ReviewRepository reviewRepo,
                                 UserRepository userRepo,
                                 PasswordEncoder passwordEncoder,
                                 InputSanitizer sanitizer,
                                 UpiPaymentGateway cashfreeGateway,
                                 ObjectMapper objectMapper,
                                 Environment environment,
                                 @Value("${voltra.platform.commission-rate:0.12}") BigDecimal commissionRate,
                                 @Value("${voltra.device.api-key:}") String deviceApiKey,
                                 @Value("${voltra.upi.vpa:voltra.evgrid@okicici}") String merchantUpiVpa,
                                 @Value("${voltra.upi.payee-name:VOLTRA EV Grid}") String merchantPayeeName) {
        this.stationRepo = stationRepo;
        this.bookingRepo = bookingRepo;
        this.ledgerRepo = ledgerRepo;
        this.payoutRepo = payoutRepo;
        this.paymentTxRepo = paymentTxRepo;
        this.reportRepo = reportRepo;
        this.reviewRepo = reviewRepo;
        this.userRepo = userRepo;
        this.passwordEncoder = passwordEncoder;
        this.sanitizer = sanitizer;
        this.cashfreeGateway = cashfreeGateway;
        this.objectMapper = objectMapper;
        this.environment = environment;
        this.commissionRate = commissionRate;
        this.deviceApiKey = deviceApiKey;
        this.merchantUpiVpa = merchantUpiVpa;
        this.merchantPayeeName = merchantPayeeName;
    }

    public LocalDateTime nowIst() {
        return LocalDateTime.now(IST);
    }

    private boolean isDevOrTest() {
        return environment.acceptsProfiles(Profiles.of("dev", "test"));
    }

    public boolean isDemoMode() {
        return environment.acceptsProfiles(Profiles.of("dev"));
    }

    @Transactional(readOnly = true)
    public List<StationDto> listApprovedStations(String query) {
        List<ChargerStation> stations = (query == null || query.isBlank())
                ? stationRepo.findByApprovalStatusOrderByIdDesc(StationApprovalStatus.APPROVED)
                : stationRepo.searchApprovedStations(query.trim(), StationApprovalStatus.APPROVED);
        return stations.stream()
                .filter(s -> !Boolean.TRUE.equals(s.getSuspended()))
                .map(s -> toStationDto(s, false))
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<SlotWindowDto> getStationSlotWindows(Long stationId) {
        ChargerStation s = stationRepo.findById(stationId)
                .orElseThrow(() -> new IllegalArgumentException("Charger station not found."));
        LocalDateTime now = nowIst();
        return bookingRepo.findByChargerIdAndStatusInAndEndTimeAfterOrderByStartTimeAsc(
                        s.getId(), BLOCKING_STATUSES, now)
                .stream()
                .map(b -> {
                    SlotWindowDto dto = new SlotWindowDto();
                    dto.startTime = b.getStartTime();
                    dto.endTime = b.getEndTime();
                    dto.statusLabel = b.getStatus() == BookingStatus.PENDING_PAYMENT
                            ? "Reserved (payment pending)"
                            : "Booked";
                    return dto;
                })
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<StationDto> listHostStations(User host) {
        return stationRepo.findByHostIdOrderByIdDesc(host.getId())
                .stream().map(s -> toStationDto(s, true)).collect(Collectors.toList());
    }

    @Transactional
    public StationDto createHostStation(User host, StationRequest req) {
        if (Boolean.TRUE.equals(host.getSuspended())) {
            throw new AccessDeniedException("Suspended accounts cannot register chargers.");
        }
        ChargerStation s = new ChargerStation();
        s.setHost(host);
        s.setHostName(host.getFullName());
        s.setHostPhone(sanitizer.clean(req.hostPhone != null ? req.hostPhone : host.getPhone()));
        s.setName(sanitizer.clean(req.name));
        s.setAddress(sanitizer.clean(req.address));
        s.setCity(sanitizer.clean(req.city));
        s.setLatitude(req.latitude);
        s.setLongitude(req.longitude);
        s.setCategory(req.category != null ? req.category : StationCategory.P2P_HOME);
        s.setConnectorType(sanitizer.clean(req.connectorType));
        s.setPowerKw(req.powerKw);
        s.setPricePerHour(req.pricePerHour.setScale(2, RoundingMode.HALF_UP));
        s.setPricePerKwh((req.pricePerKwh != null ? req.pricePerKwh : BigDecimal.valueOf(18.00)).setScale(2, RoundingMode.HALF_UP));
        s.setTotalBays(req.totalBays != null ? req.totalBays : 1);
        s.setOnline(req.online != null ? req.online : true);
        s.setRelayActive(false);
        s.setApprovalStatus(StationApprovalStatus.PENDING_VERIFICATION);
        s.setOwnershipProofType(sanitizer.clean(req.ownershipProofType));
        s.setOwnershipDocRef(sanitizer.clean(req.ownershipDocRef));
        s.setOwnershipVerified(false);
        s.setPhotoUrl(sanitizePhotoUrl(req.photoUrl, s.getCategory()));
        s.setSuspended(false);
        s.setAverageRating(5.0);
        s.setReviewCount(0);
        s.setBookedSlotsPreview("Available Now");
        return toStationDto(stationRepo.save(s), true);
    }

    @Transactional
    public StationDto updateHostStation(User host, Long stationId, StationRequest req) {
        ChargerStation s = stationRepo.findByIdWithLock(stationId)
                .orElseThrow(() -> new IllegalArgumentException("Charger station not found."));
        verifyHostOwnership(host, s);

        int nextBays = req.totalBays != null ? req.totalBays : s.getTotalBays();
        if (nextBays < s.getTotalBays()) {
            long peakFuture = computePeakConcurrentBookings(s.getId());
            if (nextBays < peakFuture) {
                throw new IllegalStateException("Cannot reduce bays to " + nextBays + " because " + peakFuture + " overlapping future bookings already exist.");
            }
        }

        String cleanName = sanitizer.clean(req.name);
        String cleanAddr = sanitizer.clean(req.address);
        String cleanCity = sanitizer.clean(req.city);
        String cleanConn = sanitizer.clean(req.connectorType);
        StationCategory nextCat = req.category != null ? req.category : s.getCategory();
        BigDecimal nextHr = req.pricePerHour.setScale(2, RoundingMode.HALF_UP);
        BigDecimal nextKwh = req.pricePerKwh != null ? req.pricePerKwh.setScale(2, RoundingMode.HALF_UP) : s.getPricePerKwh();
        String nextProofType = req.ownershipProofType != null ? sanitizer.clean(req.ownershipProofType) : s.getOwnershipProofType();
        String nextDocRef = req.ownershipDocRef != null ? sanitizer.clean(req.ownershipDocRef) : s.getOwnershipDocRef();

        boolean criticalChanged = !Objects.equals(s.getAddress(), cleanAddr)
                || !Objects.equals(s.getCity(), cleanCity)
                || Double.compare(s.getLatitude(), req.latitude) != 0
                || Double.compare(s.getLongitude(), req.longitude) != 0
                || !Objects.equals(s.getConnectorType(), cleanConn)
                || Double.compare(s.getPowerKw(), req.powerKw) != 0
                || s.getPricePerHour().compareTo(nextHr) != 0
                || s.getPricePerKwh().compareTo(nextKwh) != 0
                || s.getCategory() != nextCat
                || !Objects.equals(s.getOwnershipProofType(), nextProofType)
                || !Objects.equals(s.getOwnershipDocRef(), nextDocRef);

        s.setName(cleanName);
        if (req.hostPhone != null) s.setHostPhone(sanitizer.clean(req.hostPhone));
        s.setAddress(cleanAddr);
        s.setCity(cleanCity);
        s.setLatitude(req.latitude);
        s.setLongitude(req.longitude);
        s.setCategory(nextCat);
        s.setConnectorType(cleanConn);
        s.setPowerKw(req.powerKw);
        s.setPricePerHour(nextHr);
        s.setPricePerKwh(nextKwh);
        s.setTotalBays(nextBays);
        if (req.online != null) s.setOnline(req.online);
        if (req.photoUrl != null) s.setPhotoUrl(sanitizePhotoUrl(req.photoUrl, nextCat));
        s.setOwnershipProofType(nextProofType);
        s.setOwnershipDocRef(nextDocRef);

        if (criticalChanged && s.getApprovalStatus() == StationApprovalStatus.APPROVED) {
            s.setApprovalStatus(StationApprovalStatus.PENDING_VERIFICATION);
            s.setOwnershipVerified(false);
            s.setRelayActive(false);
        }

        return toStationDto(stationRepo.save(s), true);
    }

    @Transactional
    public StationDto toggleStationStatus(User host, Long stationId) {
        ChargerStation s = stationRepo.findById(stationId)
                .orElseThrow(() -> new IllegalArgumentException("Charger station not found."));
        verifyHostOwnership(host, s);
        if (Boolean.TRUE.equals(s.getSuspended())) {
            throw new IllegalStateException("This charger has been suspended by an administrator.");
        }

        boolean nextState = !Boolean.TRUE.equals(s.getOnline());
        s.setOnline(nextState);
        if (!nextState) s.setRelayActive(false);
        return toStationDto(stationRepo.save(s), true);
    }

    @Transactional
    public DeviceKeyIssuedResponse issueStationDeviceKey(User host, Long stationId) {
        ChargerStation s = stationRepo.findById(stationId)
                .orElseThrow(() -> new IllegalArgumentException("Charger station not found."));
        verifyHostOwnership(host, s);
        byte[] raw = new byte[24];
        secureRandom.nextBytes(raw);
        String apiKey = "vlt_dev_" + HexFormat.of().formatHex(raw);
        s.setDeviceApiKeyHash(sha256Hex(apiKey));
        stationRepo.save(s);

        DeviceKeyIssuedResponse out = new DeviceKeyIssuedResponse();
        out.chargerId = s.getId();
        out.deviceApiKey = apiKey;
        out.notice = "Store this charger device key securely in your ESP32/OCPP unit. It will not be shown again.";
        return out;
    }

    @Transactional
    public BookingOrderResponse initiateBookingWithPaymentOrder(User driver, BookingCreateRequest req) {
        if (Boolean.TRUE.equals(driver.getSuspended())) {
            throw new AccessDeniedException("Your account is suspended.");
        }
        if (!cashfreeGateway.isConfigured() && !isDevOrTest()) {
            throw new IllegalStateException("Real UPI payments are disabled until Cashfree gateway credentials are configured.");
        }

        ChargerStation charger = stationRepo.findByIdWithLock(req.chargerId)
                .orElseThrow(() -> new IllegalArgumentException("Selected charger not found."));

        if (Boolean.TRUE.equals(charger.getSuspended())) {
            throw new IllegalStateException("This charger is temporarily suspended pending safety review.");
        }
        if (charger.getApprovalStatus() != StationApprovalStatus.APPROVED) {
            throw new IllegalStateException("This station is pending admin approval.");
        }
        if (!Boolean.TRUE.equals(charger.getOnline())) {
            throw new IllegalStateException("This station is currently offline.");
        }

        LocalDateTime now = nowIst();
        if (req.startTime.isBefore(now.minusMinutes(2))) {
            throw new IllegalArgumentException("Booking start time cannot be in the past.");
        }
        if (!req.endTime.isAfter(req.startTime)) {
            throw new IllegalArgumentException("End time must be after start time.");
        }

        long minutes = Duration.between(req.startTime, req.endTime).toMinutes();
        if (minutes < 30 || minutes > 720) {
            throw new IllegalArgumentException("Booking duration must be between 30 minutes and 12 hours.");
        }

        boolean driverAlreadyPending = bookingRepo.findByDriverIdOrderByStartTimeDesc(driver.getId()).stream()
                .anyMatch(existing -> existing.getCharger().getId().equals(charger.getId())
                        && existing.getStatus() == BookingStatus.PENDING_PAYMENT
                        && existing.getStartTime().isBefore(req.endTime)
                        && existing.getEndTime().isAfter(req.startTime));
        if (driverAlreadyPending) {
            throw new IllegalStateException("You already have an unpaid reservation overlapping this slot. Complete or cancel it first.");
        }

        long overlaps = bookingRepo.countOverlappingBookings(
                charger.getId(), req.startTime, req.endTime, BLOCKING_STATUSES
        );
        if (overlaps >= charger.getTotalBays()) {
            throw new IllegalStateException(buildConflictSuggestionMessage(charger.getId(), req.startTime, minutes));
        }

        double hours = Math.round((minutes / 60.0) * 100.0) / 100.0;
        double estKwh = Math.round((hours * charger.getPowerKw()) * 10.0) / 10.0;

        BigDecimal grossAmount = charger.getPricePerHour()
                .multiply(BigDecimal.valueOf(hours))
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal platformFee = grossAmount.multiply(commissionRate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal hostNet = grossAmount.subtract(platformFee).setScale(2, RoundingMode.HALF_UP);

        String merchantOrderId = "VLTUPI" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();

        Booking b = new Booking();
        b.setCharger(charger);
        b.setDriver(driver);
        b.setStartTime(req.startTime);
        b.setEndTime(req.endTime);
        b.setDurationHours(hours);
        b.setEstimatedKwh(estKwh);
        b.setGrossAmount(grossAmount);
        b.setPlatformCommission(platformFee);
        b.setHostNetAmount(hostNet);
        b.setStatus(BookingStatus.PENDING_PAYMENT);
        b.setPaymentStatus(PaymentStatus.AWAITING_PAYMENT);
        b.setRefundStatus(RefundStatus.NONE);
        b.setRazorpayOrderId(merchantOrderId);
        b.setReviewed(false);
        Booking saved = bookingRepo.save(b);

        String pspOrderId = null;
        String paymentSessionId = null;
        String pspProvider;
        String upiUri;

        if (cashfreeGateway.isConfigured()) {
            UpiPaymentGateway.GatewayOrderResult gw = cashfreeGateway.createUpiOrder(merchantOrderId, grossAmount, driver);
            pspOrderId = gw.pspOrderId();
            paymentSessionId = gw.paymentSessionId();
            pspProvider = cashfreeGateway.isSandbox() ? "CASHFREE_SANDBOX" : "CASHFREE_PROD";
            upiUri = (gw.upiIntentUri() != null && !gw.upiIntentUri().isBlank())
                    ? gw.upiIntentUri()
                    : buildPlatformUpiUri(saved.getId(), merchantOrderId, grossAmount);
        } else {
            pspProvider = "PLATFORM_UPI_RECONCILE";
            upiUri = buildPlatformUpiUri(saved.getId(), merchantOrderId, grossAmount);
        }

        PaymentTransaction tx = new PaymentTransaction();
        tx.setBooking(saved);
        tx.setDriverId(driver.getId());
        tx.setHostId(charger.getHost().getId());
        tx.setMerchantOrderId(merchantOrderId);
        tx.setPspOrderId(pspOrderId);
        tx.setPspPaymentSessionId(paymentSessionId);
        tx.setExpectedPayeeVpa(merchantUpiVpa);
        tx.setAmount(grossAmount);
        tx.setCurrency("INR");
        tx.setStatus(PaymentTransactionStatus.CREATED);
        tx.setPspProvider(pspProvider);
        tx.setUpiIntentUri(upiUri);
        tx.setCreatedAt(now);
        tx.setUpdatedAt(now);
        paymentTxRepo.save(tx);

        return buildOrderResponse(saved, tx);
    }

    @Transactional(readOnly = true)
    public BookingOrderResponse getBookingPaymentOrder(User driver, Long bookingId) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyDriverOwnership(driver, b);
        if (b.getPaymentStatus() == PaymentStatus.PAID) {
            throw new IllegalStateException("This booking has already been paid.");
        }
        if (b.getStatus() == BookingStatus.EXPIRED || b.getStatus() == BookingStatus.CANCELLED) {
            throw new IllegalStateException("This booking has expired or was cancelled.");
        }
        PaymentTransaction tx = paymentTxRepo.findByBookingId(b.getId())
                .orElseThrow(() -> new IllegalStateException("Payment session not found for this booking."));
        return buildOrderResponse(b, tx);
    }

    @Transactional
    public OtpIssuedResponse submitCustomerUtrClaim(User driver, PaymentVerifyRequest req) {
        Booking b = bookingRepo.findById(req.bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyDriverOwnership(driver, b);

        if (b.getPaymentStatus() == PaymentStatus.PAID) {
            throw new IllegalStateException("Payment for this booking is already verified.");
        }
        if (b.getStatus() == BookingStatus.EXPIRED || b.getStatus() == BookingStatus.CANCELLED) {
            throw new IllegalStateException("This booking slot lock has expired. Please book a fresh slot.");
        }

        PaymentTransaction tx = paymentTxRepo.findByBookingId(b.getId())
                .orElseThrow(() -> new IllegalStateException("Payment transaction record not found."));

        if (req.upiTxnRef != null && !req.upiTxnRef.isBlank() && !req.upiTxnRef.equals(tx.getMerchantOrderId())) {
            throw new IllegalArgumentException("UPI Transaction Reference mismatch.");
        }

        String utr = req.upiUtr != null ? req.upiUtr.trim().toUpperCase() : null;
        if (utr == null || !utr.matches("^[A-Z0-9]{12,35}$")) {
            throw new IllegalArgumentException("Please enter a valid 12-35 character UPI UTR / Reference number.");
        }

        if (paymentTxRepo.existsByBankReferenceUtr(utr)
                || paymentTxRepo.existsByClaimedUtrAndBookingIdNot(utr, b.getId())) {
            throw new IllegalStateException("This UTR / transaction reference is already associated with another booking.");
        }

        tx.setClaimedUtr(utr);
        tx.setStatus(PaymentTransactionStatus.VERIFICATION_PENDING);
        tx.setUpdatedAt(nowIst());
        paymentTxRepo.save(tx);

        b.setPaymentStatus(PaymentStatus.VERIFICATION_PENDING);
        bookingRepo.save(b);

        if (cashfreeGateway.isConfigured()) {
            return syncPaymentWithGatewayInternal(b, tx);
        }

        OtpIssuedResponse out = new OtpIssuedResponse();
        out.bookingId = b.getId();
        out.oneTimePin = null;
        out.verificationStatus = "VERIFICATION_PENDING";
        out.notice = "UTR reference recorded for independent verification. Your charging PIN will be issued once confirmed by our payment server or admin.";
        return out;
    }

    @Transactional
    public OtpIssuedResponse syncPaymentWithGateway(User driver, Long bookingId) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyDriverOwnership(driver, b);

        if (b.getPaymentStatus() == PaymentStatus.PAID) {
            if (b.getStatus() == BookingStatus.CONFIRMED) {
                return regenerateDriverOtp(driver, bookingId);
            }
            OtpIssuedResponse already = new OtpIssuedResponse();
            already.bookingId = b.getId();
            already.verificationStatus = "SUCCESS";
            already.notice = b.getStatus() == BookingStatus.PENDING_APPROVAL
                    ? "Payment is verified and awaiting host approval."
                    : "Payment is already verified.";
            return already;
        }
        if (b.getStatus() == BookingStatus.EXPIRED || b.getStatus() == BookingStatus.CANCELLED) {
            throw new IllegalStateException("This booking slot lock has expired.");
        }

        PaymentTransaction tx = paymentTxRepo.findByBookingId(b.getId())
                .orElseThrow(() -> new IllegalStateException("Payment transaction record not found."));

        if (!cashfreeGateway.isConfigured()) {
            OtpIssuedResponse pending = new OtpIssuedResponse();
            pending.bookingId = b.getId();
            pending.verificationStatus = tx.getStatus().name();
            pending.notice = "Awaiting independent verification against VOLTRA's UPI statement.";
            return pending;
        }
        return syncPaymentWithGatewayInternal(b, tx);
    }

    private OtpIssuedResponse syncPaymentWithGatewayInternal(Booking b, PaymentTransaction tx) {
        List<UpiPaymentGateway.GatewayPaymentResult> attempts = cashfreeGateway.fetchOrderPayments(tx.getMerchantOrderId());

        for (UpiPaymentGateway.GatewayPaymentResult p : attempts) {
            if ("SUCCESS".equalsIgnoreCase(p.status())) {
                validateGatewayPaymentValues(tx, p.amount(), p.currency(), p.bankReferenceUtr(), p.pspPaymentId());
                return finalizeVerifiedPayment(b, tx, p.pspPaymentId(), p.bankReferenceUtr(), "CASHFREE_STATUS_API");
            }
        }

        boolean anyPending = attempts.stream().anyMatch(p -> "PENDING".equalsIgnoreCase(p.status()));
        if (!attempts.isEmpty() && !anyPending) {
            UpiPaymentGateway.GatewayPaymentResult latest = attempts.get(0);
            tx.setStatus(PaymentTransactionStatus.FAILED);
            tx.setFailureReason(latest.errorMessage() != null ? latest.errorMessage() : "Payment failed at UPI gateway.");
            tx.setUpdatedAt(nowIst());
            paymentTxRepo.save(tx);
            b.setPaymentStatus(PaymentStatus.FAILED);
            bookingRepo.save(b);

            OtpIssuedResponse failed = new OtpIssuedResponse();
            failed.bookingId = b.getId();
            failed.verificationStatus = "FAILED";
            failed.notice = tx.getFailureReason();
            return failed;
        }

        if (tx.getStatus() == PaymentTransactionStatus.CREATED) {
            tx.setStatus(PaymentTransactionStatus.PENDING);
            tx.setUpdatedAt(nowIst());
            paymentTxRepo.save(tx);
        }

        OtpIssuedResponse waiting = new OtpIssuedResponse();
        waiting.bookingId = b.getId();
        waiting.verificationStatus = tx.getStatus().name();
        waiting.notice = "Payment not yet confirmed by UPI gateway. Complete payment in your UPI app and check again.";
        return waiting;
    }

    @Transactional
    public void handleCashfreeWebhook(String timestampHeader, String rawPayload, String signatureHeader) {
        if (!cashfreeGateway.isConfigured()) {
            throw new AccessDeniedException("Cashfree webhook processing is disabled until gateway credentials are configured.");
        }
        if (!cashfreeGateway.verifyWebhookSignature(timestampHeader, rawPayload, signatureHeader)) {
            throw new AccessDeniedException("Invalid Cashfree webhook signature.");
        }
        try {
            JsonNode root = objectMapper.readTree(rawPayload);
            String eventType = root.path("type").asText("");
            JsonNode data = root.path("data");
            String merchantOrderId = data.path("order").path("order_id").asText("");
            if (merchantOrderId.isBlank()) return;

            PaymentTransaction tx = paymentTxRepo.findByMerchantOrderId(merchantOrderId).orElse(null);
            if (tx == null) return;
            Booking b = tx.getBooking();

            if ("PAYMENT_SUCCESS_WEBHOOK".equalsIgnoreCase(eventType)) {
                if (tx.getStatus() == PaymentTransactionStatus.PAID) return;
                JsonNode pay = data.path("payment");
                BigDecimal amt = pay.hasNonNull("payment_amount") ? pay.get("payment_amount").decimalValue() : BigDecimal.ZERO;
                String currency = pay.path("payment_currency").asText("INR");
                String pspPaymentId = pay.path("cf_payment_id").asText(null);
                String bankRef = pay.path("bank_reference").asText(null);
                validateGatewayPaymentValues(tx, amt, currency, bankRef, pspPaymentId);
                finalizeVerifiedPayment(b, tx, pspPaymentId, bankRef, "CASHFREE_WEBHOOK");
            } else if ("PAYMENT_FAILED_WEBHOOK".equalsIgnoreCase(eventType)
                    || "PAYMENT_USER_DROPPED_WEBHOOK".equalsIgnoreCase(eventType)) {
                if (tx.getStatus() != PaymentTransactionStatus.PAID && tx.getStatus() != PaymentTransactionStatus.REFUNDED) {
                    String err = data.path("payment").path("payment_message").asText("UPI payment failed or dropped.");
                    tx.setStatus(PaymentTransactionStatus.FAILED);
                    tx.setFailureReason(err);
                    tx.setUpdatedAt(nowIst());
                    paymentTxRepo.save(tx);
                    b.setPaymentStatus(PaymentStatus.FAILED);
                    bookingRepo.save(b);
                }
            } else if ("REFUND_STATUS_WEBHOOK".equalsIgnoreCase(eventType)) {
                JsonNode ref = data.path("refund");
                String refStatus = ref.path("refund_status").asText("");
                String refundRef = ref.path("refund_arn").asText(ref.path("cf_refund_id").asText(""));
                if ("SUCCESS".equalsIgnoreCase(refStatus)) {
                    markRefundSettledInternal(b, tx, refundRef, "Cashfree refund settled (ARN/ID: " + refundRef + ")");
                } else if ("CANCELLED".equalsIgnoreCase(refStatus) || "ONHOLD".equalsIgnoreCase(refStatus)) {
                    b.setRefundStatus(RefundStatus.FAILED);
                    bookingRepo.save(b);
                }
            }
        } catch (IllegalArgumentException | IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed webhook payload.");
        }
    }

    private void validateGatewayPaymentValues(PaymentTransaction tx,
                                              BigDecimal paidAmount,
                                              String currency,
                                              String bankRefUtr,
                                              String pspPaymentId) {
        if (!"INR".equalsIgnoreCase(currency)) {
            throw new IllegalStateException("Currency mismatch on UPI payment.");
        }
        if (paidAmount == null || paidAmount.setScale(2, RoundingMode.HALF_UP).compareTo(tx.getAmount()) != 0) {
            throw new IllegalStateException("Paid amount does not match booking total.");
        }
        if (bankRefUtr == null || bankRefUtr.isBlank()) {
            throw new IllegalStateException("Missing bank reference UTR from payment gateway.");
        }
        String normalizedUtr = bankRefUtr.trim().toUpperCase();
        paymentTxRepo.findByBankReferenceUtr(normalizedUtr).ifPresent(existing -> {
            if (!existing.getId().equals(tx.getId())) {
                throw new IllegalStateException("Duplicate UTR detected: already settled on another booking.");
            }
        });
        if (pspPaymentId != null && !pspPaymentId.isBlank() && paymentTxRepo.existsByPspPaymentId(pspPaymentId)) {
            PaymentTransaction existing = paymentTxRepo.findByBookingId(tx.getBooking().getId()).orElse(null);
            if (existing == null || !pspPaymentId.equals(existing.getPspPaymentId())) {
                throw new IllegalStateException("Duplicate gateway payment ID detected.");
            }
        }
    }

    private OtpIssuedResponse finalizeVerifiedPayment(Booking b,
                                                      PaymentTransaction tx,
                                                      String pspPaymentId,
                                                      String bankReferenceUtr,
                                                      String source) {
        if (b.getStatus() == BookingStatus.CANCELLED || b.getStatus() == BookingStatus.EXPIRED) {
            throw new IllegalStateException("Booking slot is no longer active; refund required.");
        }
        ChargerStation charger = b.getCharger();
        if (Boolean.TRUE.equals(charger.getSuspended())
                || charger.getApprovalStatus() != StationApprovalStatus.APPROVED
                || !Boolean.TRUE.equals(charger.getOnline())) {
            throw new IllegalStateException("Station is no longer online, approved, or active.");
        }

        LocalDateTime now = nowIst();
        String normalizedUtr = bankReferenceUtr != null ? bankReferenceUtr.trim().toUpperCase() : null;

        tx.setStatus(PaymentTransactionStatus.PAID);
        tx.setPspPaymentId(pspPaymentId);
        tx.setBankReferenceUtr(normalizedUtr);
        tx.setVerificationSource(source);
        tx.setFailureReason(null);
        tx.setVerifiedAt(now);
        tx.setUpdatedAt(now);
        paymentTxRepo.save(tx);

        b.setPaymentStatus(PaymentStatus.PAID);
        b.setRazorpayPaymentId(normalizedUtr != null ? "UTR-" + normalizedUtr : pspPaymentId);
        b.setPaymentVerifiedAt(now);
        b.setStatus(charger.getCategory() == StationCategory.P2P_HOME
                ? BookingStatus.PENDING_APPROVAL
                : BookingStatus.CONFIRMED);

        String rawSixDigitOtp = generateSixDigitOtp();
        LocalDateTime expiry = b.getEndTime().plusMinutes(15);
        b.setOtpHash(passwordEncoder.encode(rawSixDigitOtp));
        b.setOtpExpiresAt(expiry);
        b.setFailedOtpAttempts(0);

        bookingRepo.save(b);
        refreshBookedSlotsPreview(charger);

        LedgerEntry entry = new LedgerEntry();
        entry.setBooking(b);
        entry.setDriverId(b.getDriver().getId());
        entry.setHostId(charger.getHost().getId());
        entry.setGatewayOrderId(tx.getMerchantOrderId());
        entry.setGatewayPaymentId(normalizedUtr != null ? "UTR-" + normalizedUtr : pspPaymentId);
        entry.setGrossAmount(b.getGrossAmount());
        entry.setPlatformFee(b.getPlatformCommission());
        entry.setHostNetAmount(b.getHostNetAmount());
        entry.setStatus(PaymentStatus.PAID);
        entry.setEntryNote("Verified UPI payment via " + source + (normalizedUtr != null ? " (UTR: " + normalizedUtr + ")" : ""));
        ledgerRepo.save(entry);

        OtpIssuedResponse out = new OtpIssuedResponse();
        out.bookingId = b.getId();
        out.oneTimePin = rawSixDigitOtp;
        out.expiresAt = expiry;
        out.verificationStatus = "SUCCESS";
        out.notice = "Payment verified. Present this 6-digit PIN to the Host or Charger keypad upon arrival.";
        return out;
    }

    @Transactional
    public OtpIssuedResponse regenerateDriverOtp(User driver, Long bookingId) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyDriverOwnership(driver, b);

        if (b.getStatus() != BookingStatus.CONFIRMED || b.getPaymentStatus() != PaymentStatus.PAID) {
            throw new IllegalStateException("PIN regeneration is only allowed for PAID and CONFIRMED bookings.");
        }

        String freshOtp = generateSixDigitOtp();
        LocalDateTime expiry = b.getEndTime().plusMinutes(15);
        b.setOtpHash(passwordEncoder.encode(freshOtp));
        b.setOtpExpiresAt(expiry);
        b.setFailedOtpAttempts(0);
        bookingRepo.save(b);

        OtpIssuedResponse out = new OtpIssuedResponse();
        out.bookingId = b.getId();
        out.oneTimePin = freshOtp;
        out.expiresAt = expiry;
        out.verificationStatus = "SUCCESS";
        out.notice = "New PIN issued. Present this PIN to the Host or Charger unit to unlock charging.";
        return out;
    }

    /**
     * Blocked for unilateral driver-only activation: charging must be unlocked by
     * Host verification or authenticated Charger IoT hardware.
     */
    public BookingDto rejectDriverOnlyStart(User driver, Long bookingId) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyDriverOwnership(driver, b);
        throw new AccessDeniedException(
                "Charging cannot be unlocked solely from the driver app. Present your 6-digit PIN to the Host or enter it on the charger IoT unit.");
    }

    @Transactional
    public BookingDto hostVerifyPinAndStartCharge(User host, Long bookingId, String rawOtp) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyHostOwnership(host, b.getCharger());
        return verifyPinAndActivateRelay(b, rawOtp, "HOST:" + host.getId());
    }

    @Transactional
    public BookingDto iotVerifyPinAndStartCharge(String providedApiKey, IotVerifyPinRequest req) {
        ChargerStation charger = stationRepo.findById(req.chargerId)
                .orElseThrow(() -> new IllegalArgumentException("Charger station not found."));
        verifyDeviceKey(charger, providedApiKey);

        Booking b = bookingRepo.findById(req.bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        if (!b.getCharger().getId().equals(charger.getId())) {
            throw new AccessDeniedException("Booking does not belong to this charger.");
        }
        return verifyPinAndActivateRelay(b, req.otp, "IOT_CHARGER:" + charger.getId());
    }

    private BookingDto verifyPinAndActivateRelay(Booking b, String rawOtp, String verifiedBy) {
        if (b.getStatus() != BookingStatus.CONFIRMED || b.getPaymentStatus() != PaymentStatus.PAID) {
            throw new IllegalStateException("Booking must be PAID and CONFIRMED before starting charge.");
        }
        if (b.getOtpHash() == null || b.getOtpExpiresAt() == null || nowIst().isAfter(b.getOtpExpiresAt())) {
            throw new IllegalStateException("Charging PIN has expired. Driver must regenerate a new PIN.");
        }
        if (b.getFailedOtpAttempts() >= 5) {
            throw new AccessDeniedException("PIN locked after 5 failed attempts. Driver must regenerate a new PIN.");
        }
        if (!passwordEncoder.matches(rawOtp, b.getOtpHash())) {
            b.setFailedOtpAttempts(b.getFailedOtpAttempts() + 1);
            bookingRepo.save(b);
            throw new IllegalArgumentException("Invalid 6-digit charging PIN.");
        }

        b.setStatus(BookingStatus.CHARGING);
        b.setOtpHash(null);
        b.setPinVerifiedBy(verifiedBy);

        ChargerStation c = b.getCharger();
        c.setRelayActive(true);
        stationRepo.save(c);
        return toBookingDto(bookingRepo.save(b));
    }

    @Transactional(readOnly = true)
    public IotChargerStatusResponse iotGetChargerStatus(String providedApiKey, Long chargerId) {
        ChargerStation charger = stationRepo.findById(chargerId)
                .orElseThrow(() -> new IllegalArgumentException("Charger station not found."));
        verifyDeviceKey(charger, providedApiKey);

        Long activeBookingId = bookingRepo.findByChargerIdAndStatusInAndEndTimeAfterOrderByStartTimeAsc(
                        chargerId, List.of(BookingStatus.CHARGING), nowIst().minusHours(12))
                .stream().map(Booking::getId).findFirst().orElse(null);

        IotChargerStatusResponse out = new IotChargerStatusResponse();
        out.chargerId = charger.getId();
        out.online = charger.getOnline();
        out.relayActive = charger.getRelayActive();
        out.activeBookingId = activeBookingId;
        out.simulationNotice = "VOLTRA controller state (software relay flag; connect ESP32/OCPP client to actuate hardware).";
        return out;
    }

    @Transactional
    public BookingDto recordMeterTelemetry(String providedApiKey, MeterTelemetryRequest req) {
        if (req.meterEndKwh < req.meterStartKwh) {
            throw new IllegalArgumentException("meterEndKwh cannot be less than meterStartKwh.");
        }
        Booking b = bookingRepo.findById(req.bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyDeviceKey(b.getCharger(), providedApiKey);

        if (b.getStatus() != BookingStatus.CHARGING) {
            throw new IllegalStateException("Meter readings can only be recorded for active CHARGING sessions.");
        }

        double maxPlausibleKwh = Math.max(b.getCharger().getPowerKw() * Math.max(b.getDurationHours(), 1.0) * 1.5, 5.0);
        double deliveredKwh = Math.round((req.meterEndKwh - req.meterStartKwh) * 100.0) / 100.0;
        if (deliveredKwh > maxPlausibleKwh) {
            throw new IllegalArgumentException("Meter reading exceeds maximum plausible energy for this charger.");
        }

        b.setMeterStartKwh(req.meterStartKwh);
        b.setMeterEndKwh(req.meterEndKwh);
        b.setActualKwh(deliveredKwh);

        BigDecimal energyBill = b.getCharger().getPricePerKwh()
                .multiply(BigDecimal.valueOf(deliveredKwh))
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal finalBill = energyBill.min(b.getGrossAmount());
        b.setFinalBilledAmount(finalBill);
        return toBookingDto(bookingRepo.save(b));
    }

    @Transactional
    public BookingDto completeCharge(User driver, Long bookingId) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyDriverOwnership(driver, b);
        return settleAndCompleteChargingSession(b);
    }

    @Transactional
    public BookingDto hostCompleteCharge(User host, Long bookingId) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyHostOwnership(host, b.getCharger());
        return settleAndCompleteChargingSession(b);
    }

    @Transactional
    public BookingDto iotStopSession(String providedApiKey, IotStopRequest req) {
        ChargerStation charger = stationRepo.findById(req.chargerId)
                .orElseThrow(() -> new IllegalArgumentException("Charger station not found."));
        verifyDeviceKey(charger, providedApiKey);
        Booking b = bookingRepo.findById(req.bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        if (!b.getCharger().getId().equals(charger.getId())) {
            throw new AccessDeniedException("Booking does not belong to this charger.");
        }
        if (req.meterEndKwh != null && b.getMeterStartKwh() != null && req.meterEndKwh >= b.getMeterStartKwh()) {
            MeterTelemetryRequest mr = new MeterTelemetryRequest();
            mr.bookingId = b.getId();
            mr.meterStartKwh = b.getMeterStartKwh();
            mr.meterEndKwh = req.meterEndKwh;
            recordMeterTelemetry(providedApiKey, mr);
        }
        return settleAndCompleteChargingSession(b);
    }

    private BookingDto settleAndCompleteChargingSession(Booking b) {
        if (b.getStatus() != BookingStatus.CHARGING) {
            throw new IllegalStateException("Only an active CHARGING session can be completed.");
        }
        if (b.getPaymentStatus() != PaymentStatus.PAID) {
            throw new IllegalStateException("Cannot settle an unpaid booking.");
        }

        b.setStatus(BookingStatus.COMPLETED);
        ChargerStation c = b.getCharger();
        c.setRelayActive(false);
        stationRepo.save(c);

        BigDecimal settlementGross = b.getFinalBilledAmount() != null ? b.getFinalBilledAmount() : b.getGrossAmount();
        BigDecimal platformFee = settlementGross.multiply(commissionRate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal hostCredit = settlementGross.subtract(platformFee).setScale(2, RoundingMode.HALF_UP);
        b.setPlatformCommission(platformFee);
        b.setHostNetAmount(hostCredit);

        ledgerRepo.findFirstByBookingIdAndStatusOrderByIdDesc(b.getId(), PaymentStatus.PAID)
                .ifPresent(entry -> {
                    entry.setGrossAmount(settlementGross);
                    entry.setPlatformFee(platformFee);
                    entry.setHostNetAmount(hostCredit);
                    entry.setEntryNote("Settled charging session #" + b.getId()
                            + (b.getActualKwh() != null ? " (" + b.getActualKwh() + " kWh)" : ""));
                    ledgerRepo.save(entry);
                });

        User host = userRepo.findByIdForUpdate(c.getHost().getId())
                .orElseThrow(() -> new IllegalStateException("Host account not found."));
        host.setWalletBalance(host.getWalletBalance().add(hostCredit));
        userRepo.save(host);

        Booking saved = bookingRepo.save(b);
        refreshBookedSlotsPreview(c);
        return toBookingDto(saved);
    }

    @Transactional
    public BookingDto cancelDriverBooking(User driver, Long bookingId, String reason) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyDriverOwnership(driver, b);

        if (b.getStatus() == BookingStatus.CHARGING || b.getStatus() == BookingStatus.COMPLETED
                || b.getStatus() == BookingStatus.CANCELLED || b.getStatus() == BookingStatus.EXPIRED
                || b.getStatus() == BookingStatus.NO_SHOW) {
            throw new IllegalStateException("This booking cannot be cancelled from status: " + b.getStatus());
        }

        b.setStatus(BookingStatus.CANCELLED);
        b.setOtpHash(null);
        b.setCancellationReason(reason != null && !reason.isBlank() ? sanitizer.clean(reason) : "Cancelled by driver");

        initiateRefundIfPaid(b, b.getCancellationReason());
        Booking saved = bookingRepo.save(b);
        refreshBookedSlotsPreview(b.getCharger());
        return toBookingDto(saved);
    }

    @Transactional
    public BookingDto hostCancelBooking(User host, Long bookingId, String reason) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyHostOwnership(host, b.getCharger());

        if (b.getStatus() != BookingStatus.CONFIRMED && b.getStatus() != BookingStatus.PENDING_APPROVAL) {
            throw new IllegalStateException("Only PENDING_APPROVAL or CONFIRMED bookings can be cancelled by host.");
        }

        b.setStatus(BookingStatus.CANCELLED);
        b.setOtpHash(null);
        b.setCancellationReason(reason != null && !reason.isBlank() ? sanitizer.clean(reason) : "Cancelled by host");

        initiateRefundIfPaid(b, b.getCancellationReason());
        Booking saved = bookingRepo.save(b);
        refreshBookedSlotsPreview(b.getCharger());
        return toBookingDto(saved);
    }

    @Transactional
    public BookingDto decideBooking(User host, Long bookingId, boolean approve) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyHostOwnership(host, b.getCharger());

        if (b.getStatus() != BookingStatus.PENDING_APPROVAL) {
            throw new IllegalStateException("Only PENDING_APPROVAL bookings can be accepted or rejected.");
        }
        if (approve) {
            if (b.getPaymentStatus() != PaymentStatus.PAID) {
                throw new IllegalStateException("Cannot approve a booking before payment is verified.");
            }
            b.setStatus(BookingStatus.CONFIRMED);
        } else {
            b.setStatus(BookingStatus.REJECTED);
            b.setOtpHash(null);
            b.setCancellationReason("Rejected by host");
            initiateRefundIfPaid(b, "Host rejected booking #" + b.getId());
        }
        Booking saved = bookingRepo.save(b);
        refreshBookedSlotsPreview(b.getCharger());
        return toBookingDto(saved);
    }

    private void initiateRefundIfPaid(Booking b, String reason) {
        PaymentTransaction tx = paymentTxRepo.findByBookingId(b.getId()).orElse(null);
        if (b.getPaymentStatus() == PaymentStatus.PAID && b.getRefundStatus() == RefundStatus.NONE) {
            LocalDateTime now = nowIst();
            b.setRefundRequestedAt(now);
            if (tx != null && ("CASHFREE_SANDBOX".equals(tx.getPspProvider()) || "CASHFREE_PROD".equals(tx.getPspProvider()))) {
                if (cashfreeGateway.isConfigured()) {
                    String refundId = "VLTREF" + b.getId() + "T" + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
                    UpiPaymentGateway.GatewayRefundResult res = cashfreeGateway.initiateRefund(
                            tx.getMerchantOrderId(), b.getGrossAmount(), refundId, reason);
                    b.setRefundReference(res.pspRefundId());
                    b.setRazorpayRefundId(res.pspRefundId());
                    if ("SUCCESS".equalsIgnoreCase(res.status())) {
                        markRefundSettledInternal(b, tx, res.pspRefundId(), reason);
                        return;
                    }
                }
            }
            b.setPaymentStatus(PaymentStatus.REFUND_PENDING);
            b.setRefundStatus(RefundStatus.PENDING);
            if (tx != null) {
                tx.setStatus(PaymentTransactionStatus.REFUND_PENDING);
                tx.setUpdatedAt(now);
                paymentTxRepo.save(tx);
            }
        } else if (tx != null && (tx.getStatus() == PaymentTransactionStatus.CREATED
                || tx.getStatus() == PaymentTransactionStatus.PENDING
                || tx.getStatus() == PaymentTransactionStatus.VERIFICATION_PENDING)) {
            tx.setStatus(PaymentTransactionStatus.EXPIRED);
            tx.setFailureReason(reason);
            tx.setUpdatedAt(nowIst());
            paymentTxRepo.save(tx);
            if (b.getPaymentStatus() != PaymentStatus.PAID) {
                b.setPaymentStatus(PaymentStatus.FAILED);
            }
        }
    }

    private void markRefundSettledInternal(Booking b, PaymentTransaction tx, String refundRef, String note) {
        LocalDateTime now = nowIst();
        b.setPaymentStatus(PaymentStatus.REFUNDED);
        b.setRefundStatus(RefundStatus.SETTLED);
        b.setRefundReference(refundRef);
        b.setRazorpayRefundId(refundRef);
        b.setRefundSettledAt(now);
        bookingRepo.save(b);

        if (tx != null) {
            tx.setStatus(PaymentTransactionStatus.REFUNDED);
            tx.setUpdatedAt(now);
            paymentTxRepo.save(tx);
        }

        LedgerEntry entry = new LedgerEntry();
        entry.setBooking(b);
        entry.setDriverId(b.getDriver().getId());
        entry.setHostId(b.getCharger().getHost().getId());
        entry.setGatewayOrderId(b.getRazorpayOrderId() != null ? b.getRazorpayOrderId() : "BOOKING-" + b.getId());
        entry.setGatewayPaymentId(b.getRazorpayPaymentId());
        entry.setGatewayRefundId(refundRef);
        entry.setGrossAmount(b.getGrossAmount());
        entry.setPlatformFee(BigDecimal.ZERO);
        entry.setHostNetAmount(BigDecimal.ZERO);
        entry.setStatus(PaymentStatus.REFUNDED);
        entry.setEntryNote(note);
        ledgerRepo.save(entry);
    }

    @Transactional(readOnly = true)
    public HostEarningsSummaryDto getHostEarningsSummary(User hostPrincipal) {
        User host = userRepo.findById(hostPrincipal.getId())
                .orElseThrow(() -> new IllegalArgumentException("Host not found."));

        List<Booking> completedBookings = bookingRepo.findByChargerHostIdAndStatus(host.getId(), BookingStatus.COMPLETED);
        BigDecimal gross = completedBookings.stream()
                .map(b -> b.getFinalBilledAmount() != null ? b.getFinalBilledAmount() : b.getGrossAmount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal fees = completedBookings.stream()
                .map(Booking::getPlatformCommission)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal net = completedBookings.stream()
                .map(Booking::getHostNetAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        List<LedgerEntryDto> ledgerDtos = ledgerRepo.findByHostIdOrderByCreatedAtDesc(host.getId()).stream()
                .filter(e -> e.getStatus() == PaymentStatus.PAID || e.getStatus() == PaymentStatus.REFUNDED)
                .map(this::toLedgerDto)
                .collect(Collectors.toList());
        List<HostPayoutDto> payoutDtos = payoutRepo.findByHostIdOrderByRequestedAtDesc(host.getId()).stream()
                .map(this::toHostPayoutDto)
                .collect(Collectors.toList());

        HostEarningsSummaryDto dto = new HostEarningsSummaryDto();
        dto.walletBalance = host.getWalletBalance();
        dto.totalGrossEarned = gross;
        dto.totalCommissionPaid = fees;
        dto.totalNetEarned = net;
        dto.payoutUpi = host.getPayoutUpi();
        dto.ledgerEntries = ledgerDtos;
        dto.payouts = payoutDtos;
        return dto;
    }

    @Transactional
    public HostPayoutDto requestHostPayout(User hostPrincipal, PayoutRequestDto req) {
        User host = userRepo.findByIdForUpdate(hostPrincipal.getId())
                .orElseThrow(() -> new IllegalArgumentException("Host account not found."));
        String upi = (req.payoutUpi != null && !req.payoutUpi.isBlank())
                ? sanitizer.clean(req.payoutUpi)
                : host.getPayoutUpi();
        if (upi == null || upi.isBlank()) {
            throw new IllegalArgumentException("Please configure a valid Payout UPI ID.");
        }
        BigDecimal requested = req.amount.setScale(2, RoundingMode.HALF_UP);
        if (host.getWalletBalance().compareTo(requested) < 0) {
            throw new IllegalStateException("Insufficient available wallet balance for payout.");
        }

        host.setWalletBalance(host.getWalletBalance().subtract(requested));
        userRepo.save(host);

        HostPayout payout = new HostPayout();
        payout.setHost(host);
        payout.setAmount(requested);
        payout.setPayoutUpi(upi);
        payout.setStatus(PayoutStatus.REQUESTED);
        payout.setReferenceCode("PO-" + UUID.randomUUID().toString().substring(0, 10).toUpperCase());
        return toHostPayoutDto(payoutRepo.save(payout));
    }

    @Scheduled(fixedDelay = 60000)
    @Transactional
    public void expireStaleBookings() {
        LocalDateTime now = nowIst();
        for (Booking b : bookingRepo.findByStatusAndCreatedAtBefore(BookingStatus.PENDING_PAYMENT, now.minusMinutes(10))) {
            PaymentTransaction tx = paymentTxRepo.findByBookingId(b.getId()).orElse(null);
            if (tx != null && tx.getStatus() == PaymentTransactionStatus.VERIFICATION_PENDING
                    && b.getCreatedAt().isAfter(now.minusMinutes(30))) {
                continue;
            }
            b.setStatus(BookingStatus.EXPIRED);
            b.setPaymentStatus(PaymentStatus.FAILED);
            b.setCancellationReason("Unpaid booking expired automatically");
            bookingRepo.save(b);
            if (tx != null && tx.getStatus() != PaymentTransactionStatus.PAID) {
                tx.setStatus(PaymentTransactionStatus.EXPIRED);
                tx.setFailureReason("Unpaid booking expired.");
                tx.setUpdatedAt(now);
                paymentTxRepo.save(tx);
            }
            refreshBookedSlotsPreview(b.getCharger());
        }
        for (Booking b : bookingRepo.findByStatusAndCreatedAtBefore(BookingStatus.PENDING_APPROVAL, now.minusMinutes(30))) {
            b.setStatus(BookingStatus.EXPIRED);
            b.setOtpHash(null);
            b.setCancellationReason("Host approval timed out after 30 minutes");
            initiateRefundIfPaid(b, "Auto-refund on 30-min host approval timeout");
            bookingRepo.save(b);
            refreshBookedSlotsPreview(b.getCharger());
        }
        for (Booking b : bookingRepo.findByStatusAndEndTimeBefore(BookingStatus.CONFIRMED, now.minusMinutes(15))) {
            b.setStatus(BookingStatus.NO_SHOW);
            b.setOtpHash(null);
            b.setCancellationReason("Driver did not start session within scheduled window");
            bookingRepo.save(b);
            refreshBookedSlotsPreview(b.getCharger());
        }
        for (Booking b : bookingRepo.findByStatusAndEndTimeBefore(BookingStatus.CHARGING, now.minusMinutes(30))) {
            settleAndCompleteChargingSession(b);
        }
    }

    @Transactional
    public ReviewDto submitReview(User driver, ReviewCreateRequest req) {
        Booking b = bookingRepo.findById(req.bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        verifyDriverOwnership(driver, b);

        if (b.getStatus() != BookingStatus.COMPLETED) {
            throw new IllegalStateException("Reviews can only be submitted after completing a session.");
        }
        if (Boolean.TRUE.equals(b.getReviewed())) {
            throw new IllegalStateException("You have already reviewed this booking.");
        }

        ChargerStation station = b.getCharger();
        Review review = new Review();
        review.setCharger(station);
        review.setBookingId(b.getId());
        review.setVerifiedSession(true);
        review.setDriverId(driver.getId());
        review.setDriverName(driver.getFullName());
        review.setVehicleModel(driver.getVehicleModel());
        review.setRating(req.rating);
        review.setComment(sanitizer.clean(req.comment));
        Review saved = reviewRepo.save(review);

        int oldCount = station.getReviewCount() != null ? station.getReviewCount() : 0;
        double oldAvg = station.getAverageRating() != null ? station.getAverageRating() : 5.0;
        int newCount = oldCount + 1;
        double newAvg = Math.round((((oldAvg * oldCount) + req.rating) / newCount) * 10.0) / 10.0;

        station.setReviewCount(newCount);
        station.setAverageRating(newAvg);
        stationRepo.save(station);

        b.setReviewed(true);
        bookingRepo.save(b);
        return toReviewDto(saved);
    }

    @Transactional
    public UserProfileDto submitHostKyc(User hostPrincipal, KycSubmissionRequest req, AuthService authService) {
        User host = userRepo.findById(hostPrincipal.getId())
                .orElseThrow(() -> new IllegalArgumentException("User not found."));
        String rawId = req.idNumber.trim().replaceAll("\\s+", "");
        String masked = rawId.length() <= 4
                ? "****"
                : "XXXX-XXXX-" + rawId.substring(rawId.length() - 4);
        host.setKycStatus(KycStatus.PENDING);
        host.setKycIdType(sanitizer.clean(req.idType));
        host.setKycIdMasked(masked);
        host.setKycNotes(req.notes != null ? sanitizer.clean(req.notes) : null);
        host.setKycSubmittedAt(nowIst());
        return authService.toDto(userRepo.save(host));
    }

    @Transactional
    public UserProfileDto adminDecideKyc(Long userId, boolean approve, String notes, AuthService authService) {
        User u = userRepo.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found."));
        u.setKycStatus(approve ? KycStatus.VERIFIED : KycStatus.REJECTED);
        u.setKycNotes(notes != null ? sanitizer.clean(notes) : (approve ? "Identity verified by Admin" : "Verification rejected"));
        u.setKycVerifiedAt(approve ? nowIst() : null);
        return authService.toDto(userRepo.save(u));
    }

    @Transactional
    public UserProfileDto adminSetUserSuspended(User admin, Long userId, boolean suspended, AuthService authService) {
        if (admin.getId().equals(userId)) {
            throw new IllegalStateException("Administrators cannot suspend their own account.");
        }
        User u = userRepo.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("User not found."));
        u.setSuspended(suspended);
        return authService.toDto(userRepo.save(u));
    }

    @Transactional
    public StationDto adminSetStationSuspended(Long stationId, boolean suspended) {
        ChargerStation s = stationRepo.findById(stationId)
                .orElseThrow(() -> new IllegalArgumentException("Station not found."));
        s.setSuspended(suspended);
        if (suspended) {
            s.setOnline(false);
            s.setRelayActive(false);
        }
        return toStationDto(stationRepo.save(s), true);
    }

    @Transactional
    public ChargerReportDto submitChargerReport(User driver, Long chargerId, ChargerReportRequest req) {
        ChargerStation s = stationRepo.findById(chargerId)
                .orElseThrow(() -> new IllegalArgumentException("Charger station not found."));
        ChargerReport report = new ChargerReport();
        report.setCharger(s);
        report.setReporter(driver);
        report.setBookingId(req.bookingId);
        report.setReason(sanitizer.clean(req.reason));
        report.setDescription(sanitizer.clean(req.description));
        report.setStatus(ReportStatus.OPEN);
        report.setCreatedAt(nowIst());
        return toReportDto(reportRepo.save(report));
    }

    @Transactional(readOnly = true)
    public List<ChargerReportDto> adminListReports(String status) {
        List<ChargerReport> list = (status == null || status.isBlank())
                ? reportRepo.findAllByOrderByCreatedAtDesc()
                : reportRepo.findByStatusOrderByCreatedAtDesc(ReportStatus.valueOf(status.trim().toUpperCase()));
        return list.stream().map(this::toReportDto).collect(Collectors.toList());
    }

    @Transactional
    public ChargerReportDto adminResolveReport(Long reportId, AdminReportDecisionRequest req) {
        ChargerReport r = reportRepo.findById(reportId)
                .orElseThrow(() -> new IllegalArgumentException("Report not found."));
        r.setStatus(req.status);
        r.setAdminNotes(req.adminNotes != null ? sanitizer.clean(req.adminNotes) : null);
        if (req.status == ReportStatus.RESOLVED || req.status == ReportStatus.DISMISSED) {
            r.setResolvedAt(nowIst());
        }
        if (Boolean.TRUE.equals(req.suspendCharger)) {
            ChargerStation s = r.getCharger();
            s.setSuspended(true);
            s.setOnline(false);
            s.setRelayActive(false);
            stationRepo.save(s);
        }
        return toReportDto(reportRepo.save(r));
    }

    @Transactional(readOnly = true)
    public List<ReviewDto> getStationReviews(Long stationId) {
        return reviewRepo.findByChargerIdOrderByCreatedAtDesc(stationId)
                .stream().map(this::toReviewDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<BookingDto> getDriverBookings(User driver) {
        return bookingRepo.findByDriverIdOrderByStartTimeDesc(driver.getId())
                .stream().map(this::toBookingDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<BookingDto> getHostBookings(User host) {
        return bookingRepo.findByChargerHostIdOrderByStartTimeDesc(host.getId())
                .stream().map(this::toBookingDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<PaymentTransactionDto> getDriverTransactions(User driver) {
        return paymentTxRepo.findByDriverIdOrderByCreatedAtDesc(driver.getId())
                .stream().map(this::toPaymentTxDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<UserProfileDto> adminListUsers(AuthService authService) {
        return userRepo.findAll().stream().map(authService::toDto).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<StationDto> adminListAllStations() {
        return stationRepo.findAll().stream().map(s -> toStationDto(s, true)).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public List<BookingDto> adminListAllBookings() {
        return bookingRepo.findAllByOrderByCreatedAtDesc().stream().map(this::toBookingDto).collect(Collectors.toList());
    }

    @Transactional
    public StationDto adminDecideStation(Long stationId, boolean approve) {
        ChargerStation s = stationRepo.findById(stationId)
                .orElseThrow(() -> new IllegalArgumentException("Station not found."));
        s.setApprovalStatus(approve ? StationApprovalStatus.APPROVED : StationApprovalStatus.REJECTED);
        s.setOwnershipVerified(approve);
        if (!approve) s.setRelayActive(false);
        return toStationDto(stationRepo.save(s), true);
    }

    @Transactional(readOnly = true)
    public List<PaymentTransactionDto> adminListPayments(String status) {
        List<PaymentTransaction> list = (status == null || status.isBlank())
                ? paymentTxRepo.findAllByOrderByCreatedAtDesc()
                : paymentTxRepo.findByStatusOrderByCreatedAtDesc(PaymentTransactionStatus.valueOf(status.trim().toUpperCase()));
        return list.stream().map(this::toPaymentTxDto).collect(Collectors.toList());
    }

    @Transactional
    public PaymentTransactionDto adminConfirmPayment(User admin, Long txId, AdminPaymentDecisionRequest req) {
        PaymentTransaction tx = paymentTxRepo.findById(txId)
                .orElseThrow(() -> new IllegalArgumentException("Payment transaction not found."));
        if (tx.getStatus() == PaymentTransactionStatus.PAID || tx.getStatus() == PaymentTransactionStatus.REFUNDED) {
            throw new IllegalStateException("Payment transaction is already finalized.");
        }
        String utr = (req != null && req.bankReferenceUtr != null && !req.bankReferenceUtr.isBlank())
                ? req.bankReferenceUtr.trim().toUpperCase()
                : tx.getClaimedUtr();
        if (utr == null || !utr.matches("^[A-Z0-9]{8,80}$")) {
            throw new IllegalArgumentException("A valid bank UTR / reference number is required to confirm payment.");
        }
        paymentTxRepo.findByBankReferenceUtr(utr).ifPresent(existing -> {
            if (!existing.getId().equals(tx.getId())) {
                throw new IllegalStateException("Duplicate UTR: already confirmed on another transaction.");
            }
        });
        finalizeVerifiedPayment(tx.getBooking(), tx, "ADMIN-" + tx.getId(), utr, "ADMIN_RECONCILED:" + admin.getId());
        return toPaymentTxDto(tx);
    }

    @Transactional
    public PaymentTransactionDto adminRejectPayment(User admin, Long txId, AdminPaymentDecisionRequest req) {
        PaymentTransaction tx = paymentTxRepo.findById(txId)
                .orElseThrow(() -> new IllegalArgumentException("Payment transaction not found."));
        if (tx.getStatus() == PaymentTransactionStatus.PAID || tx.getStatus() == PaymentTransactionStatus.REFUNDED) {
            throw new IllegalStateException("Cannot reject an already settled payment.");
        }
        String reason = (req != null && req.reason != null && !req.reason.isBlank())
                ? sanitizer.clean(req.reason)
                : "Payment could not be verified on bank statement.";
        tx.setStatus(PaymentTransactionStatus.FAILED);
        tx.setFailureReason(reason);
        tx.setVerificationSource("ADMIN_REJECTED:" + admin.getId());
        tx.setUpdatedAt(nowIst());
        paymentTxRepo.save(tx);

        Booking b = tx.getBooking();
        b.setPaymentStatus(PaymentStatus.FAILED);
        if (b.getStatus() == BookingStatus.PENDING_PAYMENT) {
            b.setStatus(BookingStatus.CANCELLED);
        }
        bookingRepo.save(b);
        return toPaymentTxDto(tx);
    }

    @Transactional
    public BookingDto adminSettleRefund(User admin, Long bookingId, AdminPaymentDecisionRequest req) {
        Booking b = bookingRepo.findById(bookingId)
                .orElseThrow(() -> new IllegalArgumentException("Booking not found."));
        if (b.getRefundStatus() != RefundStatus.PENDING && b.getPaymentStatus() != PaymentStatus.REFUND_PENDING) {
            throw new IllegalStateException("Only pending refunds can be settled.");
        }
        if (req == null || req.bankReferenceUtr == null || !req.bankReferenceUtr.trim().matches("^[A-Za-z0-9\\-]{6,80}$")) {
            throw new IllegalArgumentException("Enter the bank / PSP refund UTR reference.");
        }
        PaymentTransaction tx = paymentTxRepo.findByBookingId(b.getId()).orElse(null);
        String ref = req.bankReferenceUtr.trim().toUpperCase();
        markRefundSettledInternal(b, tx, ref, "Refund settled by Admin #" + admin.getId() + " (Ref: " + ref + ")");
        return toBookingDto(b);
    }

    @Transactional(readOnly = true)
    public List<HostPayoutDto> adminListPayouts(String status) {
        List<HostPayout> list = (status == null || status.isBlank())
                ? payoutRepo.findAllByOrderByRequestedAtDesc()
                : payoutRepo.findByStatusOrderByRequestedAtDesc(PayoutStatus.valueOf(status.trim().toUpperCase()));
        return list.stream().map(this::toHostPayoutDto).collect(Collectors.toList());
    }

    @Transactional
    public HostPayoutDto adminSettlePayout(User admin, Long payoutId, AdminPayoutDecisionRequest req) {
        HostPayout p = payoutRepo.findById(payoutId)
                .orElseThrow(() -> new IllegalArgumentException("Payout record not found."));
        if (p.getStatus() != PayoutStatus.REQUESTED) {
            throw new IllegalStateException("Only REQUESTED payouts can be settled.");
        }
        if (req == null || req.settlementUtr == null || req.settlementUtr.trim().length() < 6) {
            throw new IllegalArgumentException("A valid bank/UPI settlement UTR reference is required.");
        }
        p.setStatus(PayoutStatus.SETTLED);
        p.setSettlementUtr(req.settlementUtr.trim().toUpperCase());
        p.setReviewedByAdminId(admin.getId());
        p.setProcessedAt(nowIst());
        return toHostPayoutDto(payoutRepo.save(p));
    }

    @Transactional
    public HostPayoutDto adminRejectPayout(User admin, Long payoutId, AdminPayoutDecisionRequest req) {
        HostPayout p = payoutRepo.findById(payoutId)
                .orElseThrow(() -> new IllegalArgumentException("Payout record not found."));
        if (p.getStatus() != PayoutStatus.REQUESTED) {
            throw new IllegalStateException("Only REQUESTED payouts can be rejected.");
        }
        User host = userRepo.findByIdForUpdate(p.getHost().getId())
                .orElseThrow(() -> new IllegalStateException("Host account not found."));
        host.setWalletBalance(host.getWalletBalance().add(p.getAmount()));
        userRepo.save(host);

        p.setStatus(PayoutStatus.REJECTED);
        p.setRejectionReason(req != null && req.reason != null && !req.reason.isBlank()
                ? sanitizer.clean(req.reason)
                : "Rejected by administrator; funds returned to wallet.");
        p.setReviewedByAdminId(admin.getId());
        p.setProcessedAt(nowIst());
        return toHostPayoutDto(payoutRepo.save(p));
    }

    private void verifyDeviceKey(ChargerStation charger, String providedApiKey) {
        if (providedApiKey == null || providedApiKey.isBlank()) {
            throw new AccessDeniedException("Missing X-Device-Api-Key header.");
        }
        if (charger.getDeviceApiKeyHash() != null && !charger.getDeviceApiKeyHash().isBlank()) {
            String providedHash = sha256Hex(providedApiKey.trim());
            if (!MessageDigest.isEqual(
                    providedHash.getBytes(StandardCharsets.UTF_8),
                    charger.getDeviceApiKeyHash().getBytes(StandardCharsets.UTF_8))) {
                throw new AccessDeniedException("Invalid charger device API key.");
            }
            return;
        }
        if (deviceApiKey == null || deviceApiKey.isBlank() || !MessageDigest.isEqual(
                deviceApiKey.getBytes(StandardCharsets.UTF_8),
                providedApiKey.trim().getBytes(StandardCharsets.UTF_8))) {
            throw new AccessDeniedException("Invalid or missing X-Device-Api-Key header.");
        }
    }

    private String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private long computePeakConcurrentBookings(Long chargerId) {
        List<Booking> active = bookingRepo.findByChargerIdAndStatusInAndEndTimeAfterOrderByStartTimeAsc(
                chargerId, BLOCKING_STATUSES, nowIst());
        long max = 0;
        for (Booking b : active) {
            long count = bookingRepo.countOverlappingBookings(
                    chargerId, b.getStartTime(), b.getEndTime(), BLOCKING_STATUSES);
            if (count > max) max = count;
        }
        return max;
    }

    private String buildConflictSuggestionMessage(Long chargerId, LocalDateTime requestedStart, long durationMinutes) {
        LocalDateTime candidate = requestedStart.plusMinutes(30);
        for (int i = 0; i < 16; i++) {
            LocalDateTime candidateEnd = candidate.plusMinutes(durationMinutes);
            ChargerStation c = stationRepo.findById(chargerId).orElse(null);
            if (c != null && bookingRepo.countOverlappingBookings(chargerId, candidate, candidateEnd, BLOCKING_STATUSES) < c.getTotalBays()) {
                DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd MMM hh:mm a");
                return "All bays are reserved for that time window. Next open slot starts around " + candidate.format(fmt) + ".";
            }
            candidate = candidate.plusMinutes(30);
        }
        return "All bays at this station are already reserved for that time window.";
    }

    private void refreshBookedSlotsPreview(ChargerStation charger) {
        List<Booking> upcoming = bookingRepo.findByChargerIdAndStatusInAndEndTimeAfterOrderByStartTimeAsc(
                charger.getId(), BLOCKING_STATUSES, nowIst());
        if (upcoming.isEmpty()) {
            charger.setBookedSlotsPreview("Available Now");
        } else {
            DateTimeFormatter fmt = DateTimeFormatter.ofPattern("hh:mm a");
            Booking next = upcoming.get(0);
            charger.setBookedSlotsPreview("Busy: " + next.getStartTime().format(fmt) + " - " + next.getEndTime().format(fmt));
        }
        stationRepo.save(charger);
    }

    private String sanitizePhotoUrl(String rawUrl, StationCategory category) {
        if (rawUrl != null && !rawUrl.isBlank()) {
            String trimmed = rawUrl.trim();
            if (trimmed.startsWith("https://") || trimmed.startsWith("/images/")) {
                return trimmed;
            }
        }
        if (category == StationCategory.GOVT_PUBLIC) return "/images/charger-public.svg";
        if (category == StationCategory.PRIVATE_COMMERCIAL) return "/images/charger-fast.svg";
        return "/images/charger-home.svg";
    }

    private BookingOrderResponse buildOrderResponse(Booking saved, PaymentTransaction tx) {
        BookingOrderResponse resp = new BookingOrderResponse();
        resp.booking = toBookingDto(saved);
        resp.upiTxnRef = tx.getMerchantOrderId();
        resp.upiVpa = tx.getExpectedPayeeVpa();
        resp.upiPayeeName = merchantPayeeName;
        resp.upiUri = tx.getUpiIntentUri();
        resp.pspProvider = tx.getPspProvider();
        resp.paymentSessionId = tx.getPspPaymentSessionId();
        resp.gatewayConfigured = cashfreeGateway.isConfigured();
        resp.amountInr = tx.getAmount();
        resp.currency = tx.getCurrency();
        resp.paymentNotice = cashfreeGateway.isConfigured()
                ? "Pay via UPI app and click 'Check Payment Status'. Payment is confirmed directly by Cashfree."
                : "Pay to VOLTRA's platform UPI ID, then submit your 12-digit UTR for independent verification.";
        return resp;
    }

    private String buildPlatformUpiUri(Long bookingId, String merchantOrderId, BigDecimal grossAmount) {
        String note = "VOLTRA Booking #" + bookingId + " (" + merchantOrderId + ")";
        return "upi://pay?pa=" + encodeUri(merchantUpiVpa)
                + "&pn=" + encodeUri(merchantPayeeName)
                + "&am=" + grossAmount.toPlainString()
                + "&cu=INR"
                + "&tr=" + encodeUri(merchantOrderId)
                + "&tn=" + encodeUri(note);
    }

    private String encodeUri(String val) {
        return URLEncoder.encode(val, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private String generateSixDigitOtp() {
        return String.format("%06d", secureRandom.nextInt(1_000_000));
    }

    private void verifyDriverOwnership(User driver, Booking b) {
        if (b.getDriver() == null || !b.getDriver().getId().equals(driver.getId())) {
            throw new AccessDeniedException("Unauthorized: You can only manage your own bookings.");
        }
    }

    private void verifyHostOwnership(User host, ChargerStation s) {
        if (s.getHost() == null || !s.getHost().getId().equals(host.getId())) {
            throw new AccessDeniedException("Unauthorized: You can only manage chargers owned by your account.");
        }
    }

    public StationDto toStationDto(ChargerStation s, boolean includePrivateHostFields) {
        LocalDateTime now = nowIst();
        long activeNow = bookingRepo.countOverlappingBookings(
                s.getId(), now, now.plusMinutes(1), BLOCKING_STATUSES
        );
        int freeBays = Math.max(0, s.getTotalBays() - (int) activeNow);

        StationDto dto = new StationDto();
        dto.id = s.getId();
        dto.hostId = s.getHost() != null ? s.getHost().getId() : null;
        dto.name = s.getName();
        dto.hostName = s.getHostName();
        dto.hostPhone = includePrivateHostFields ? s.getHostPhone() : null;
        dto.hostKycVerified = s.getHost() != null && s.getHost().getKycStatus() == KycStatus.VERIFIED;
        dto.address = s.getAddress();
        dto.city = s.getCity();
        dto.latitude = s.getLatitude();
        dto.longitude = s.getLongitude();
        dto.category = s.getCategory();
        dto.connectorType = s.getConnectorType();
        dto.powerKw = s.getPowerKw();
        dto.speedTier = s.getPowerKw() >= 30.0 ? "DC Fast" : (s.getPowerKw() >= 11.0 ? "AC Fast" : "AC Standard");
        dto.pricePerHour = s.getPricePerHour();
        dto.pricePerKwh = s.getPricePerKwh();
        dto.totalBays = s.getTotalBays();
        dto.availableBays = freeBays;
        dto.online = s.getOnline();
        dto.relayActive = s.getRelayActive();
        dto.suspended = Boolean.TRUE.equals(s.getSuspended());
        dto.approvalStatus = s.getApprovalStatus();
        dto.verified = s.getApprovalStatus() == StationApprovalStatus.APPROVED && !Boolean.TRUE.equals(s.getSuspended());
        dto.ownershipVerified = Boolean.TRUE.equals(s.getOwnershipVerified());
        dto.ownershipProofType = includePrivateHostFields ? s.getOwnershipProofType() : null;
        dto.ownershipDocRef = includePrivateHostFields ? s.getOwnershipDocRef() : null;
        dto.photoUrl = sanitizePhotoUrl(s.getPhotoUrl(), s.getCategory());
        dto.averageRating = s.getAverageRating();
        dto.reviewCount = s.getReviewCount();
        dto.nextFreeTime = Boolean.TRUE.equals(s.getSuspended())
                ? "Suspended"
                : (!Boolean.TRUE.equals(s.getOnline()) ? "Offline" : (freeBays > 0 ? "Available Now" : "All Bays Busy"));
        dto.bookedSlotsPreview = s.getBookedSlotsPreview();
        return dto;
    }

    public BookingDto toBookingDto(Booking b) {
        BookingDto dto = new BookingDto();
        dto.id = b.getId();
        dto.chargerId = b.getCharger().getId();
        dto.chargerName = b.getCharger().getName();
        dto.chargerAddress = b.getCharger().getAddress();
        dto.chargerCity = b.getCharger().getCity();
        dto.chargerLat = b.getCharger().getLatitude();
        dto.chargerLng = b.getCharger().getLongitude();
        dto.connectorType = b.getCharger().getConnectorType();
        dto.powerKw = b.getCharger().getPowerKw();
        dto.pricePerHour = b.getCharger().getPricePerHour();
        dto.pricePerKwh = b.getCharger().getPricePerKwh();
        dto.category = b.getCharger().getCategory();
        dto.chargerPhotoUrl = sanitizePhotoUrl(b.getCharger().getPhotoUrl(), b.getCharger().getCategory());
        dto.driverId = b.getDriver().getId();
        dto.driverName = b.getDriver().getFullName();
        dto.driverVehicle = (b.getDriver().getVehicleModel() != null ? b.getDriver().getVehicleModel() : "EV")
                + (b.getDriver().getVehiclePlate() != null ? " (" + b.getDriver().getVehiclePlate() + ")" : "");
        dto.startTime = b.getStartTime();
        dto.endTime = b.getEndTime();
        dto.durationHours = b.getDurationHours();
        dto.estimatedKwh = b.getEstimatedKwh();
        dto.meterStartKwh = b.getMeterStartKwh();
        dto.meterEndKwh = b.getMeterEndKwh();
        dto.actualKwh = b.getActualKwh();
        dto.grossAmount = b.getGrossAmount();
        dto.finalBilledAmount = b.getFinalBilledAmount();
        dto.platformCommission = b.getPlatformCommission();
        dto.hostNetAmount = b.getHostNetAmount();
        dto.status = b.getStatus();
        dto.paymentStatus = b.getPaymentStatus();
        dto.razorpayOrderId = b.getRazorpayOrderId();
        dto.razorpayPaymentId = b.getRazorpayPaymentId();
        dto.razorpayRefundId = b.getRazorpayRefundId();
        dto.refundStatus = b.getRefundStatus();
        dto.refundReference = b.getRefundReference();
        dto.paymentVerifiedAt = b.getPaymentVerifiedAt();
        dto.otpExpiresAt = b.getOtpExpiresAt();
        dto.otpActive = b.getOtpHash() != null && b.getOtpExpiresAt() != null && nowIst().isBefore(b.getOtpExpiresAt());
        dto.reviewed = b.getReviewed();
        dto.pinVerifiedBy = b.getPinVerifiedBy();
        dto.cancellationReason = b.getCancellationReason();

        boolean contactAllowed = b.getStatus() == BookingStatus.CONFIRMED || b.getStatus() == BookingStatus.CHARGING;
        if (contactAllowed) {
            dto.hostPhone = b.getCharger().getHostPhone();
            dto.driverPhone = b.getDriver().getPhone();
            dto.contactProcedure = "Arrive within 15 mins of slot start. Share your 6-digit PIN with the Host or Charger keypad to activate power.";
        }
        return dto;
    }

    private LedgerEntryDto toLedgerDto(LedgerEntry l) {
        LedgerEntryDto dto = new LedgerEntryDto();
        dto.id = l.getId();
        dto.bookingId = l.getBooking() != null ? l.getBooking().getId() : null;
        dto.driverId = l.getDriverId();
        dto.hostId = l.getHostId();
        dto.gatewayOrderId = l.getGatewayOrderId();
        dto.gatewayPaymentId = l.getGatewayPaymentId();
        dto.gatewayRefundId = l.getGatewayRefundId();
        dto.grossAmount = l.getGrossAmount();
        dto.platformFee = l.getPlatformFee();
        dto.hostNetAmount = l.getHostNetAmount();
        dto.status = l.getStatus();
        dto.entryNote = l.getEntryNote();
        dto.createdAt = l.getCreatedAt();
        return dto;
    }

    private HostPayoutDto toHostPayoutDto(HostPayout p) {
        HostPayoutDto dto = new HostPayoutDto();
        dto.id = p.getId();
        if (p.getHost() != null) {
            dto.hostId = p.getHost().getId();
            dto.hostName = p.getHost().getFullName();
        }
        dto.amount = p.getAmount();
        dto.payoutUpi = p.getPayoutUpi();
        dto.status = p.getStatus();
        dto.referenceCode = p.getReferenceCode();
        dto.settlementUtr = p.getSettlementUtr();
        dto.rejectionReason = p.getRejectionReason();
        dto.requestedAt = p.getRequestedAt();
        dto.processedAt = p.getProcessedAt();
        return dto;
    }

    private PaymentTransactionDto toPaymentTxDto(PaymentTransaction tx) {
        PaymentTransactionDto dto = new PaymentTransactionDto();
        dto.id = tx.getId();
        if (tx.getBooking() != null) {
            dto.bookingId = tx.getBooking().getId();
            if (tx.getBooking().getCharger() != null) dto.chargerName = tx.getBooking().getCharger().getName();
            if (tx.getBooking().getDriver() != null) dto.driverName = tx.getBooking().getDriver().getFullName();
        }
        dto.driverId = tx.getDriverId();
        dto.hostId = tx.getHostId();
        dto.merchantOrderId = tx.getMerchantOrderId();
        dto.pspOrderId = tx.getPspOrderId();
        dto.pspPaymentId = tx.getPspPaymentId();
        dto.bankReferenceUtr = tx.getBankReferenceUtr();
        dto.claimedUtr = tx.getClaimedUtr();
        dto.expectedPayeeVpa = tx.getExpectedPayeeVpa();
        dto.amount = tx.getAmount();
        dto.currency = tx.getCurrency();
        dto.status = tx.getStatus();
        dto.pspProvider = tx.getPspProvider();
        dto.verificationSource = tx.getVerificationSource();
        dto.failureReason = tx.getFailureReason();
        dto.upiIntentUri = tx.getUpiIntentUri();
        dto.verifiedAt = tx.getVerifiedAt();
        dto.createdAt = tx.getCreatedAt();
        return dto;
    }

    private ChargerReportDto toReportDto(ChargerReport r) {
        ChargerReportDto dto = new ChargerReportDto();
        dto.id = r.getId();
        if (r.getCharger() != null) {
            dto.chargerId = r.getCharger().getId();
            dto.chargerName = r.getCharger().getName();
        }
        if (r.getReporter() != null) {
            dto.reporterId = r.getReporter().getId();
            dto.reporterName = r.getReporter().getFullName();
        }
        dto.bookingId = r.getBookingId();
        dto.reason = r.getReason();
        dto.description = r.getDescription();
        dto.status = r.getStatus();
        dto.adminNotes = r.getAdminNotes();
        dto.createdAt = r.getCreatedAt();
        dto.resolvedAt = r.getResolvedAt();
        return dto;
    }

    private ReviewDto toReviewDto(Review r) {
        ReviewDto dto = new ReviewDto();
        dto.id = r.getId();
        dto.driverName = r.getDriverName();
        dto.vehicleModel = r.getVehicleModel();
        dto.rating = r.getRating();
        dto.comment = r.getComment();
        dto.verifiedSession = Boolean.TRUE.equals(r.getVerifiedSession());
        dto.createdAt = r.getCreatedAt();
        return dto;
    }
}
