package com.voltra.platform.security;

import org.springframework.stereotype.Component;

/**
 * Normalizes and trims text inputs safely for database storage.
 * Output encoding is applied at the UI boundary (esc()) to avoid double-escaping
 * entities like apostrophes or ampersands in stored strings.
 */
@Component
public class InputSanitizer {
    public String clean(String input) {
        if (input == null) return null;
        return input.replaceAll("[\\p{Cntrl}&&[^\r\n\t]]", "").trim();
    }
}
