package com.lld.otp.crypto;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VaultTest {

    private final Random random = new Random(3);
    private final SecretVault vault = new SecretVault(random, "k1", key());
    private final byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    @DisplayName("A sealed secret opens for the account it was sealed for, but not when copied onto another account")
    void sealedSecretsAreBoundToTheirAccount() {
        // Given
        Sealed sealed = vault.seal(secret, "totp:ana");

        // When
        byte[] opened = vault.open(sealed, "totp:ana");

        // Then
        assertThat(opened).isEqualTo(secret);
        assertThat(sealed.ciphertext()).hasSize(secret.length + 16);
        assertThatThrownBy(() -> vault.open(sealed, "totp:ben"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The sealed secret was changed, or belongs to another account");
    }

    @Test
    @DisplayName("Sealing the same secret twice gives different nonces and ciphertexts, so equal secrets cannot be spotted in the table")
    void sealingTwiceDiffers() {
        // When
        Sealed first = vault.seal(secret, "totp:ana");
        Sealed second = vault.seal(secret, "totp:ana");

        // Then
        assertThat(first.nonce()).hasSize(12).isNotEqualTo(second.nonce());
        assertThat(first.ciphertext()).isNotEqualTo(second.ciphertext());
        assertThat(vault.open(second, "totp:ana")).isEqualTo(secret);
    }

    @Test
    @DisplayName("Changing a single bit of the ciphertext or the nonce is detected by the GCM tag")
    void tamperingIsDetected() {
        // Given
        Sealed sealed = vault.seal(secret, "totp:ana");
        byte[] ciphertext = sealed.ciphertext().clone();
        ciphertext[0] ^= 1;
        byte[] nonce = sealed.nonce().clone();
        nonce[11] ^= (byte) 0x80;

        // When / Then
        assertThatThrownBy(() -> vault.open(new Sealed("k1", sealed.nonce(), ciphertext), "totp:ana"))
                .hasMessage("The sealed secret was changed, or belongs to another account");
        assertThatThrownBy(() -> vault.open(new Sealed("k1", nonce, sealed.ciphertext()), "totp:ana"))
                .hasMessage("The sealed secret was changed, or belongs to another account");
    }

    @Test
    @DisplayName("After a rotation old secrets still open, rewrapping moves them to the new key, and only then is retiring the old key safe")
    void rotationRewrapAndRetire() {
        // Given
        Sealed old = vault.seal(secret, "totp:ana");

        // When
        vault.rotate("k2", key());
        Sealed fresh = vault.seal(secret, "totp:ben");
        Sealed rewrapped = vault.rewrap(old, "totp:ana");
        vault.retire("k1");

        // Then
        assertThat(old.keyId()).isEqualTo("k1");
        assertThat(fresh.keyId()).isEqualTo("k2");
        assertThat(rewrapped.keyId()).isEqualTo("k2");
        assertThat(vault.open(rewrapped, "totp:ana")).isEqualTo(secret);
        assertThatThrownBy(() -> vault.open(old, "totp:ana")).hasMessage("The key k1 was retired");
        assertThatThrownBy(() -> vault.retire("k2")).hasMessage("The current key cannot be retired");
        assertThatThrownBy(() -> vault.rotate("k2", key())).hasMessage("The key k2 exists already");
        assertThatThrownBy(() -> vault.rotate("k3", new byte[16])).hasMessage("A vault key is 32 bytes (AES-256)");
    }

    @Test
    @DisplayName("Code hashes are keyed by the pepper and length-prefixed: another pepper, or the same text split differently, gives another hash")
    void codeHashesAreKeyedAndUnambiguous() {
        // Given
        CodeHasher hasher = new CodeHasher(new byte[32]);
        byte[] otherPepper = new byte[32];
        otherPepper[0] = 1;
        CodeHasher other = new CodeHasher(otherPepper);

        // When
        byte[] hash = hasher.hash("ab", "c");

        // Then
        assertThat(hash).hasSize(32);
        assertThat(CodeHasher.same(hash, hasher.hash("ab", "c"))).isTrue();
        assertThat(CodeHasher.same(hash, hasher.hash("a", "bc"))).isFalse();
        assertThat(CodeHasher.same(hash, other.hash("ab", "c"))).isFalse();
        assertThatThrownBy(() -> new CodeHasher(new byte[16])).hasMessage("A pepper is at least 32 bytes");
    }

    private byte[] key() {
        byte[] key = new byte[32];
        random.nextBytes(key);
        return key;
    }
}
