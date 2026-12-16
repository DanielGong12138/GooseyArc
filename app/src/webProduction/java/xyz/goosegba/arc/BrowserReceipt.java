// SPDX-License-Identifier: GPL-3.0-only
// Copyright © 2026 Little Goosey
package xyz.goosegba.arc;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

/** An untrusted browser can only relay a signature for this installation and device. */
final class BrowserReceipt {
    private static final String SIGNED = "GooseyArc/web/verified-v3/";
    private static final String PUBLIC_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEbVuHKMOH1l9GLzUZck/codE6ee9hUXHuB2G5tb59m8Xbq2sl7dULTW2sRBlBX+yh2n7g7qIiNotszA3LmEL9Bg==";
    static final long WINDOW = 20 * 60 * 1000L;

    static boolean acceptedOffline(String device, byte[] record, boolean upgraded) {
        // Existing buyers retain offline use. Neither record authorizes a server request.
        if (device == null || !device.matches("[0-9a-f]{64}") || record == null || record.length > 192) return false;
        String value = new String(record, StandardCharsets.US_ASCII);
        if (value.equals("GooseyArc/web/verified-v2/" + device)) return upgraded;
        int dot = SIGNED.length()+32;
        return value.startsWith(SIGNED) && value.length()>dot && value.charAt(dot)=='.'
            && BrowserReceipt.authentic(device, value.substring(SIGNED.length(),dot),value.substring(dot+1));
    }

    static byte[] offlineRecord(String device, String challenge, String token) throws java.io.IOException {
        if (!authentic(device,challenge,token)) throw new java.io.IOException();
        return (SIGNED+challenge+"."+token).getBytes(StandardCharsets.US_ASCII);
    }

    static String challenge() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static boolean valid(String device, String challenge, long age, String token) {
        return age >= 0 && age <= WINDOW && authentic(device, challenge, token);
    }

    // After enrolment an authentic receipt remains usable offline, without a wall-clock dependency.
    static boolean authentic(String device, String challenge, String token) {
        if (device == null || challenge == null || token == null || !token.matches("[A-Za-z0-9_-]{88,96}")
                || !challenge.matches("[A-Za-z0-9_-]{32}") || !device.matches("[0-9a-f]{64}")) return false;
        return verifies(PUBLIC_KEY, device, challenge, token);
    }

    private static boolean verifies(String encodedKey, String device, String challenge, String token) {
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initVerify(KeyFactory.getInstance("EC").generatePublic(
                new X509EncodedKeySpec(Base64.getDecoder().decode(encodedKey))));
            signature.update(("com.gooseyarc.emulator/web/activate/v1\n" + device + "\n" + challenge)
                .getBytes(StandardCharsets.US_ASCII));
            byte[] der = Base64.getUrlDecoder().decode(token);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(der).equals(token) && signature.verify(der);
        } catch (GeneralSecurityException | RuntimeException invalid) { return false; }
    }
}
