package com.lld.otp;

import com.lld.otp.Verification.Outcome;
import com.lld.otp.code.ChallengeView;
import com.lld.otp.code.Purpose;
import com.lld.otp.code.SendRequest;
import com.lld.otp.support.TestSystem;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import static com.lld.otp.support.TestSystem.ANA_PHONE;
import static com.lld.otp.support.TestSystem.IP;
import static com.lld.otp.support.TestSystem.otherThan;
import static org.assertj.core.api.Assertions.assertThat;

class ConcurrencyTest {

    private static final int THREADS = 16;

    @Test
    @DisplayName("Sixteen threads typing the right code at once: exactly one is accepted and the rest are told it was already used")
    void oneCodeOneSuccess() throws Exception {
        // Given
        TestSystem t = new TestSystem();
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String code = t.lastDelivery().code();

        // When
        List<Verification> results = race(i -> t.codes.verify(view.id(), Purpose.LOGIN, code, IP));

        // Then
        assertThat(results).filteredOn(Verification::verified).hasSize(1);
        assertThat(results).filteredOn(result -> result.outcome() == Outcome.USED).hasSize(THREADS - 1);
        t.assertConsistent();
    }

    @Test
    @DisplayName("Sixteen threads guessing at once get five tries at a challenge between them, never more")
    void guessesNeverExceedTheLimit() throws Exception {
        // Given
        TestSystem t = new TestSystem();
        ChallengeView view = t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, IP));
        String wrong = otherThan(t.lastDelivery().code());

        // When
        List<Verification> results = race(i -> t.codes.verify(view.id(), Purpose.LOGIN, wrong, "198.51.100." + i));

        // Then
        assertThat(results).filteredOn(result -> result.outcome() == Outcome.WRONG_CODE)
                .extracting(Verification::attemptsLeft).containsExactlyInAnyOrder(4, 3, 2, 1);
        assertThat(results).filteredOn(result -> result.message().endsWith("that was the last try. Ask for a new code."))
                .hasSize(1);
        assertThat(results).filteredOn(result -> result.outcome() == Outcome.LOCKED).hasSize(THREADS - 4);
        t.assertConsistent();
    }

    @Test
    @DisplayName("Sixteen threads asking for codes to one number at once get exactly five texts sent, the hourly limit")
    void sendsRespectTheHourlyLimit() throws Exception {
        // Given
        TestSystem t = new TestSystem();

        // When
        List<Boolean> sent = race(i -> {
            try {
                t.codes.send(SendRequest.sms(ANA_PHONE, Purpose.LOGIN, "198.51.100." + i));
                return true;
            } catch (OtpException refused) {
                return false;
            }
        });

        // Then
        assertThat(sent).filteredOn(Boolean::booleanValue).hasSize(5);
        assertThat(t.deliveries()).hasSize(5);
        t.assertConsistent();
    }

    @Test
    @DisplayName("Sixteen threads typing the same authenticator code at once: exactly one is accepted")
    void authenticatorCodeOnceUnderRace() throws Exception {
        // Given
        TestSystem t = new TestSystem();
        byte[] phone = t.enable("ana").secret();
        t.clock.advance(Duration.ofMinutes(1));
        String code = t.totp(phone, 0);

        // When
        List<Verification> results = race(i -> t.apps.verify("ana", code));

        // Then
        assertThat(results).filteredOn(Verification::verified).hasSize(1);
        assertThat(results).filteredOn(result -> result.outcome() == Outcome.USED).hasSize(THREADS - 1);
        t.assertConsistent();
    }

    /** Runs the task on {@link #THREADS} threads released together, and returns their results. */
    private static <T> List<T> race(IntFunction<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            CountDownLatch ready = new CountDownLatch(THREADS);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.apply(index);
                }));
            }
            ready.await();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(10, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
