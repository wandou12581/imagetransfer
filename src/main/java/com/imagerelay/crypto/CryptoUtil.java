package com.imagerelay.crypto;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

/** 图传加密公共原语：密钥格式、HMAC 证明、会话密钥派生、AES-256-GCM 分块。 */
public final class CryptoUtil {

    public static final String PROTOCOL = "1";
    public static final int KEY_BYTES = 32;
    public static final int NONCE_BYTES = 12;
    public static final int TAG_BITS = 128;
    public static final int OVERHEAD = NONCE_BYTES + TAG_BITS / 8;
    /** 1.5.7 起随模组分发的公开默认密钥：仅用于免配对，不具备保密性；需要保密请用 /img server key reset。 */
    public static final String DEFAULT_KEY = "wQ8JNjf3rzfH5k8CIj3R_z6pcBjLduNolecFCCFFZsE";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64E = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private CryptoUtil() {
    }

    public static String generateKey() {
        byte[] b = new byte[KEY_BYTES];
        RANDOM.nextBytes(b);
        return B64E.encodeToString(b);
    }

    public static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    public static String encodeB64(byte[] b) {
        return B64E.encodeToString(b);
    }

    public static byte[] decodeB64(String s) {
        if (s == null) return null;
        try {
            String t = s.trim();
            t = t.replace('+', '-').replace('/', '_');
            while (t.endsWith("=")) t = t.substring(0, t.length() - 1);
            return B64D.decode(t);
        } catch (Exception e) {
            return null;
        }
    }

    /** 32 字节 Base64URL（无填充，43 位）。 */
    public static byte[] decodeKey(String s) {
        byte[] b = decodeB64(s);
        return b != null && b.length == KEY_BYTES ? b : null;
    }

    public static boolean isValidKey(String s) {
        return decodeKey(s) != null;
    }

    private static byte[] hmac(byte[] key, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String proof(byte[] key, UUID uuid, String challenge) {
        return encodeB64(hmac(key, "image-transfer proof v1|" + uuid + "|" + challenge));
    }

    public static byte[] sessionKey(byte[] key, UUID uuid, String challenge) {
        return hmac(key, "image-transfer session v1|" + uuid + "|" + challenge);
    }

    public static boolean verifyProof(byte[] key, UUID uuid, String challenge, String got) {
        if (key == null || challenge == null || got == null) return false;
        String expected = proof(key, uuid, challenge);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                got.trim().getBytes(StandardCharsets.UTF_8));
    }

    /** 输出 nonce(12) || ciphertext || tag(16)。 */
    public static byte[] encrypt(byte[] key, String aad, byte[] plain) {
        if (key == null || key.length != KEY_BYTES || plain == null) return null;
        try {
            byte[] nonce = randomBytes(NONCE_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
            if (aad != null) cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            byte[] ct = cipher.doFinal(plain);
            byte[] out = new byte[NONCE_BYTES + ct.length];
            System.arraycopy(nonce, 0, out, 0, NONCE_BYTES);
            System.arraycopy(ct, 0, out, NONCE_BYTES, ct.length);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    public static byte[] decrypt(byte[] key, String aad, byte[] packed) {
        if (key == null || key.length != KEY_BYTES || packed == null || packed.length < OVERHEAD) return null;
        try {
            byte[] nonce = new byte[NONCE_BYTES];
            System.arraycopy(packed, 0, nonce, 0, NONCE_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, nonce));
            if (aad != null) cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(packed, NONCE_BYTES, packed.length - NONCE_BYTES);
        } catch (Exception e) {
            return null;
        }
    }
}
