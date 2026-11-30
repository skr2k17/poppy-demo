package com.museatlas.poppy.transport;

import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecureChannelCryptoTest {

    @Test
    void hkdfMatchesRfc5869TestCase1() throws Exception {
        HexFormat hex = HexFormat.of();
        byte[] okm = SecureChannelCrypto.hkdfSha256(
                hex.parseHex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"),
                hex.parseHex("000102030405060708090a0b0c"),
                hex.parseHex("f0f1f2f3f4f5f6f7f8f9"), 42);
        assertThat(hex.formatHex(okm)).isEqualTo(
                "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865");
    }

    @Test
    void bothSidesDeriveTheSameKeyAndTamperingIsDetected() {
        KeyPair initiator = SecureChannelCrypto.generateEphemeralKeyPair();
        KeyPair responder = SecureChannelCrypto.generateEphemeralKeyPair();
        String n1 = SecureChannelCrypto.newNonce();
        String n2 = SecureChannelCrypto.newNonce();

        SecretKey a = SecureChannelCrypto.deriveChannelKey(initiator.getPrivate(), responder.getPublic(), n1, n2, "ch-1");
        SecretKey b = SecureChannelCrypto.deriveChannelKey(responder.getPrivate(),
                SecureChannelCrypto.decodePublicKey(SecureChannelCrypto.encodePublicKey(initiator.getPublic())), n1, n2, "ch-1");
        assertThat(a.getEncoded()).isEqualTo(b.getEncoded());
        assertThat(SecureChannelCrypto.keyConfirmation(a, "ch-1")).isEqualTo(SecureChannelCrypto.keyConfirmation(b, "ch-1"));

        String[] sealed = SecureChannelCrypto.seal(a, "hello".getBytes(StandardCharsets.UTF_8), "aad");
        assertThat(new String(SecureChannelCrypto.open(b, sealed[0], sealed[1], "aad"), StandardCharsets.UTF_8))
                .isEqualTo("hello");
        assertThatThrownBy(() -> SecureChannelCrypto.open(b, sealed[0], sealed[1], "aad-modified"))
                .isInstanceOf(SecurityException.class);
    }
}
