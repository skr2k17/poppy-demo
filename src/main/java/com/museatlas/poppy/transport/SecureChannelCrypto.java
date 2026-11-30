package com.museatlas.poppy.transport;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Cryptographic primitives of the POPPY A2A secure channel, using only the JDK:
 * <ul>
 *   <li>key agreement: ephemeral X25519 (RFC 7748)</li>
 *   <li>key derivation: HKDF-SHA256 (RFC 5869), salt = initiatorNonce || responderNonce</li>
 *   <li>content encryption: AES-256-GCM with the envelope header as AAD</li>
 *   <li>key confirmation: HMAC-SHA256(key, "poppy-key-confirm|" + channelId)</li>
 * </ul>
 */
public final class SecureChannelCrypto {

    public static final String KEY_AGREEMENT = "X25519";
    public static final String CIPHER_SUITE = "HKDF-SHA256+A256GCM";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private SecureChannelCrypto() {
    }

    public static KeyPair generateEphemeralKeyPair() {
        try {
            return KeyPairGenerator.getInstance(KEY_AGREEMENT).generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String encodePublicKey(PublicKey key) {
        return B64.encodeToString(key.getEncoded());
    }

    public static PublicKey decodePublicKey(String encoded) {
        try {
            return KeyFactory.getInstance(KEY_AGREEMENT).generatePublic(new X509EncodedKeySpec(B64D.decode(encoded)));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("invalid X25519 public key", e);
        }
    }

    public static String newNonce() {
        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        return B64.encodeToString(nonce);
    }

    /** ECDH + HKDF → 256-bit AES channel key. */
    public static SecretKey deriveChannelKey(PrivateKey ownPrivate, PublicKey peerPublic,
                                             String initiatorNonce, String responderNonce, String channelId) {
        try {
            KeyAgreement agreement = KeyAgreement.getInstance(KEY_AGREEMENT);
            agreement.init(ownPrivate);
            agreement.doPhase(peerPublic, true);
            byte[] shared = agreement.generateSecret();
            byte[] salt = concat(B64D.decode(initiatorNonce), B64D.decode(responderNonce));
            byte[] info = ("POPPY/1.0 A2A channel " + channelId).getBytes(StandardCharsets.UTF_8);
            return new SecretKeySpec(hkdfSha256(shared, salt, info, 32), "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String keyConfirmation(SecretKey key, String channelId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getEncoded(), "HmacSHA256"));
            return B64.encodeToString(mac.doFinal(("poppy-key-confirm|" + channelId).getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean constantTimeEquals(String a, String b) {
        return a != null && b != null
                && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    /** Short, non-secret key fingerprint for logs (first 8 bytes of SHA-256(key)). */
    public static String fingerprint(SecretKey key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getEncoded());
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** @return {iv, ciphertext} base64url */
    public static String[] seal(SecretKey key, byte[] plaintext, String aad) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return new String[]{B64.encodeToString(iv), B64.encodeToString(cipher.doFinal(plaintext))};
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** @throws SecurityException if the tag does not verify (tampered ciphertext or header) */
    public static byte[] open(SecretKey key, String iv, String ciphertext, String aad) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, B64D.decode(iv)));
            cipher.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
            return cipher.doFinal(B64D.decode(ciphertext));
        } catch (javax.crypto.AEADBadTagException e) {
            throw new SecurityException("POPPY envelope failed authentication (AEAD tag mismatch)", e);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);                       // extract
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        byte[] okm = new byte[length];
        byte[] t = new byte[0];
        int offset = 0;
        for (byte counter = 1; offset < length; counter++) { // expand
            mac.update(t);
            mac.update(info);
            mac.update(counter);
            t = mac.doFinal();
            int n = Math.min(t.length, length - offset);
            System.arraycopy(t, 0, okm, offset, n);
            offset += n;
        }
        return okm;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
