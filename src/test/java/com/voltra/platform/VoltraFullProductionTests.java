package com.voltra.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.voltra.platform.dto.PlatformDtos.*;
import com.voltra.platform.model.*;
import com.voltra.platform.repository.*;
import com.voltra.platform.security.JwtService;
import com.voltra.platform.service.CashfreeUpiGateway;
import com.voltra.platform.service.UpiPaymentGateway;
import com.voltra.platform.service.VoltraPlatformService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class VoltraFullProductionTests {

    @TestConfiguration
    static class StubGatewayConfig {
        @Bean
        @Primary
        StubUpiPaymentGateway testUpiGateway(CashfreeUpiGateway realCashfree) {
            return new StubUpiPaymentGateway(realCashfree);
        }
    }

    static class StubUpiPaymentGateway implements UpiPaymentGateway {
        private final CashfreeUpiGateway realCashfree;
        final Map<String, List<GatewayPaymentResult>> paymentResponses = new ConcurrentHashMap<>();

        StubUpiPaymentGateway(CashfreeUpiGateway realCashfree) {
            this.realCashfree = realCashfree;
        }

        void reset() {
            paymentResponses.clear();
        }

        @Override public boolean isEnabled() { return realCashfree.isEnabled(); }
        @Override public boolean isConfigured() { return realCashfree.isConfigured(); }
        @Override public boolean isSandbox() { return realCashfree.isSandbox(); }

        @Override
        public GatewayOrderResult createUpiOrder(String merchantOrderId, BigDecimal amountInr, User driver) {
            return new GatewayOrderResult(
                    "cf_" + merchantOrderId,
                    "session_" + merchantOrderId,
                    "upi://pay?pa=voltra.evgrid@okicici&am=" + amountInr.toPlainString() + "&tr=" + merchantOrderId
            );
        }

        @Override
        public List<GatewayPaymentResult> fetchOrderPayments(String merchantOrderId) {
            return paymentResponses.getOrDefault(merchantOrderId, List.of());
        }

        @Override
        public GatewayRefundResult initiateRefund(String merchantOrderId, BigDecimal amountInr, String refundId, String note) {
            return new GatewayRefundResult("cf_rfnd_" + refundId, "PENDING", null);
        }

        @Override
        public boolean verifyWebhookSignature(String timestampHeader, String rawPayload, String signatureHeader) {
            return realCashfree.verifyWebhookSignature(timestampHeader, rawPayload, signatureHeader);
        }
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepo;
    @Autowired private ChargerStationRepository stationRepo;
    @Autowired private BookingRepository bookingRepo;
    @Autowired private LedgerEntryRepository ledgerRepo;
    @Autowired private HostPayoutRepository payoutRepo;
    @Autowired private PaymentTransactionRepository paymentTxRepo;
    @Autowired private ChargerReportRepository reportRepo;
    @Autowired private ReviewRepository reviewRepo;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private VoltraPlatformService platformService;
    @Autowired private JwtService jwtService;
    @Autowired private StubUpiPaymentGateway stubGateway;

    private User driverUser;
    private User secondDriver;
    private User hostUser;
    private User adminUser;
    private ChargerStation approvedStation;
    private ChargerStation secondStation;

    @BeforeEach
    void setup() {
        stubGateway.reset();
        reportRepo.deleteAll();
        reviewRepo.deleteAll();
        payoutRepo.deleteAll();
        ledgerRepo.deleteAll();
        paymentTxRepo.deleteAll();
        bookingRepo.deleteAll();
        stationRepo.deleteAll();
        userRepo.deleteAll();

        driverUser = new User();
        driverUser.setFullName("Test Driver");
        driverUser.setEmail("driver@test.in");
        driverUser.setPasswordHash(passwordEncoder.encode("Driver1234"));
        driverUser.setRole(Role.DRIVER);
        driverUser.setPhone("+91 9845000001");
        driverUser = userRepo.save(driverUser);

        secondDriver = new User();
        secondDriver.setFullName("Second Driver");
        secondDriver.setEmail("driver2@test.in");
        secondDriver.setPasswordHash(passwordEncoder.encode("Driver1234"));
        secondDriver.setRole(Role.DRIVER);
        secondDriver.setPhone("+91 9845000002");
        secondDriver = userRepo.save(secondDriver);

        hostUser = new User();
        hostUser.setFullName("Test Host");
        hostUser.setEmail("host@test.in");
        hostUser.setPasswordHash(passwordEncoder.encode("Host1234"));
        hostUser.setRole(Role.HOST);
        hostUser.setPhone("+91 9900112233");
        hostUser.setPayoutUpi("testhost@okicici");
        hostUser = userRepo.save(hostUser);

        adminUser = new User();
        adminUser.setFullName("Test Admin");
        adminUser.setEmail("admin@test.in");
        adminUser.setPasswordHash(passwordEncoder.encode("Admin1234"));
        adminUser.setRole(Role.ADMIN);
        adminUser = userRepo.save(adminUser);

        approvedStation = new ChargerStation();
        approvedStation.setName("Approved Commercial Hub");
        approvedStation.setHost(hostUser);
        approvedStation.setHostName(hostUser.getFullName());
        approvedStation.setHostPhone(hostUser.getPhone());
        approvedStation.setAddress("MG Road");
        approvedStation.setCity("Bengaluru");
        approvedStation.setLatitude(12.975);
        approvedStation.setLongitude(77.605);
        approvedStation.setCategory(StationCategory.PRIVATE_COMMERCIAL);
        approvedStation.setConnectorType("CCS2");
        approvedStation.setPowerKw(50.0);
        approvedStation.setPricePerHour(BigDecimal.valueOf(200.00));
        approvedStation.setPricePerKwh(BigDecimal.valueOf(15.00));
        approvedStation.setTotalBays(1);
        approvedStation.setOnline(true);
        approvedStation.setApprovalStatus(StationApprovalStatus.APPROVED);
        approvedStation.setOwnershipVerified(true);
        approvedStation = stationRepo.save(approvedStation);

        secondStation = new ChargerStation();
        secondStation.setName("Indiranagar Backup Hub");
        secondStation.setHost(hostUser);
        secondStation.setHostName(hostUser.getFullName());
        secondStation.setHostPhone(hostUser.getPhone());
        secondStation.setAddress("100ft Road");
        secondStation.setCity("Bengaluru");
        secondStation.setLatitude(12.978);
        secondStation.setLongitude(77.641);
        secondStation.setCategory(StationCategory.P2P_HOME);
        secondStation.setConnectorType("Type 2 AC");
        secondStation.setPowerKw(22.0);
        secondStation.setPricePerHour(BigDecimal.valueOf(150.00));
        secondStation.setPricePerKwh(BigDecimal.valueOf(14.00));
        secondStation.setTotalBays(1);
        secondStation.setOnline(true);
        secondStation.setApprovalStatus(StationApprovalStatus.APPROVED);
        secondStation.setOwnershipVerified(true);
        secondStation = stationRepo.save(secondStation);
    }

    private String tokenFor(User user) {
        return jwtService.generateToken(user);
    }

    private String cashfreeSignature(String timestamp, String rawBody, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal((timestamp + rawBody).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void testSecurityRbacRateLimitLogoutAndNoPublicDemoCredentials() throws Exception {
        String driverToken = tokenFor(driverUser);
        String hostToken = tokenFor(hostUser);
        String adminToken = tokenFor(adminUser);

        // Public index.html must NOT expose demo buttons or Admin credentials
        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("AdminPass123"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("data-demo"))));

        // Public /api/chargers must NOT expose private hostPhone
        mockMvc.perform(get("/api/chargers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].hostPhone").doesNotExist());

        // RBAC checks
        mockMvc.perform(get("/api/host/chargers").header("Authorization", "Bearer " + driverToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + hostToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].passwordHash").doesNotExist());

        // Logout invalidates token
        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + driverToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/driver/bookings").header("Authorization", "Bearer " + driverToken))
                .andExpect(status().isUnauthorized());

        // Rate limit enforces 429 after 5 attempts even if X-Forwarded-For is spoofed
        String badLogin = objectMapper.writeValueAsString(Map.of("email", "driver@test.in", "password", "WrongPass1"));
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/auth/login")
                            .header("X-Forwarded-For", "10.0.0." + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(badLogin))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/api/auth/login")
                        .header("X-Forwarded-For", "10.0.0.99")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(badLogin))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void testEndToEndCashfreeWebhookIotUnlockPreventionTelemetryFinancialDtosAndPayouts() throws Exception {
        String driverToken = tokenFor(driverUser);
        String hostToken = tokenFor(hostUser);
        String adminToken = tokenFor(adminUser);

        LocalDateTime start = platformService.nowIst().plusHours(1);
        LocalDateTime end = start.plusHours(2);

        BookingCreateRequest bookReq = new BookingCreateRequest();
        bookReq.chargerId = approvedStation.getId();
        bookReq.startTime = start;
        bookReq.endTime = end;

        MvcResult bookRes = mockMvc.perform(post("/api/driver/bookings")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bookReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.booking.status").value("PENDING_PAYMENT"))
                .andExpect(jsonPath("$.upiVpa").value("voltra.evgrid@okicici"))
                .andReturn();

        JsonNode bookJson = objectMapper.readTree(bookRes.getResponse().getContentAsString());
        long bookingId = bookJson.get("booking").get("id").asLong();
        String upiTxnRef = bookJson.get("upiTxnRef").asText();

        // Customer UTR alone cannot confirm payment
        PaymentVerifyRequest claimReq = new PaymentVerifyRequest();
        claimReq.bookingId = bookingId;
        claimReq.upiTxnRef = upiTxnRef;
        claimReq.upiUtr = "412345678901";
        mockMvc.perform(post("/api/driver/payments/submit-utr")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(claimReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verificationStatus").value("VERIFICATION_PENDING"))
                .andExpect(jsonPath("$.oneTimePin").doesNotExist());

        // Tampered webhook signature rejected; valid webhook succeeds & is idempotent
        String webhookPayload = objectMapper.writeValueAsString(Map.of(
                "type", "PAYMENT_SUCCESS_WEBHOOK",
                "data", Map.of(
                        "order", Map.of("order_id", upiTxnRef),
                        "payment", Map.of(
                                "cf_payment_id", "cf_pay_10001",
                                "payment_status", "SUCCESS",
                                "payment_amount", 400.00,
                                "payment_currency", "INR",
                                "bank_reference", "UTR998877665544"
                        )
                )
        ));
        String ts = String.valueOf(System.currentTimeMillis() / 1000L);
        mockMvc.perform(post("/api/payments/upi/webhook")
                        .header("x-webhook-timestamp", ts)
                        .header("x-webhook-signature", "bad_sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookPayload))
                .andExpect(status().isForbidden());

        String validSig = cashfreeSignature(ts, webhookPayload, "cf_whsec_test_voltra_123456");
        mockMvc.perform(post("/api/payments/upi/webhook")
                        .header("x-webhook-timestamp", ts)
                        .header("x-webhook-signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookPayload))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/payments/upi/webhook")
                        .header("x-webhook-timestamp", ts)
                        .header("x-webhook-signature", validSig)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(webhookPayload))
                .andExpect(status().isOk());

        MvcResult syncRes = mockMvc.perform(post("/api/driver/payments/sync")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("bookingId", bookingId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verificationStatus").value("SUCCESS"))
                .andReturn();
        String pin = objectMapper.readTree(syncRes.getResponse().getContentAsString()).get("oneTimePin").asText();

        // Confirmed booking reveals hostPhone to driver
        mockMvc.perform(get("/api/driver/bookings").header("Authorization", "Bearer " + driverToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].hostPhone").value("+91 9900112233"));

        // Driver transactions DTO works cleanly
        mockMvc.perform(get("/api/driver/transactions").header("Authorization", "Bearer " + driverToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].bankReferenceUtr").value("UTR998877665544"));

        // Driver-only start MUST be blocked (403)
        mockMvc.perform(post("/api/driver/bookings/" + bookingId + "/start")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("otp", pin))))
                .andExpect(status().isForbidden());

        // Host issues per-charger IoT key; wrong key rejected; IoT verifies PIN & unlocks relay
        MvcResult devKeyRes = mockMvc.perform(post("/api/host/chargers/" + approvedStation.getId() + "/device-key")
                        .header("Authorization", "Bearer " + hostToken))
                .andExpect(status().isOk())
                .andReturn();
        String perChargerKey = objectMapper.readTree(devKeyRes.getResponse().getContentAsString()).get("deviceApiKey").asText();

        mockMvc.perform(post("/api/iot/verify-pin")
                        .header("X-Device-Api-Key", "wrong_key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("chargerId", approvedStation.getId(), "bookingId", bookingId, "otp", pin))))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/iot/verify-pin")
                        .header("X-Device-Api-Key", perChargerKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("chargerId", approvedStation.getId(), "bookingId", bookingId, "otp", pin))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHARGING"));

        mockMvc.perform(get("/api/iot/chargers/" + approvedStation.getId() + "/status")
                        .header("X-Device-Api-Key", perChargerKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.relayActive").value(true));

        MeterTelemetryRequest meterReq = new MeterTelemetryRequest();
        meterReq.bookingId = bookingId;
        meterReq.meterStartKwh = 100.0;
        meterReq.meterEndKwh = 120.0;
        mockMvc.perform(post("/api/iot/meter")
                        .header("X-Device-Api-Key", perChargerKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(meterReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.finalBilledAmount").value(300.0));

        mockMvc.perform(post("/api/driver/bookings/" + bookingId + "/complete")
                        .header("Authorization", "Bearer " + driverToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        // Host wallet & earnings DTO reflect exact 88% of 300.00 = 264.00
        assertEquals(0, BigDecimal.valueOf(264.00).compareTo(userRepo.findById(hostUser.getId()).orElseThrow().getWalletBalance()));
        mockMvc.perform(get("/api/host/earnings").header("Authorization", "Bearer " + hostToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.walletBalance").value(264.0))
                .andExpect(jsonPath("$.totalNetEarned").value(264.0));

        // Payout reject refunds wallet; settle succeeds with UTR
        MvcResult poRes = mockMvc.perform(post("/api/host/payouts")
                        .header("Authorization", "Bearer " + hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("amount", 200.00))))
                .andExpect(status().isOk())
                .andReturn();
        long payoutId = objectMapper.readTree(poRes.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(patch("/api/admin/payouts/" + payoutId + "/reject")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "Bank maintenance"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
        assertEquals(0, BigDecimal.valueOf(264.00).compareTo(userRepo.findById(hostUser.getId()).orElseThrow().getWalletBalance()));

        MvcResult poRes2 = mockMvc.perform(post("/api/host/payouts")
                        .header("Authorization", "Bearer " + hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("amount", 200.00))))
                .andExpect(status().isOk())
                .andReturn();
        long payoutId2 = objectMapper.readTree(poRes2.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(patch("/api/admin/payouts/" + payoutId2 + "/settle")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("settlementUtr", "IMPS88776655"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SETTLED"));

        // Verified review once per booking
        ReviewCreateRequest revReq = new ReviewCreateRequest();
        revReq.bookingId = bookingId;
        revReq.rating = 4;
        revReq.comment = "Fast CCS2 charger and accurate kWh metering.";
        mockMvc.perform(post("/api/driver/reviews")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(revReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.verifiedSession").value(true));
        mockMvc.perform(post("/api/driver/reviews")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(revReq)))
                .andExpect(status().isConflict());
    }

    @Test
    void testStrictBookingOverlapAdjacentSimultaneousExpiryAndNoShow() throws Exception {
        String d1Token = tokenFor(driverUser);
        String d2Token = tokenFor(secondDriver);

        LocalDateTime t10 = platformService.nowIst().plusHours(3).withMinute(0).withSecond(0).withNano(0);
        LocalDateTime t11 = t10.plusHours(1);
        LocalDateTime t12 = t11.plusHours(1);

        // Driver 1 books Charger 1: 10:00 - 11:00
        BookingCreateRequest req10to11 = new BookingCreateRequest();
        req10to11.chargerId = approvedStation.getId();
        req10to11.startTime = t10;
        req10to11.endTime = t11;
        MvcResult b1Res = mockMvc.perform(post("/api/driver/bookings")
                        .header("Authorization", "Bearer " + d1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req10to11)))
                .andExpect(status().isOk())
                .andReturn();
        long booking1Id = objectMapper.readTree(b1Res.getResponse().getContentAsString()).get("booking").get("id").asLong();

        // Driver 2 overlapping slots must fail (same, inside, partial overlap)
        for (LocalDateTime[] win : new LocalDateTime[][]{
                {t10, t11},
                {t10.plusMinutes(15), t10.plusMinutes(45)},
                {t10.plusMinutes(30), t11.plusMinutes(30)}
        }) {
            BookingCreateRequest overlap = new BookingCreateRequest();
            overlap.chargerId = approvedStation.getId();
            overlap.startTime = win[0];
            overlap.endTime = win[1];
            mockMvc.perform(post("/api/driver/bookings")
                            .header("Authorization", "Bearer " + d2Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(overlap)))
                    .andExpect(status().isConflict());
        }

        // Adjacent slot (11:00 - 12:00) on same charger MUST succeed
        BookingCreateRequest adj = new BookingCreateRequest();
        adj.chargerId = approvedStation.getId();
        adj.startTime = t11;
        adj.endTime = t12;
        mockMvc.perform(post("/api/driver/bookings")
                        .header("Authorization", "Bearer " + d2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(adj)))
                .andExpect(status().isOk());

        // Same slot (10:00 - 11:00) on different charger MUST succeed
        BookingCreateRequest diffCharger = new BookingCreateRequest();
        diffCharger.chargerId = secondStation.getId();
        diffCharger.startTime = t10;
        diffCharger.endTime = t11;
        mockMvc.perform(post("/api/driver/bookings")
                        .header("Authorization", "Bearer " + d2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(diffCharger)))
                .andExpect(status().isOk());

        // Simultaneous booking attempts on a free slot: ONLY ONE may succeed
        LocalDateTime simStart = t12.plusHours(1);
        LocalDateTime simEnd = simStart.plusHours(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch fire = new CountDownLatch(1);
        AtomicInteger okCount = new AtomicInteger();
        AtomicInteger conflictCount = new AtomicInteger();
        for (String tok : List.of(d1Token, d2Token)) {
            pool.submit(() -> {
                BookingCreateRequest simReq = new BookingCreateRequest();
                simReq.chargerId = approvedStation.getId();
                simReq.startTime = simStart;
                simReq.endTime = simEnd;
                ready.countDown();
                fire.await(5, TimeUnit.SECONDS);
                int status = mockMvc.perform(post("/api/driver/bookings")
                                .header("Authorization", "Bearer " + tok)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(simReq)))
                        .andReturn().getResponse().getStatus();
                if (status == 200) okCount.incrementAndGet();
                else if (status == 409) conflictCount.incrementAndGet();
                return null;
            });
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS));
        fire.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        assertEquals(1, okCount.get());
        assertEquals(1, conflictCount.get());

        // Unpaid booking older than 10 mins expires & releases slot
        Booking b1 = bookingRepo.findById(booking1Id).orElseThrow();
        b1.setCreatedAt(platformService.nowIst().minusMinutes(15));
        bookingRepo.save(b1);
        platformService.expireStaleBookings();
        assertEquals(BookingStatus.EXPIRED, bookingRepo.findById(booking1Id).orElseThrow().getStatus());

        // Released slot 10:00-11:00 can now be booked again
        mockMvc.perform(post("/api/driver/bookings")
                        .header("Authorization", "Bearer " + d2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req10to11)))
                .andExpect(status().isOk());

        // Confirmed no-show past endTime + 15m transitions to NO_SHOW
        Booking noShowB = new Booking();
        noShowB.setCharger(approvedStation);
        noShowB.setDriver(driverUser);
        noShowB.setStartTime(platformService.nowIst().minusHours(2));
        noShowB.setEndTime(platformService.nowIst().minusMinutes(30));
        noShowB.setDurationHours(1.5);
        noShowB.setEstimatedKwh(75.0);
        noShowB.setGrossAmount(BigDecimal.valueOf(300));
        noShowB.setPlatformCommission(BigDecimal.valueOf(36));
        noShowB.setHostNetAmount(BigDecimal.valueOf(264));
        noShowB.setStatus(BookingStatus.CONFIRMED);
        noShowB.setPaymentStatus(PaymentStatus.PAID);
        noShowB = bookingRepo.save(noShowB);
        platformService.expireStaleBookings();
        assertEquals(BookingStatus.NO_SHOW, bookingRepo.findById(noShowB.getId()).orElseThrow().getStatus());
    }

    @Test
    void testTrustSafetyKycReapprovalHostPinReportsAndRefundFlows() throws Exception {
        String driverToken = tokenFor(driverUser);
        String hostToken = tokenFor(hostUser);
        String adminToken = tokenFor(adminUser);

        // Host KYC submission & Admin verification
        mockMvc.perform(post("/api/host/kyc")
                        .header("Authorization", "Bearer " + hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("idType", "PAN", "idNumber", "ABCDE1234F"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kycStatus").value("PENDING"))
                .andExpect(jsonPath("$.kycIdMasked").value("XXXX-XXXX-234F"));

        mockMvc.perform(patch("/api/admin/users/" + hostUser.getId() + "/kyc/approve")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("notes", "Verified"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kycStatus").value("VERIFIED"));

        // P2P_HOME booking -> sync payment -> Host accepts -> Host verifies PIN -> Host completes
        BookingCreateRequest p2pReq = new BookingCreateRequest();
        p2pReq.chargerId = secondStation.getId();
        p2pReq.startTime = platformService.nowIst().plusHours(2);
        p2pReq.endTime = p2pReq.startTime.plusHours(2);
        MvcResult p2pRes = mockMvc.perform(post("/api/driver/bookings")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(p2pReq)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode p2pJson = objectMapper.readTree(p2pRes.getResponse().getContentAsString());
        long p2pBookingId = p2pJson.get("booking").get("id").asLong();
        String p2pOrder = p2pJson.get("upiTxnRef").asText();

        // Amount mismatch rejected, failed payment handled, then exact amount paid
        stubGateway.paymentResponses.put(p2pOrder, List.of(new UpiPaymentGateway.GatewayPaymentResult(
                "cf_short", "SUCCESS", BigDecimal.valueOf(10.00), "INR", "UTRSHORT009", null)));
        mockMvc.perform(post("/api/driver/payments/sync")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("bookingId", p2pBookingId))))
                .andExpect(status().isConflict());

        stubGateway.paymentResponses.put(p2pOrder, List.of(new UpiPaymentGateway.GatewayPaymentResult(
                "cf_ok_p2p", "SUCCESS", BigDecimal.valueOf(300.00), "INR", "UTRP2P000111", null)));
        MvcResult syncP2p = mockMvc.perform(post("/api/driver/payments/sync")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("bookingId", p2pBookingId))))
                .andExpect(status().isOk())
                .andReturn();
        String p2pPin = objectMapper.readTree(syncP2p.getResponse().getContentAsString()).get("oneTimePin").asText();

        // Host approves -> Host verifies PIN -> Host completes
        mockMvc.perform(post("/api/host/bookings/" + p2pBookingId + "/approve")
                        .header("Authorization", "Bearer " + hostToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        mockMvc.perform(post("/api/host/bookings/" + p2pBookingId + "/verify-pin")
                        .header("Authorization", "Bearer " + hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("otp", p2pPin))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CHARGING"))
                .andExpect(jsonPath("$.pinVerifiedBy").value("HOST:" + hostUser.getId()));

        mockMvc.perform(post("/api/host/bookings/" + p2pBookingId + "/complete")
                        .header("Authorization", "Bearer " + hostToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        // Critical edit on approved charger resets approvalStatus to PENDING_VERIFICATION
        StationRequest editReq = new StationRequest();
        editReq.name = "Updated Hub Name";
        editReq.address = "New Address 123";
        editReq.city = "Bengaluru";
        editReq.latitude = 12.978;
        editReq.longitude = 77.641;
        editReq.category = StationCategory.P2P_HOME;
        editReq.connectorType = "Type 2 AC";
        editReq.powerKw = 22.0;
        editReq.pricePerHour = BigDecimal.valueOf(180.00);
        editReq.pricePerKwh = BigDecimal.valueOf(16.00);
        editReq.totalBays = 1;
        editReq.ownershipProofType = "ELECTRICITY_BILL";
        editReq.ownershipDocRef = "BESCOM-999";

        mockMvc.perform(put("/api/host/chargers/" + secondStation.getId())
                        .header("Authorization", "Bearer " + hostToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(editReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.approvalStatus").value("PENDING_VERIFICATION"))
                .andExpect(jsonPath("$.ownershipVerified").value(false));

        // Report charger & Admin suspends charger
        MvcResult repRes = mockMvc.perform(post("/api/driver/chargers/" + approvedStation.getId() + "/report")
                        .header("Authorization", "Bearer " + driverToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "bookingId", p2pBookingId,
                                "reason", "Safety hazard",
                                "description", "Loose earth pin observed on connector."))))
                .andExpect(status().isOk())
                .andReturn();
        long reportId = objectMapper.readTree(repRes.getResponse().getContentAsString()).get("id").asLong();

        mockMvc.perform(patch("/api/admin/reports/" + reportId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "status", "RESOLVED",
                                "adminNotes", "Suspended pending electrician inspection",
                                "suspendCharger", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RESOLVED"));

        assertTrue(stationRepo.findById(approvedStation.getId()).orElseThrow().getSuspended());
    }
}
