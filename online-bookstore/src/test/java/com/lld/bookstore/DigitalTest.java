package com.lld.bookstore;

import com.lld.bookstore.digital.Download;
import com.lld.bookstore.digital.Library;
import com.lld.bookstore.model.Format;
import com.lld.bookstore.order.Order;
import com.lld.bookstore.support.TestStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static com.lld.bookstore.support.TestStore.ORCHARD_EB;
import static com.lld.bookstore.support.TestStore.TIDE_EB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

class DigitalTest {

    private final TestStore t = new TestStore();
    private final Library library = t.store.library;

    @Test
    @DisplayName("A customer reads on at most five devices; registering one again changes nothing")
    void devicesAreLimited() {
        // Given
        for (int i = 1; i <= 5; i++) {
            library.registerDevice("ann", "ann-device-" + i);
        }

        // When
        Throwable sixth = catchThrowable(() -> library.registerDevice("ann", "ann-device-6"));
        library.registerDevice("ann", "ann-device-1");

        // Then
        assertThat(sixth).isInstanceOf(BookstoreException.class).hasMessage("You have 5 devices already: remove one to add ann-device-6");
        assertThat(library.devices("ann")).hasSize(5);
    }

    @Test
    @DisplayName("Only two devices can be removed in any 30 days, so one account cannot be rotated across many readers")
    void removingDevicesIsRateLimited() {
        // Given
        for (int i = 1; i <= 5; i++) {
            library.registerDevice("ann", "d" + i);
        }
        library.removeDevice("ann", "d1");
        t.advance(Duration.ofDays(10));
        library.removeDevice("ann", "d2");

        // When
        Throwable third = catchThrowable(() -> library.removeDevice("ann", "d3"));
        t.advance(Duration.ofDays(20));
        library.removeDevice("ann", "d3");

        // Then
        assertThat(third).hasMessage("You can remove 2 devices every 30 days; the next removal is possible on 2026-04-01");
        assertThat(library.devices("ann")).containsExactly("d4", "d5");
    }

    @Test
    @DisplayName("A signed link downloads the e-book once, watermarked with its owner")
    void aSignedLinkDownloadsOnce() {
        // Given
        Order order = t.buy("ann", ORCHARD_EB);
        library.registerDevice("ann", "ann-reader");
        String link = library.downloadLink("ann", ORCHARD_EB, "ann-reader");

        // When
        Download download = library.redeem(link);

        // Then
        assertThat(download).isEqualTo(new Download(ORCHARD_EB, "ann-reader", "Licensed to ann (order " + order.id() + ")"));
        assertThatThrownBy(() -> library.redeem(link)).hasMessage("This download link has already been used");
        assertThat(library.license("ann", ORCHARD_EB)).map(Library.License::downloads).contains(1);
        assertThatThrownBy(() -> library.downloadLink("ann", ORCHARD_EB, "ann-phone"))
                .hasMessage("Register device ann-phone before downloading to it");
        assertThatThrownBy(() -> library.downloadLink("bob", ORCHARD_EB, "bob-reader"))
                .hasMessage("The Clockwork Orchard (e-book) is not in your library");
    }

    @Test
    @DisplayName("A link that was altered, spliced from two links, malformed or past its five minutes is refused")
    void tamperedOrExpiredLinksAreRefused() {
        // Given
        t.buy("ann", ORCHARD_EB, TIDE_EB);
        library.registerDevice("ann", "ann-reader");
        String orchard = library.downloadLink("ann", ORCHARD_EB, "ann-reader");
        String tide = library.downloadLink("ann", TIDE_EB, "ann-reader");
        String[] a = orchard.split("\\.");
        String[] b = tide.split("\\.");

        // When
        String altered = a[0] + "." + a[1] + "." + (a[2].charAt(0) == 'A' ? 'B' : 'A') + a[2].substring(1);
        String spliced = a[0] + "." + b[1] + "." + a[2];

        // Then
        assertThatThrownBy(() -> library.redeem(altered)).hasMessage("This download link has been tampered with");
        assertThatThrownBy(() -> library.redeem(spliced)).hasMessage("This download link has been tampered with");
        assertThatThrownBy(() -> library.redeem("garbage")).hasMessage("This is not a download link");
        t.advance(Duration.ofMinutes(5));
        assertThatThrownBy(() -> library.redeem(orchard)).hasMessage("This download link has expired: ask for a new one");
    }

    @Test
    @DisplayName("Signing keys rotate without breaking links handed out just before; a key two rotations old is retired")
    void keysRotateWithoutBreakingFreshLinks() {
        // Given
        t.buy("ann", ORCHARD_EB);
        library.registerDevice("ann", "ann-reader");
        String justBefore = library.downloadLink("ann", ORCHARD_EB, "ann-reader");
        String spare = library.downloadLink("ann", ORCHARD_EB, "ann-reader");

        // When
        library.signer().rotate();
        Download stillGood = library.redeem(justBefore);
        library.signer().rotate();
        Throwable retired = catchThrowable(() -> library.redeem(spare));

        // Then
        assertThat(stillGood.isbn()).isEqualTo(ORCHARD_EB);
        assertThat(retired).hasMessage("This download link was signed with a retired key: ask for a new one");
        assertThat(library.redeem(library.downloadLink("ann", ORCHARD_EB, "ann-reader")).deviceId()).isEqualTo("ann-reader");
    }

    @Test
    @DisplayName("A link dies with its licence or its device: links are checked against both when used, not only when signed")
    void aLinkDiesWithItsLicenceOrDevice() {
        // Given
        Order order = t.buy("ann", ORCHARD_EB, TIDE_EB);
        library.registerDevice("ann", "ann-reader");
        String orchard = library.downloadLink("ann", ORCHARD_EB, "ann-reader");
        String tide = library.downloadLink("ann", TIDE_EB, "ann-reader");

        // When
        t.store.orders.returnEbook(order.id(), ORCHARD_EB);
        library.removeDevice("ann", "ann-reader");

        // Then
        assertThatThrownBy(() -> library.redeem(orchard)).hasMessage("The Clockwork Orchard (e-book) is no longer in your library");
        assertThatThrownBy(() -> library.redeem(tide)).hasMessage("Device ann-reader is no longer registered");
        assertThatThrownBy(() -> library.downloadLink("ann", ORCHARD_EB, "ann-reader"))
                .hasMessage("The Clockwork Orchard (e-book) is not in your library");
    }

    @Test
    @DisplayName("A withdrawn e-book stays readable for those who own it, though nobody can buy it or find it any more")
    void aWithdrawnEbookStaysReadable() {
        // Given
        t.buy("ann", ORCHARD_EB);
        library.registerDevice("ann", "ann-reader");

        // When
        t.store.withdraw(ORCHARD_EB);

        // Then
        assertThat(library.owns("ann", ORCHARD_EB)).isTrue();
        assertThat(library.redeem(library.downloadLink("ann", ORCHARD_EB, "ann-reader")).isbn()).isEqualTo(ORCHARD_EB);
        assertThatThrownBy(() -> t.buy("bob", ORCHARD_EB)).hasMessage("The Clockwork Orchard (e-book) is no longer sold");
        assertThat(t.search("clockwork orchard").hits().getFirst().formats()).containsExactly(Format.HARDCOVER, Format.PAPERBACK);
    }

    @Test
    @DisplayName("Used links are forgotten once they expire, which is safe because an expired link is refused anyway")
    void usedLinksAreForgottenAfterExpiry() {
        // Given
        t.buy("ann", ORCHARD_EB);
        library.registerDevice("ann", "ann-reader");
        String link = library.downloadLink("ann", ORCHARD_EB, "ann-reader");
        library.redeem(link);
        t.advance(Duration.ofMinutes(6));

        // When
        int forgotten = library.sweepUsedLinks();

        // Then
        assertThat(forgotten).isEqualTo(1);
        assertThatThrownBy(() -> library.redeem(link)).hasMessage("This download link has expired: ask for a new one");
    }
}
