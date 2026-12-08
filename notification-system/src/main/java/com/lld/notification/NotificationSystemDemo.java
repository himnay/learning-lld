package com.lld.notification;

import com.lld.notification.model.Category;
import com.lld.notification.model.Channel;
import com.lld.notification.model.Delivery;
import com.lld.notification.model.Notification;
import com.lld.notification.model.NotificationRequest;
import com.lld.notification.model.Priority;
import com.lld.notification.model.ReceiptStatus;
import com.lld.notification.provider.FakeProvider;
import com.lld.notification.provider.InAppInbox;
import com.lld.notification.provider.InAppProvider;
import com.lld.notification.resilience.ExponentialBackoff;
import com.lld.notification.resilience.RateLimiter;
import com.lld.notification.routing.ChannelRouter;
import com.lld.notification.service.NotificationService;
import com.lld.notification.template.Template;
import com.lld.notification.template.TemplateEngine;
import com.lld.notification.user.QuietHours;
import com.lld.notification.user.UserDirectory;
import com.lld.notification.user.UserProfile;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;

public final class NotificationSystemDemo {

    public static void main(String[] args) {
        DemoClock clock = new DemoClock(Instant.parse("2026-06-02T03:30:00Z"));
        TemplateEngine templates = templates();
        UserDirectory users = new UserDirectory();

        FakeProvider email = new FakeProvider("email-primary", Channel.EMAIL);
        FakeProvider smsPrimary = new FakeProvider("sms-primary", Channel.SMS);
        FakeProvider smsBackup = new FakeProvider("sms-backup", Channel.SMS);
        FakeProvider push = new FakeProvider("push-gateway", Channel.PUSH);
        InAppInbox inbox = new InAppInbox(100);
        ChannelRouter router = new ChannelRouter(clock, 3, Duration.ofMinutes(1))
                .register(email).register(smsPrimary).register(smsBackup).register(push)
                .register(new InAppProvider(inbox, clock));
        NotificationService service = NotificationService.builder(clock, users, templates, router)
                .backoff(ExponentialBackoff.withoutJitter(Duration.ofSeconds(2), Duration.ofMinutes(5)))
                .maxAttempts(4)
                .rateLimiter(new RateLimiter(Map.of(Channel.SMS, new RateLimiter.Limit(3, Duration.ofHours(1)))))
                .build();
        service.addListener(NotificationSystemDemo::print);

        UserProfile asha = users.register(new UserProfile("asha", "asha@example.com", "+15550000001", Locale.ENGLISH, ZoneOffset.UTC));
        asha.setAttribute("firstName", "Asha");
        asha.addDeviceToken("tok-asha-phone");
        UserProfile zoe = users.register(new UserProfile("zoe", "zoe@example.com", "+15550000003", Locale.CANADA_FRENCH,
                ZoneId.of("America/Toronto")));
        zoe.setAttribute("firstName", "Zoé");
        zoe.setQuietHours(new QuietHours(LocalTime.of(22, 0), LocalTime.of(7, 0)));

        section("1. Order shipped: email + push + in-app to Asha (UTC) and Zoé (fr-CA, 23:30 local, no device)");
        service.send(NotificationRequest.builder("order-42-shipped", Category.TRANSACTIONAL, "order-shipped")
                .to("asha", "zoe").via(Channel.EMAIL, Channel.PUSH, Channel.IN_APP)
                .var("orderId", "42").priority(Priority.HIGH).build());
        service.dispatchDue();
        System.out.println("   Zoé's email: " + email.sent().getLast().message().subject());

        section("2. Quiet hours: SMS to Zoé waits for 07:00 Toronto time, her login code does not");
        Notification sms = service.send(NotificationRequest.builder("order-42-sms", Category.TRANSACTIONAL, "order-shipped")
                .to("zoe").via(Channel.SMS).var("orderId", "42").priority(Priority.HIGH).build());
        service.send(otp("zoe", "login-zoe-1", "481516"));
        service.dispatchDue();
        System.out.println("   SMS waits until " + sms.deliveries().getFirst().readyAt());

        section("3. SMS primary is down: failover to the backup, circuit opens after 3 failures");
        smsPrimary.setDown(true);
        for (int i = 1; i <= 4; i++) {
            service.send(otp("asha", "login-asha-" + i, "00000" + i));
        }
        service.dispatchDue();
        System.out.println("   sms-primary calls: " + smsPrimary.calls() + ", circuit " + router.breakerState("sms-primary"));

        section("4. Email outage: retries after 2s, 4s, 8s, then the dead-letter queue, then a redrive");
        email.setDown(true);
        Notification receipt = service.send(NotificationRequest.builder("receipt-42", Category.TRANSACTIONAL, "order-shipped")
                .to("asha").via(Channel.EMAIL).var("orderId", "42").priority(Priority.NORMAL).build());
        for (int delay : new int[] {0, 2, 4, 8}) {
            clock.advance(Duration.ofSeconds(delay));
            service.dispatchDue();
        }
        System.out.println("   dead letters: " + service.deadLetters().size());
        email.setDown(false);
        clock.advance(Duration.ofMinutes(1));
        service.redrive(receipt.deliveries().getFirst().id());
        service.dispatchDue();

        section("5. Marketing is opt-in; rate limit is 3 SMS per hour per user");
        service.send(NotificationRequest.builder("promo-1", Category.MARKETING, "promo").to("asha").via(Channel.EMAIL)
                .var("discount", "20").priority(Priority.LOW).build());
        for (int i = 1; i <= 4; i++) {
            service.send(NotificationRequest.builder("update-" + i, Category.TRANSACTIONAL, "order-shipped").to("asha")
                    .via(Channel.SMS).var("orderId", "10" + i).priority(Priority.NORMAL).build());
        }
        service.dispatchDue();

        section("6. Provider webhook: hard bounce puts the address on the suppression list");
        Delivery lastEmail = receipt.deliveries().getFirst();
        service.recordReceipt(lastEmail.providerMessageId(), ReceiptStatus.BOUNCED, "mailbox does not exist");
        service.send(NotificationRequest.builder("receipt-43", Category.TRANSACTIONAL, "order-shipped")
                .to("asha").via(Channel.EMAIL).var("orderId", "43").build());

        section("7. Morning in Toronto: the deferred SMS goes out");
        clock.set(Instant.parse("2026-06-02T11:00:00Z"));
        service.dispatchDue();

        System.out.println();
        System.out.println("Inbox unread: Asha " + inbox.unreadCount("asha") + ", Zoé " + inbox.unreadCount("zoe"));
        System.out.println("Status counts: " + service.statusCounts());
    }

    private static NotificationRequest otp(String user, String key, String code) {
        return NotificationRequest.builder(key, Category.SECURITY, "otp").to(user).via(Channel.SMS)
                .var("code", code).priority(Priority.CRITICAL).build();
    }

    private static TemplateEngine templates() {
        TemplateEngine templates = new TemplateEngine();
        templates.register(new Template("order-shipped", Channel.EMAIL, Locale.ENGLISH,
                "Order {{orderId}} shipped", "Hi {{firstName}}, order {{orderId}} is on its way."));
        templates.register(new Template("order-shipped", Channel.EMAIL, Locale.FRENCH,
                "Commande {{orderId}} expédiée", "Bonjour {{firstName}}, la commande {{orderId}} est en route."));
        templates.register(new Template("order-shipped", Channel.SMS, Locale.ENGLISH, null, "Order {{orderId}} shipped"));
        templates.register(new Template("order-shipped", Channel.PUSH, Locale.ENGLISH, "Shipped", "Order {{orderId}} is on its way"));
        templates.register(new Template("order-shipped", Channel.IN_APP, Locale.ENGLISH, "Shipped", "Order {{orderId}} is on its way"));
        templates.register(new Template("otp", Channel.SMS, Locale.ENGLISH, null, "Your login code is {{code}}"));
        templates.register(new Template("promo", Channel.EMAIL, Locale.ENGLISH, "Weekend sale", "{{discount}}% off"));
        return templates;
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }

    private static void print(Delivery d) {
        System.out.println("   " + d.id() + " " + d.channel() + " -> " + d.address() + ": " + d.status()
                + (d.provider() == null ? "" : " via " + d.provider())
                + (d.lastError() == null ? "" : " (" + d.lastError() + ")"));
    }

    /** Settable clock so the demo can jump through backoff delays and time zones. */
    private static final class DemoClock extends Clock {
        private Instant now;

        DemoClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        void set(Instant instant) {
            now = instant;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
