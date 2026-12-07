package org.myweb.uniplace.domain.reservation.application;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class TourPinProtection {
    private static final String ALGORITHM = "HmacSHA256";
    private final Map<String, SecretKeySpec> keys;
    private final String writeKey;

    public TourPinProtection(@Value("${TOUR_PIN_KEYS:}") String configuredKeys,
                             @Value("${TOUR_PIN_WRITE_KEY:}") String writeKey) {
        Map<String, SecretKeySpec> parsed = new LinkedHashMap<>();
        if (!configuredKeys.isBlank()) {
            for (String entry : configuredKeys.split(",", -1)) {
                String[] pair = entry.strip().split(":", 2);
                if (pair.length != 2 || !pair[0].matches("[A-Za-z0-9_-]{1,16}")) {
                    throw new IllegalArgumentException("Invalid TOUR_PIN_KEYS entry");
                }
                byte[] key;
                try {
                    key = Base64.getDecoder().decode(pair[1]);
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("Invalid base64 in TOUR_PIN_KEYS");
                }
                if (key.length < 32 || parsed.putIfAbsent(pair[0], new SecretKeySpec(key, ALGORITHM)) != null) {
                    throw new IllegalArgumentException("TOUR_PIN_KEYS requires unique versions and 32-byte or longer keys");
                }
            }
        }
        this.keys = Map.copyOf(parsed);
        this.writeKey = writeKey.strip();
        if (!this.writeKey.isEmpty() && !keys.containsKey(this.writeKey)) {
            throw new IllegalArgumentException("TOUR_PIN_WRITE_KEY must identify a key in TOUR_PIN_KEYS");
        }
    }

    boolean writesProtectedPins() {
        return !writeKey.isEmpty();
    }

    boolean canReadVersion(String version) {
        return keys.containsKey(version);
    }

    String newToken(String normalizedPhone, String pin) {
        return writesProtectedPins() ? token(writeKey, keys.get(writeKey), normalizedPhone, pin) : null;
    }

    public List<String> lookupTokens(String normalizedPhone, String pin) {
        if (keys.isEmpty()) {
            // Keep the query parameter nonempty during the compatibility deployment.
            return List.of("");
        }
        return keys.entrySet().stream()
                .map(entry -> token(entry.getKey(), entry.getValue(), normalizedPhone, pin))
                .toList();
    }

    private String token(String version, SecretKeySpec key, String normalizedPhone, String pin) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            mac.update("uniplace-tour-pin".getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            mac.update(normalizedPhone.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return version + ":" + HexFormat.of().formatHex(mac.doFinal(pin.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot compute tour PIN verification token", ex);
        }
    }
}
