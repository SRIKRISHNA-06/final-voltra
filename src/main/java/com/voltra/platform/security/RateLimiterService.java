package com.voltra.platform.security;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RateLimiterService {
    private static final int MAX_BUCKETS = 10_000;

    private final Map<String, Bucket> loginBuckets = new ConcurrentHashMap<>();
    private final Map<String, Bucket> otpBuckets = new ConcurrentHashMap<>();
    private final Map<String, Bucket> actionBuckets = new ConcurrentHashMap<>();

    // 5 login/register attempts per minute per IP
    public boolean allowAuthAttempt(String clientIp) {
        return consume(loginBuckets, clientIp, 5, Duration.ofMinutes(1));
    }

    // 5 OTP operations per 5 minutes per user/booking
    public boolean allowOtpAttempt(String userKey) {
        return consume(otpBuckets, userKey, 5, Duration.ofMinutes(5));
    }

    // 10 sensitive actions (UTR claims / reports / syncs) per minute per user
    public boolean allowSensitiveAction(String userKey) {
        return consume(actionBuckets, userKey, 10, Duration.ofMinutes(1));
    }

    private boolean consume(Map<String, Bucket> map, String key, int capacity, Duration period) {
        if (map.size() >= MAX_BUCKETS && !map.containsKey(key)) {
            map.clear();
        }
        Bucket bucket = map.computeIfAbsent(key, k ->
                Bucket.builder()
                        .addLimit(Bandwidth.builder()
                                .capacity(capacity)
                                .refillIntervally(capacity, period)
                                .build())
                        .build()
        );
        return bucket.tryConsume(1);
    }
}
