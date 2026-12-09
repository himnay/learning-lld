package com.lld.otp;

import com.lld.otp.auth.AuthenticatorService;
import com.lld.otp.auth.AuthenticatorSettings;
import com.lld.otp.code.CodeService;
import com.lld.otp.code.CodeSettings;
import com.lld.otp.code.Directory;
import com.lld.otp.crypto.CodeHasher;
import com.lld.otp.crypto.SecretVault;
import com.lld.otp.delivery.Courier;
import com.lld.otp.delivery.Provider;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.random.RandomGenerator;

/**
 * The composition root: builds the services and what they share. In production the random generator is a
 * {@link java.security.SecureRandom}, the keys come from a key management service and the executor is a queue with
 * workers; tests and the demo pass a seeded generator and a clock they control, so every run is the same.
 */
public final class OtpSystem {

    /**
     * The two keys the system needs. {@code pepper} keys the hashes of sent codes and recovery codes; {@code vaultKey}
     * encrypts authenticator secrets. Neither may be stored in the database it protects.
     */
    public record Keys(byte[] pepper, String vaultKeyId, byte[] vaultKey) {

        /** Fresh keys from {@code random}: for tests and the demo. Production loads them from a key manager. */
        public static Keys generate(RandomGenerator random, String vaultKeyId) {
            byte[] pepper = new byte[32];
            byte[] vaultKey = new byte[32];
            random.nextBytes(pepper);
            random.nextBytes(vaultKey);
            return new Keys(pepper, vaultKeyId, vaultKey);
        }
    }

    private final SecretVault vault;
    private final Courier courier;
    private final CodeService codes;
    private final AuthenticatorService authenticators;

    public OtpSystem(Clock clock, RandomGenerator random, Executor executor, Keys keys, List<Provider> providers,
                     Directory directory, CodeSettings codeSettings, AuthenticatorSettings authenticatorSettings) {
        CodeHasher hasher = new CodeHasher(keys.pepper());
        this.vault = new SecretVault(random, keys.vaultKeyId(), keys.vaultKey());
        this.courier = new Courier(clock, executor, providers);
        this.codes = new CodeService(clock, codeSettings, random, hasher, courier, directory);
        this.authenticators = new AuthenticatorService(clock, authenticatorSettings, random, vault, hasher);
    }

    public CodeService codes() {
        return codes;
    }

    public AuthenticatorService authenticators() {
        return authenticators;
    }

    public Courier courier() {
        return courier;
    }

    public SecretVault vault() {
        return vault;
    }

    /** Every invariant of both services, checked at rest. Empty when all hold. */
    public List<String> check() {
        List<String> problems = new ArrayList<>(codes.check());
        problems.addAll(authenticators.check());
        return problems;
    }
}
