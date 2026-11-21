package com.sg2027wedding;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class InvitationCodes {
    static String hash(String code) {
        if (code == null || code.length() > 32 || !code.matches("[A-Za-z2-9 -]+")) throw invalid();
        String normalized = code.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-HJ-NP-Z2-9]{12}")) throw invalid();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("Required SHA-256 algorithm is unavailable", error);
        }
    }

    static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invitation code not recognized. Please check the code on your invitation.");
    }
}
