package com.lld.notification;

import com.lld.notification.model.Category;
import com.lld.notification.model.Channel;
import com.lld.notification.model.Delivery;
import com.lld.notification.model.DeliveryStatus;
import com.lld.notification.model.Notification;
import com.lld.notification.model.NotificationRequest;
import com.lld.notification.model.Priority;
import com.lld.notification.model.ReceiptStatus;
import com.lld.notification.provider.FakeProvider;
import com.lld.notification.provider.InAppInbox;
import com.lld.notification.provider.InAppProvider;
import com.lld.notification.provider.NotificationProvider;
import com.lld.notification.provider.SendResult;
import com.lld.notification.resilience.CircuitBreaker;
import com.lld.notification.resilience.ExponentialBackoff;
import com.lld.notification.resilience.RateLimiter;
import com.lld.notification.routing.ChannelRouter;
import com.lld.notification.service.NotificationService;
import com.lld.notification.support.MutableClock;
import com.lld.notification.template.Template;
import com.lld.notification.template.TemplateEngine;
import com.lld.notification.user.QuietHours;
import com.lld.notification.user.UserDirectory;
import com.lld.notification.user.UserProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NotificationServiceTest {

    private MutableClock clock;
    private UserDirectory users;
    private TemplateEngine templates;
    private FakeProvider email;
    private FakeProvider smsPrimary;
    private FakeProvider smsBackup;
    private FakeProvider push;
    private InAppInbox inbox;
    private ChannelRouter router;
    private NotificationService service;
    private UserProfile asha;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(Instant.parse("2026-06-01T12:00:00Z"));
        users = new UserDirectory();
        templates = new TemplateEngine();
        templates.register(new Template("order-shipped", Channel.EMAIL, Locale.ENGLISH, "Order {{orderId}} shipped",
                "Hi {{name}}, order {{orderId}} is on its way."));
        templates.register(new Template("order-shipped", Channel.SMS, Locale.ENGLISH, null, "Order {{orderId}} shipped"));
        templates.register(new Template("order-shipped", Channel.PUSH, Locale.ENGLISH, "Shipped", "Order {{orderId}} shipped"));
        templates.register(new Template("order-shipped", Channel.IN_APP, Locale.ENGLISH, "Shipped", "Order {{orderId}} shipped"));
        templates.register(new Template("otp", Channel.SMS, Locale.ENGLISH, null, "Your code is {{code}}"));
        templates.register(new Template("welcome", Channel.EMAIL, Locale.ENGLISH, "Welcome", "Hi {{firstName}}!"));
        for (Channel channel : List.of(Channel.EMAIL, Channel.SMS, Channel.PUSH)) {
            templates.register(new Template("promo", channel, Locale.ENGLISH, "Sale", "{{discount}}% off today"));
        }
        email = new FakeProvider("email-primary", Channel.EMAIL);
        smsPrimary = new FakeProvider("sms-primary", Channel.SMS);
        smsBackup = new FakeProvider("sms-backup", Channel.SMS);
        push = new FakeProvider("push-gateway", Channel.PUSH);
        inbox = new InAppInbox(50);
        router = new ChannelRouter(clock, 3, Duration.ofMinutes(1))
                .register(email).register(smsPrimary).register(smsBackup).register(push)
                .register(new InAppProvider(inbox, clock));
        service = newService(router);
        asha = users.register(new UserProfile("u1", "asha@example.com", "+15550000001", Locale.ENGLISH, ZoneOffset.UTC));
        asha.addDeviceToken("tok-phone");
        asha.addDeviceToken("tok-tablet");
    }

    private NotificationService newService(ChannelRouter channelRouter) {
        return NotificationService.builder(clock, users, templates, channelRouter)
                .backoff(ExponentialBackoff.withoutJitter(Duration.ofSeconds(1), Duration.ofMinutes(1)))
                .maxAttempts(3)
                .rateLimiter(new RateLimiter(Map.of(Channel.SMS, new RateLimiter.Limit(2, Duration.ofHours(1)))))
                .build();
    }

    private NotificationRequest.Builder shipped(String key) {
        return NotificationRequest.builder(key, Category.TRANSACTIONAL, "order-shipped")
                .to("u1").var("orderId", "42").var("name", "Asha").priority(Priority.HIGH);
    }

    private NotificationRequest.Builder promo(String key) {
        return NotificationRequest.builder(key, Category.MARKETING, "promo")
                .to("u1").var("discount", "20").priority(Priority.LOW);
    }

    private NotificationRequest otp(String key, String code) {
        return NotificationRequest.builder(key, Category.SECURITY, "otp")
                .to("u1").via(Channel.SMS).var("code", code).priority(Priority.CRITICAL).build();
    }

    private static Delivery only(Notification notification) {
        assertThat(notification.deliveries()).hasSize(1);
        return notification.deliveries().getFirst();
    }

    private static Delivery on(Notification notification, Channel channel) {
        return notification.deliveries().stream().filter(d -> d.channel() == channel).findFirst().orElseThrow();
    }

    // ---------- fan-out, preferences, idempotency ----------

    @Test
    @DisplayName("Fans out to every channel and every device")
    void fansOutToEveryChannelAndEveryDevice() {
        // When
        Notification notification = service.send(shipped("k1").via(Channel.EMAIL, Channel.SMS, Channel.PUSH).build());

        // Then
        assertThat(notification.deliveries()).hasSize(4);

        // When
        service.dispatchDue();

        // Then
        assertThat(notification.statusCounts()).containsEntry(DeliveryStatus.SENT, 4L);
        assertThat(email.sent()).singleElement().satisfies(sent -> {
            assertThat(sent.message().subject()).isEqualTo("Order 42 shipped");
            assertThat(sent.message().body()).isEqualTo("Hi Asha, order 42 is on its way.");
        });
        assertThat(smsPrimary.sent()).extracting(FakeProvider.SentMessage::address).containsExactly("+15550000001");
        assertThat(push.sent()).extracting(FakeProvider.SentMessage::address).containsExactly("tok-phone", "tok-tablet");
    }

    @Test
    @DisplayName("Bulk sends are personalised from profile attributes")
    void bulkSendsArePersonalisedFromProfileAttributes() {
        // Given
        asha.setAttribute("firstName", "Asha");
        users.register(new UserProfile("u2", "bilal@example.com", null, Locale.ENGLISH, ZoneOffset.UTC))
                .setAttribute("firstName", "Bilal");

        service.send(NotificationRequest.builder("k1", Category.TRANSACTIONAL, "welcome").to("u1", "u2").via(Channel.EMAIL).build());

        // When
        service.dispatchDue();

        // Then
        assertThat(email.sent()).extracting(sent -> sent.message().body()).containsExactly("Hi Asha!", "Hi Bilal!");
    }

    @Test
    @DisplayName("Preferences are respected but security messages cannot be turned off")
    void preferencesAreRespectedButSecurityMessagesCannotBeTurnedOff() {
        // Given
        asha.setPreference(Category.TRANSACTIONAL, Channel.SMS, false);

        // When
        Notification shipped = service.send(shipped("k1").via(Channel.EMAIL, Channel.SMS).build());
        Notification promo = service.send(promo("k2").via(Channel.EMAIL).build());

        // Then
        assertThat(on(shipped, Channel.SMS).status()).isEqualTo(DeliveryStatus.SUPPRESSED);
        assertThat(on(shipped, Channel.EMAIL).status()).isEqualTo(DeliveryStatus.QUEUED);
        assertThat(only(promo).lastError()).isEqualTo("user opted out"); // marketing is opt-in
        assertThatThrownBy(() -> asha.setPreference(Category.SECURITY, Channel.SMS, false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Retried request is sent only once")
    void retriedRequestIsSentOnlyOnce() {
        // Given
        Notification first = service.send(shipped("k1").via(Channel.EMAIL).build());

        // When
        Notification retry = service.send(shipped("k1").via(Channel.EMAIL).build());
        service.dispatchDue();

        // Then
        assertThat(retry).isSameAs(first);
        assertThat(email.sent()).hasSize(1);
        assertThatThrownBy(() -> service.send(shipped("k1").via(Channel.SMS).build()))
                .hasMessageContaining("different request");
    }

    @Test
    @DisplayName("Bulk send suppresses unknown users and missing addresses but sends the rest")
    void bulkSendSuppressesUnknownUsersAndMissingAddressesButSendsTheRest() {
        // Given
        users.register(new UserProfile("u3", null, null, Locale.ENGLISH, ZoneOffset.UTC));

        // When
        Notification notification = service.send(shipped("k1").to("u3", "ghost").via(Channel.EMAIL).build());

        // Then
        assertThat(notification.deliveries()).extracting(Delivery::lastError)
                .containsExactly(null, "no EMAIL address", "unknown user");

        // When
        service.dispatchDue();

        // Then
        assertThat(notification.statusCounts())
                .containsEntry(DeliveryStatus.SENT, 1L).containsEntry(DeliveryStatus.SUPPRESSED, 2L);
    }

    @Test
    @DisplayName("Bad templates are rejected up front and the key stays usable")
    void badTemplatesAreRejectedUpFrontAndTheKeyStaysUsable() {
        // Given
        NotificationRequest missingName = NotificationRequest.builder("k1", Category.TRANSACTIONAL, "order-shipped")
                .to("u1").via(Channel.EMAIL).var("orderId", "1").build();

        // When / Then
        assertThatThrownBy(() -> service.send(missingName)).hasMessageContaining("'name'");
        assertThatThrownBy(() -> service.send(NotificationRequest.builder("k2", Category.TRANSACTIONAL, "no-such-template")
                .to("u1").via(Channel.EMAIL).build())).hasMessageContaining("No template");

        // When
        Notification fixed = service.send(NotificationRequest.builder("k1", Category.TRANSACTIONAL, "order-shipped")
                .to("u1").via(Channel.EMAIL).var("orderId", "1").var("name", "Asha").build());

        // Then
        assertThat(fixed.deliveries()).hasSize(1);
    }

    // ---------- retries, failover, dead letters ----------

    @Test
    @DisplayName("Transient failures are retried with exponential backoff")
    void transientFailuresAreRetriedWithExponentialBackoff() {
        // Given
        email.thenReturn(new SendResult.TransientFailure("timeout"), new SendResult.TransientFailure("timeout"));
        Delivery delivery = only(service.send(shipped("k1").via(Channel.EMAIL).build()));

        // When
        service.dispatchDue();

        // Then
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.QUEUED);
        assertThat(delivery.readyAt()).isEqualTo(clock.instant().plusSeconds(1));

        // When
        clock.advance(Duration.ofSeconds(1));
        service.dispatchDue();

        // Then
        assertThat(delivery.readyAt()).isEqualTo(clock.instant().plusSeconds(2));

        // When
        clock.advance(Duration.ofSeconds(1));

        // Then
        assertThat(service.dispatchDue()).isZero(); // not due yet

        // When
        clock.advance(Duration.ofSeconds(1));
        service.dispatchDue();

        // Then
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(delivery.attempts()).isEqualTo(3);
        assertThat(email.sent()).hasSize(1);
    }

    @Test
    @DisplayName("Exhausted retries go to the dead-letter queue and can be redriven")
    void exhaustedRetriesGoToTheDeadLetterQueueAndCanBeRedriven() {
        // Given
        email.setDown(true);
        Delivery delivery = only(service.send(shipped("k1").via(Channel.EMAIL).build()));

        service.dispatchDue();
        clock.advance(Duration.ofSeconds(1));
        service.dispatchDue();
        clock.advance(Duration.ofSeconds(2));

        // When
        service.dispatchDue();

        // Then
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.DEAD_LETTERED);
        assertThat(service.deadLetters()).containsExactly(delivery);
        assertThat(router.breakerState("email-primary")).isEqualTo(CircuitBreaker.State.OPEN);

        // When
        email.setDown(false);
        clock.advance(Duration.ofMinutes(1)); // breaker lets one trial through
        service.redrive(delivery.id());
        service.dispatchDue();

        // Then
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(service.deadLetters()).isEmpty();
        assertThat(router.breakerState("email-primary")).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("Permanent failures are not retried and dead device tokens are removed")
    void permanentFailuresAreNotRetriedAndDeadDeviceTokensAreRemoved() {
        // Given
        push.thenReturn(new SendResult.PermanentFailure("unregistered device", true));
        Notification notification = service.send(shipped("k1").via(Channel.PUSH).build());

        // When
        service.dispatchDue();

        // Then
        assertThat(notification.statusCounts())
                .containsEntry(DeliveryStatus.FAILED, 1L).containsEntry(DeliveryStatus.SENT, 1L);
        assertThat(asha.deviceTokens()).containsExactly("tok-tablet");
        assertThat(push.calls()).isEqualTo(2);
    }

    @Test
    @DisplayName("Fails over to the backup provider and stops calling the broken one")
    void failsOverToTheBackupProviderAndStopsCallingTheBrokenOne() {
        // Given
        smsPrimary.setDown(true);
        for (int i = 0; i < 5; i++) {
            service.send(otp("otp-" + i, "10000" + i));
        }

        // When
        service.dispatchDue();

        // Then
        assertThat(smsBackup.sent()).hasSize(5);
        assertThat(smsPrimary.calls()).isEqualTo(3);
        assertThat(router.breakerState("sms-primary")).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    @DisplayName("Worker crash after the provider accepted is recovered without a second message")
    void workerCrashAfterTheProviderAcceptedIsRecoveredWithoutASecondMessage() {
        // Given
        FakeProvider realEmail = new FakeProvider("email-host", Channel.EMAIL);
        NotificationProvider crashesOnce = new NotificationProvider() {
            private boolean crashed;

            @Override
            public String name() {
                return "email-host";
            }

            @Override
            public Channel channel() {
                return Channel.EMAIL;
            }

            @Override
            public SendResult send(Delivery delivery) {
                SendResult result = realEmail.send(delivery);
                if (!crashed) {
                    crashed = true;
                    throw new SimulatedCrash(); // the worker dies before recording the result
                }
                return result;
            }
        };
        NotificationService crashy = newService(new ChannelRouter(clock, 3, Duration.ofMinutes(1)).register(crashesOnce));
        Delivery delivery = only(crashy.send(shipped("k1").via(Channel.EMAIL).build()));

        // When / Then
        assertThatThrownBy(crashy::dispatchDue).isInstanceOf(SimulatedCrash.class);
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.SENDING);
        assertThat(crashy.requeueStuck(Duration.ofMinutes(5))).isZero();

        // When
        clock.advance(Duration.ofMinutes(6));

        // Then
        assertThat(crashy.requeueStuck(Duration.ofMinutes(5))).isEqualTo(1);

        // When
        crashy.dispatchDue();

        // Then
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(realEmail.sent()).hasSize(1); // provider de-duplicated on the delivery id
        assertThat(realEmail.calls()).isEqualTo(2);
    }

    @Test
    @DisplayName("While every provider is cut off, waiting costs no attempts and the message goes out afterwards")
    void waitingForAnOpenCircuitCostsNoAttempts() {
        // Given: earlier messages opened the circuit for one minute
        email.setDown(true);
        for (int i = 0; i < 3; i++) {
            service.send(shipped("earlier-" + i).via(Channel.EMAIL).build());
        }
        service.dispatchDue();
        assertThat(router.breakerState("email-primary")).isEqualTo(CircuitBreaker.State.OPEN);
        Delivery delivery = only(service.send(shipped("k1").via(Channel.EMAIL).build()));

        // When
        for (int second = 0; second < 50; second++) {
            service.dispatchDue();
            clock.advance(Duration.ofSeconds(1));
        }

        // Then
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.QUEUED);
        assertThat(delivery.attempts()).isZero();

        // When
        email.setDown(false);
        for (int second = 0; second < 30; second++) {
            clock.advance(Duration.ofSeconds(1));
            service.dispatchDue();
        }

        // Then
        assertThat(delivery.status()).isEqualTo(DeliveryStatus.SENT);
    }

    @Test
    @DisplayName("The pause before a retry starts when the provider gives up, not when we called it")
    void thePauseBeforeARetryStartsAfterTheSlowCall() {
        // Given: a provider that needs 30 seconds to time out
        NotificationProvider slow = new NotificationProvider() {
            @Override
            public String name() {
                return "slow";
            }

            @Override
            public Channel channel() {
                return Channel.EMAIL;
            }

            @Override
            public SendResult send(Delivery delivery) {
                clock.advance(Duration.ofSeconds(30));
                return new SendResult.TransientFailure("timeout");
            }
        };
        NotificationService withSlowProvider = newService(new ChannelRouter(clock, 3, Duration.ofMinutes(1)).register(slow));
        Delivery delivery = only(withSlowProvider.send(shipped("k1").via(Channel.EMAIL).build()));

        // When
        int processed = withSlowProvider.dispatchDue();

        // Then
        assertThat(processed).isEqualTo(1);
        assertThat(delivery.readyAt()).isEqualTo(clock.instant().plusSeconds(1));
    }

    @Test
    @DisplayName("A recipient listed twice gets one message")
    void aRecipientListedTwiceGetsOneMessage() {
        // When
        Notification notification = service.send(shipped("k1").to("u1").via(Channel.EMAIL).build()); // u1 is in there already
        service.dispatchDue();

        // Then
        assertThat(notification.deliveries()).hasSize(1);
        assertThat(email.sent()).hasSize(1);
    }

    // ---------- throttling, quiet hours, scheduling ----------

    @Test
    @DisplayName("Retries of one message count once against the user's limit")
    void retriesCountOnceAgainstTheUsersLimit() {
        // Given: two SMS per hour, and both providers fail twice
        SendResult timeout = new SendResult.TransientFailure("timeout");
        smsPrimary.thenReturn(timeout, timeout);
        smsBackup.thenReturn(timeout, timeout);
        Delivery first = only(service.send(shipped("k1").via(Channel.SMS).build()));

        // When
        for (int second = 0; second < 4; second++) {
            service.dispatchDue();
            clock.advance(Duration.ofSeconds(1));
        }

        // Then
        assertThat(first.status()).isEqualTo(DeliveryStatus.SENT);

        // When
        Delivery second = only(service.send(shipped("k2").via(Channel.SMS).build()));
        service.dispatchDue();

        // Then
        assertThat(second.status()).isEqualTo(DeliveryStatus.SENT);
    }

    @Test
    @DisplayName("Nothing goes to a phone the user has signed out of, or to an address that has bounced meanwhile")
    void addressesAreCheckedAgainBeforeSending() {
        // Given
        Notification pushLater = service.send(shipped("k1").via(Channel.PUSH)
                .sendAt(clock.instant().plus(Duration.ofHours(1))).build());
        Notification emailLater = service.send(shipped("k2").via(Channel.EMAIL)
                .sendAt(clock.instant().plus(Duration.ofHours(1))).build());
        Notification emailNow = service.send(shipped("k3").via(Channel.EMAIL).build());
        service.dispatchDue();

        // When
        asha.removeDeviceToken("tok-phone");
        service.recordReceipt(only(emailNow).providerMessageId(), ReceiptStatus.BOUNCED, "no such mailbox");
        clock.advance(Duration.ofHours(1));
        service.dispatchDue();

        // Then
        assertThat(push.sent()).extracting(FakeProvider.SentMessage::address).containsExactly("tok-tablet");
        assertThat(pushLater.statusCounts()).containsEntry(DeliveryStatus.SUPPRESSED, 1L);
        assertThat(only(emailLater).status()).isEqualTo(DeliveryStatus.SUPPRESSED);
    }

    @Test
    @DisplayName("Rate limit defers NORMAL, suppresses LOW and never delays CRITICAL messages")
    void rateLimitDefersNormalMessagesSuppressesLowOnesAndNeverDelaysCritical() {
        // Given
        Notification first = service.send(shipped("k1").via(Channel.SMS).priority(Priority.NORMAL).build());
        Notification second = service.send(shipped("k2").via(Channel.SMS).priority(Priority.NORMAL).build());
        Notification third = service.send(shipped("k3").via(Channel.SMS).priority(Priority.NORMAL).build());
        Notification code = service.send(otp("k4", "123456"));

        // When
        service.dispatchDue();

        // Then
        assertThat(only(first).status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(only(second).status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(only(code).status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(only(third).status()).isEqualTo(DeliveryStatus.QUEUED);
        assertThat(only(third).readyAt()).isEqualTo(clock.instant().plus(Duration.ofMinutes(30)));

        // When
        asha.setPreference(Category.MARKETING, Channel.SMS, true);
        Notification promo = service.send(promo("k5").via(Channel.SMS).build());
        service.dispatchDue();

        // Then
        assertThat(only(promo).status()).isEqualTo(DeliveryStatus.SUPPRESSED);
        assertThat(only(promo).lastError()).isEqualTo("rate limited");

        // When
        clock.advance(Duration.ofMinutes(30));
        service.dispatchDue();

        // Then
        assertThat(only(third).status()).isEqualTo(DeliveryStatus.SENT);
    }

    @Test
    @DisplayName("Quiet hours hold interruptive messages until morning but not codes")
    void quietHoursHoldInterruptiveMessagesUntilMorningButNotCodes() {
        // Given
        UserProfile bilal = users.register(new UserProfile("u2", "bilal@example.com", "+15550000002",
                Locale.ENGLISH, ZoneId.of("America/New_York")));
        bilal.setQuietHours(new QuietHours(LocalTime.of(22, 0), LocalTime.of(7, 0)));
        clock.set(Instant.parse("2026-06-02T03:30:00Z")); // 23:30 in New York
        Notification shippedSms = service.send(NotificationRequest.builder("k1", Category.TRANSACTIONAL, "order-shipped")
                .to("u2").via(Channel.SMS).var("orderId", "7").priority(Priority.HIGH).build());
        Notification shippedEmail = service.send(NotificationRequest.builder("k2", Category.TRANSACTIONAL, "order-shipped")
                .to("u2").via(Channel.EMAIL).var("orderId", "7").var("name", "Bilal").priority(Priority.HIGH).build());
        Notification code = service.send(NotificationRequest.builder("k3", Category.SECURITY, "otp")
                .to("u2").via(Channel.SMS).var("code", "424242").priority(Priority.CRITICAL).build());

        // When
        service.dispatchDue();

        // Then
        assertThat(only(code).status()).isEqualTo(DeliveryStatus.SENT);
        assertThat(only(shippedEmail).status()).isEqualTo(DeliveryStatus.SENT); // email does not buzz
        assertThat(only(shippedSms).status()).isEqualTo(DeliveryStatus.QUEUED);
        assertThat(only(shippedSms).readyAt()).isEqualTo(Instant.parse("2026-06-02T11:00:00Z"));

        // When
        clock.set(Instant.parse("2026-06-02T11:00:00Z"));
        service.dispatchDue();

        // Then
        assertThat(only(shippedSms).status()).isEqualTo(DeliveryStatus.SENT);
    }

    @Test
    @DisplayName("Scheduled notification can be cancelled before it goes out")
    void scheduledNotificationCanBeCancelledBeforeItGoesOut() {
        // Given
        Notification notification = service.send(shipped("k1").via(Channel.EMAIL)
                .sendAt(clock.instant().plus(Duration.ofHours(1))).build());

        // When
        service.dispatchDue();

        // Then
        assertThat(only(notification).status()).isEqualTo(DeliveryStatus.QUEUED);

        assertThat(service.cancel(notification.id())).isEqualTo(1);
        assertThat(service.cancel(notification.id())).isZero();

        // When
        clock.advance(Duration.ofHours(1));
        service.dispatchDue();

        // Then
        assertThat(only(notification).status()).isEqualTo(DeliveryStatus.CANCELLED);
        assertThat(email.sent()).isEmpty();
    }

    @Test
    @DisplayName("Opting out after a campaign was scheduled is honoured")
    void optingOutAfterACampaignWasScheduledIsHonoured() {
        // Given
        asha.setPreference(Category.MARKETING, Channel.EMAIL, true);
        Notification promo = service.send(promo("k1").via(Channel.EMAIL)
                .sendAt(clock.instant().plus(Duration.ofDays(1))).build());
        asha.setPreference(Category.MARKETING, Channel.EMAIL, false);

        clock.advance(Duration.ofDays(1));

        // When
        service.dispatchDue();

        // Then
        assertThat(only(promo).status()).isEqualTo(DeliveryStatus.SUPPRESSED);
        assertThat(only(promo).lastError()).isEqualTo("user opted out");
        assertThat(email.sent()).isEmpty();
    }

    // ---------- inbox and receipts ----------

    @Test
    @DisplayName("In-app messages land in the inbox newest first")
    void inAppMessagesLandInTheInboxNewestFirst() {
        // When
        service.send(shipped("k1").via(Channel.IN_APP).build());
        service.send(shipped("k2").via(Channel.IN_APP).var("orderId", "43").build());
        service.dispatchDue();

        // Then
        List<InAppInbox.Item> items = inbox.items("u1");
        assertThat(items).extracting(InAppInbox.Item::body).containsExactly("Order 43 shipped", "Order 42 shipped");
        assertThat(inbox.unreadCount("u1")).isEqualTo(2);

        // When
        inbox.markRead("u1", items.getFirst().deliveryId());

        // Then
        assertThat(inbox.unreadCount("u1")).isEqualTo(1);
    }

    @Test
    @DisplayName("Receipts complete the status and hard bounces suppress the address")
    void receiptsCompleteTheStatusAndHardBouncesSuppressTheAddress() {
        // Given
        Notification first = service.send(shipped("k1").via(Channel.EMAIL).build());
        Notification second = service.send(shipped("k2").via(Channel.EMAIL).build());

        // When
        service.dispatchDue();

        // Then
        assertThat(service.recordReceipt(only(first).providerMessageId(), ReceiptStatus.DELIVERED, null)).isTrue();
        assertThat(service.recordReceipt(only(second).providerMessageId(), ReceiptStatus.BOUNCED, "no such mailbox")).isTrue();
        assertThat(service.recordReceipt(only(second).providerMessageId(), ReceiptStatus.DELIVERED, null)).isFalse();
        assertThat(service.recordReceipt("unknown-id", ReceiptStatus.DELIVERED, null)).isFalse();

        assertThat(only(first).status()).isEqualTo(DeliveryStatus.DELIVERED);
        assertThat(only(second).status()).isEqualTo(DeliveryStatus.FAILED);

        // When
        Notification third = service.send(shipped("k3").via(Channel.EMAIL).build());

        // Then
        assertThat(only(third).lastError()).isEqualTo("address on suppression list");
    }

    // ---------- concurrency ----------

    @Test
    @DisplayName("Concurrent retries of one request create one notification")
    void concurrentRetriesOfOneRequestCreateOneNotification() throws Exception {
        // Given
        NotificationRequest request = shipped("same-key").via(Channel.EMAIL).build();
        Set<Notification> results = ConcurrentHashMap.newKeySet();
        CountDownLatch start = new CountDownLatch(1);

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                pool.submit(() -> {
                    start.await();
                    results.add(service.send(request));
                    return null;
                });
            }
            start.countDown();
        }
        service.dispatchDue();

        // Then
        assertThat(results).hasSize(1);
        assertThat(email.sent()).hasSize(1);
    }

    @Test
    @DisplayName("Parallel workers send every delivery exactly once")
    void parallelWorkersSendEveryDeliveryExactlyOnce() {
        // Given
        for (int i = 0; i < 100; i++) {
            users.register(new UserProfile("bulk" + i, "bulk" + i + "@example.com", null, Locale.ENGLISH, ZoneOffset.UTC));
        }

        // When
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 100; i++) {
                String user = "bulk" + i;
                for (int j = 0; j < 5; j++) {
                    String key = user + "-" + j;
                    pool.submit(() -> service.send(NotificationRequest.builder(key, Category.TRANSACTIONAL, "order-shipped")
                            .to(user).via(Channel.EMAIL).var("orderId", key).var("name", user).build()));
                }
            }
        }

        // Then
        assertThat(service.dispatchDue(8)).isEqualTo(500);
        assertThat(email.sent()).hasSize(500);
        assertThat(email.calls()).isEqualTo(500);
        assertThat(email.sent().stream().map(FakeProvider.SentMessage::deliveryId).distinct()).hasSize(500);
    }

    @Test
    @DisplayName("Background workers deliver without manual dispatch")
    void backgroundWorkersDeliverWithoutManualDispatch() throws Exception {
        // Given
        FakeProvider liveEmail = new FakeProvider("email-live", Channel.EMAIL);
        Clock real = Clock.systemUTC();

        // When
        try (NotificationService live = NotificationService.builder(real, users, templates,
                new ChannelRouter(real, 3, Duration.ofSeconds(30)).register(liveEmail)).build()) {
            live.start(4);
            for (int i = 0; i < 50; i++) {
                live.send(shipped("live-" + i).via(Channel.EMAIL).build());
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (liveEmail.sent().size() < 50 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
        }

        // Then
        assertThat(liveEmail.sent()).hasSize(50);
    }

    private static final class SimulatedCrash extends Error {
    }
}
