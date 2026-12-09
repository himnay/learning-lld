package com.lld.bookstore;

import com.lld.bookstore.rating.RatingService;
import com.lld.bookstore.rating.RatingService.ReviewOrder;
import com.lld.bookstore.rating.RatingSummary;
import com.lld.bookstore.rating.ReviewView;
import com.lld.bookstore.support.TestStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static com.lld.bookstore.support.TestStore.TIDE_PB;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

class RatingTest {

    private final TestStore t = new TestStore();
    private final RatingService ratings = t.store.ratings;

    @Test
    @DisplayName("The Bayesian average needs evidence: one 5-star rating is pulled to 4.0, twenty averaging 4.8 stay near 4.5")
    void bayesianAverageNeedsEvidence() {
        // Given
        ratings.submit("r0", "W-CAFE", 5, null);
        for (int i = 1; i <= 20; i++) {
            ratings.submit("r" + i, "W-TIDE", i <= 16 ? 5 : 4, null);
        }
        for (int i = 21; i <= 30; i++) {
            ratings.submit("r" + i, "W-BREAD", 2, null);
        }

        // When
        RatingSummary cafe = ratings.summary("W-CAFE");
        RatingSummary tide = ratings.summary("W-TIDE");

        // Then
        assertThat(cafe.stars()).isEqualTo(5.0);
        assertThat(tide.stars()).isEqualTo(4.8);
        assertThat(ratings.prior().mean()).isCloseTo(121.0 / 31, within(1e-9));
        assertThat(cafe.bayesian()).isCloseTo(4.00, within(0.01));
        assertThat(tide.bayesian()).isCloseTo(4.50, within(0.01));
        assertThat(ratings.check()).isEmpty();
    }

    @Test
    @DisplayName("A customer has one review per book: rating again edits it, and the counts move rather than grow")
    void oneReviewPerCustomer() {
        // Given
        String first = ratings.submit("ann", "W-ORCHARD", 2, null);

        // When
        String second = ratings.submit("ann", "W-ORCHARD", 5, null);

        // Then
        assertThat(second).isEqualTo(first);
        assertThat(ratings.summary("W-ORCHARD").count()).isEqualTo(1);
        assertThat(ratings.summary("W-ORCHARD").average()).isEqualTo(5.0);
        assertThat(ratings.check()).isEmpty();
        assertThatThrownBy(() -> ratings.submit("ann", "W-ORCHARD", 6, null)).hasMessage("A rating is 1 to 5 stars, not 6");
        assertThatThrownBy(() -> ratings.submit("ann", "W-NOPE", 3, null)).hasMessage("There is no book W-NOPE");
    }

    @Test
    @DisplayName("A review with text waits for moderation and does not count until approved; a plain rating counts at once")
    void textWaitsForModeration() {
        // Given
        String review = ratings.submit("ann", "W-TIDE", 4, "A tight, clever mystery.");
        String plain = ratings.submit("bob", "W-TIDE", 3, null);
        int countBefore = ratings.summary("W-TIDE").count();

        // When
        ratings.moderate(review, true, null);

        // Then
        assertThat(countBefore).isEqualTo(1);
        assertThat(ratings.view(review).status()).isEqualTo(ReviewView.Status.PUBLISHED);
        assertThat(ratings.view(plain).status()).isEqualTo(ReviewView.Status.PUBLISHED);
        assertThat(ratings.summary("W-TIDE").count()).isEqualTo(2);
        assertThat(ratings.summary("W-TIDE").average()).isEqualTo(3.5);
        assertThat(ratings.reviews("W-TIDE", ReviewOrder.NEWEST)).extracting(ReviewView::id).containsExactlyInAnyOrder(review, plain);
    }

    @Test
    @DisplayName("While an edit waits for moderation the published version stays live; a rejected edit leaves it in place")
    void anEditWaitsWhileTheOldVersionStaysLive() {
        // Given
        String id = ratings.submit("ann", "W-TIDE", 4, "Lovely");
        ratings.moderate(id, true, null);
        ratings.submit("ann", "W-TIDE", 1, "Changed my mind");
        ReviewView waiting = ratings.view(id);

        // When
        ratings.moderate(id, false, "Contains a spoiler");

        // Then
        assertThat(waiting.stars()).isEqualTo(4);
        assertThat(waiting.text()).isEqualTo("Lovely");
        assertThat(waiting.editPending()).isTrue();
        ReviewView after = ratings.view(id);
        assertThat(after.stars()).isEqualTo(4);
        assertThat(after.editPending()).isFalse();
        assertThat(after.rejection()).isEqualTo("Contains a spoiler");
        assertThat(ratings.summary("W-TIDE").average()).isEqualTo(4.0);
        assertThatThrownBy(() -> ratings.moderate(id, true, null)).hasMessage("Review " + id + " has nothing waiting for moderation");
    }

    @Test
    @DisplayName("Most helpful ranks by the Wilson lower bound: 9 helpful votes of 10 beat 1 of 1")
    void helpfulVotesRankByWilson() {
        // Given
        String lucky = ratings.submit("a", "W-STARS", 5, null);
        String proven = ratings.submit("b", "W-STARS", 4, null);
        ratings.vote("v0", lucky, true);
        for (int i = 1; i <= 10; i++) {
            ratings.vote("v" + i, proven, i <= 9);
        }

        // When
        List<ReviewView> ranked = ratings.reviews("W-STARS", ReviewOrder.MOST_HELPFUL);

        // Then
        assertThat(ranked).extracting(ReviewView::id).containsExactly(proven, lucky);
        assertThat(RatingService.wilsonLowerBound(1, 1)).isCloseTo(0.21, within(0.01));
        assertThat(RatingService.wilsonLowerBound(9, 10)).isCloseTo(0.60, within(0.01));
        assertThat(RatingService.wilsonLowerBound(0, 0)).isZero();
    }

    @Test
    @DisplayName("Nobody votes on their own review or on an unpublished one, and voting again replaces the earlier vote")
    void votingRules() {
        // Given
        String id = ratings.submit("ann", "W-STARS", 5, null);
        String pending = ratings.submit("bob", "W-STARS", 2, "Too slow for me.");

        // When
        ratings.vote("cy", id, true);
        ratings.vote("cy", id, false);
        ratings.vote("dee", id, false);

        // Then
        assertThat(ratings.view(id).helpful()).isZero();
        assertThat(ratings.view(id).unhelpful()).isEqualTo(2);
        assertThatThrownBy(() -> ratings.vote("ann", id, true)).hasMessage("You cannot vote on your own review");
        assertThatThrownBy(() -> ratings.vote("cy", pending, true)).hasMessage("Review " + pending + " is not published");
    }

    @Test
    @DisplayName("Star percentages are whole numbers that always add up to 100, by the largest remainder method")
    void percentagesAlwaysAddUpTo100() {
        // Given
        ratings.submit("a", "W-BREAD", 3, null);
        ratings.submit("b", "W-BREAD", 4, null);
        ratings.submit("c", "W-BREAD", 5, null);

        // When
        RatingSummary summary = ratings.summary("W-BREAD");

        // Then
        assertThat(IntStream.rangeClosed(1, 5).map(summary::percent).boxed().toList()).containsExactly(0, 0, 33, 33, 34);
        assertThat(RatingService.percentages(new int[] {1, 2, 0, 0, 4})).containsExactly(14, 29, 0, 0, 57);
        assertThat(RatingService.percentages(new int[5])).containsOnly(0);
    }

    @Test
    @DisplayName("A review by someone who paid for the book is marked as a verified purchase, until that purchase is cancelled")
    void verifiedPurchasesAreMarked() {
        // Given
        var order = t.buy("ann", TIDE_PB);

        // When
        String annReview = ratings.submit("ann", "W-TIDE", 5, null);
        String bobReview = ratings.submit("bob", "W-TIDE", 1, null);

        // Then
        assertThat(ratings.view(annReview).verified()).isTrue();
        assertThat(ratings.view(bobReview).verified()).isFalse();
        t.store.orders.cancel(order.id(), TIDE_PB);
        ratings.submit("ann", "W-TIDE", 4, null);
        assertThat(ratings.view(annReview).verified()).isFalse();
    }
}
