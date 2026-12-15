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
    private static final String PUBLIC_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEbVuHKMOH1l9GLzUZck/codE6ee9hUXHuB2G5tb59m8Xbq2sl7dULTW2sRBlBX+yh2n7g7qIiNotszA3LmEL9Bg==";
    static final long WINDOW = 20 * 60 * 1000L;

    static String challenge() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static boolean valid(String device, String challenge, long age, String token) {
        if (age < 0 || age > WINDOW || token == null || !token.matches("[A-Za-z0-9_-]{88,96}")
                || !challenge.matches("[A-Za-z0-9_-]{32}") || !device.matches("[0-9a-f]{64}")) return false;
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initVerify(KeyFactory.getInstance("EC").generatePublic(
                new X509EncodedKeySpec(Base64.getDecoder().decode(PUBLIC_KEY))));
            signature.update(("com.gooseyarc.emulator/web/activate/v1\n" + device + "\n" + challenge)
                .getBytes(StandardCharsets.US_ASCII));
            byte[] der = Base64.getUrlDecoder().decode(token);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(der).equals(token) && signature.verify(der);
        } catch (GeneralSecurityException | RuntimeException invalid) { return false; }
    }
}
