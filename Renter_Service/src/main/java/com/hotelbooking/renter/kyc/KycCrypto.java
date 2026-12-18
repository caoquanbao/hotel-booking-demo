package com.hotelbooking.renter.kyc;

import com.hotelbooking.renter.config.RenterProperties;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-256-GCM field encryption for identity and bank numbers. Stored form: {@code v1:base64(iv || ciphertext+tag)}; the
 * version prefix leaves room for key rotation. The key comes from configuration (KYC_ENCRYPTION_KEY), never the repo.
 */
@Component
public class KycCrypto {

    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public KycCrypto(RenterProperties properties) {
        String encoded = properties.getKyc().getEncryptionKey();
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalStateException("renter.kyc.encryption-key (KYC_ENCRYPTION_KEY) is required");
        }
        byte[] raw = Base64.getDecoder().decode(encoded.trim());
        if (raw.length != 32) {
            throw new IllegalStateException("KYC_ENCRYPTION_KEY must be base64 of exactly 32 bytes");
        }
        this.key = new SecretKeySpec(raw, "AES");
    }

    public String encrypt(String plain) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(ByteBuffer.allocate(iv.length + ct.length).put(iv).put(ct).array());
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("KYC encryption failed", ex);
        }
    }

    public String decrypt(String stored) {
        if (stored == null || !stored.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Unsupported KYC ciphertext version");
        }
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, IV_BYTES));
            return new String(cipher.doFinal(all, IV_BYTES, all.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("KYC decryption failed", ex);
        }
    }

    public static String last4(String value) {
        String digits = value == null ? "" : value.replaceAll("\\D", "");
        return digits.length() <= 4 ? "****".substring(digits.length()) + digits : digits.substring(digits.length() - 4);
    }

    public static String mask(String value) {
        return "****" + last4(value);
    }
}
