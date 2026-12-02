package com.voltra.platform.security;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class TokenBlacklistService {
    private static final String PREFIX = "voltra:jwt:blacklist:";

    private final StringRedisTemplate redisTemplate;
    private final boolean redisEnabled;
    private final Map<String, Long> localFallback = new ConcurrentHashMap<>();

    public TokenBlacklistService(@Autowired(required = false) StringRedisTemplate redisTemplate,
                                 @Value("${voltra.redis.enabled:false}") boolean redisEnabled) {
        this.redisTemplate = redisTemplate;
        this.redisEnabled = redisEnabled;
    }

    public void revokeToken(String token, long expiryEpochMs) {
        long ttlMs = expiryEpochMs - System.currentTimeMillis();
        if (ttlMs <= 0) return;
        String digest = sha256(token);

        if (redisEnabled && redisTemplate != null) {
            try {
                redisTemplate.opsForValue().set(PREFIX + digest, "revoked", Duration.ofMillis(ttlMs));
                return;
            } catch (Exception ignored) {
                // Fall back to local memory if Redis is momentarily unavailable
            }
        }
        localFallback.put(digest, expiryEpochMs);
        long now = System.currentTimeMillis();
        localFallback.entrySet().removeIf(e -> e.getValue() < now);
    }

    public boolean isRevoked(String token) {
        String digest = sha256(token);
        if (redisEnabled && redisTemplate != null) {
            try {
                if (Boolean.TRUE.equals(redisTemplate.hasKey(PREFIX + digest))) {
                    return true;
                }
            } catch (Exception ignored) {
                // Check local fallback safely instead of failing all authenticated traffic
            }
        }
        Long exp = localFallback.get(digest);
        if (exp == null) return false;
        if (exp < System.currentTimeMillis()) {
            localFallback.remove(digest);
            return false;
        }
        return true;
    }

    private String sha256(String token) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            return Integer.toHexString(token.hashCode());
        }
    }
}
