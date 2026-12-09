package com.lld.socialmedia;

import com.lld.socialmedia.post.Post;
import com.lld.socialmedia.post.TextParser;
import com.lld.socialmedia.support.MutableClock;
import com.lld.socialmedia.support.TestPlatform;
import com.lld.socialmedia.user.User;
import com.lld.socialmedia.user.UserService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TextTest {

    @Test
    @DisplayName("Hashtags need a letter, skip URL anchors, HTML entities and doubled marks, are folded to lower case and listed once")
    void hashtagRules() {
        // Given
        String text = "Loving #Java and #java, not #2026 or site.example/#top or &#39; or ##double, "
                + "but #Café2026, #2026olympics and #end!";

        // When
        Set<String> tags = TextParser.hashtags(text);

        // Then
        assertThat(tags).containsExactly("java", "café2026", "2026olympics", "end");
    }

    @Test
    @DisplayName("Mentions skip email addresses and over-long handles, stop at punctuation, ignore unknown users and list each user once")
    void mentionRules() {
        // Given
        TestPlatform t = new TestPlatform();
        t.users("ann", "bob", "cal");

        // When
        Post post = t.post("ann", "Thanks @Bob, and @cal's idea; mail ann@site.example, @verylonghandle_xx, @zed or @bob again");

        // Then
        assertThat(TextParser.mentions(post.text())).containsExactly("bob", "cal", "zed");
        assertThat(post.mentions()).containsExactly("bob", "cal");
    }

    @Test
    @DisplayName("Length is counted in code points after NFC normalisation, so an emoji or an accented letter counts once")
    void lengthCountsCodePointsAfterNormalisation() {
        // Given
        String decomposed = "é".repeat(280);
        String emoji = "😀".repeat(280);

        // When
        String composed = TextParser.clean(decomposed);
        String smiles = TextParser.clean(emoji);

        // Then
        assertThat(decomposed).hasSize(560);
        assertThat(composed).isEqualTo("é".repeat(280));
        assertThat(smiles).hasSize(560);
        assertThat(TextParser.length(smiles)).isEqualTo(280);
        assertThatThrownBy(() -> TextParser.clean(emoji + "!"))
                .isInstanceOf(SocialException.class)
                .hasMessage("A post is at most 280 characters, not 281");
    }

    @Test
    @DisplayName("Text that is missing, blank or made only of invisible characters is refused")
    void blankTextIsRefused() {
        // Given
        List<String> blanks = Arrays.asList(null, "", "   ", "\n\t", "​​", "  ⁠");

        // When / Then
        assertThat(blanks).allSatisfy(blank -> assertThatThrownBy(() -> TextParser.clean(blank))
                .isInstanceOf(SocialException.class)
                .hasMessage("A post needs some text"));
    }

    @Test
    @DisplayName("Handles are case-insensitive, three to fifteen letters, digits or underscores, and unique")
    void handleRules() {
        // Given
        UserService users = new UserService(new MutableClock(TestPlatform.START));

        // When
        User ann = users.register("Ann", "Ann");

        // Then
        assertThat(ann.handle()).isEqualTo("ann");
        assertThat(users.user("@ANN")).isEqualTo(ann);
        assertThatThrownBy(() -> users.register("ann", "Another Ann")).hasMessage("The handle @ann is taken");
        assertThatThrownBy(() -> users.register("al", "Al"))
                .hasMessage("A handle is 3 to 15 letters, digits or underscores, not \"al\"");
        assertThatThrownBy(() -> users.register("bob smith", "Bob"))
                .hasMessage("A handle is 3 to 15 letters, digits or underscores, not \"bob smith\"");
        assertThatThrownBy(() -> users.register("bob", " ")).hasMessage("A display name is 1 to 50 characters");
        assertThatThrownBy(() -> users.user("zed")).hasMessage("There is no user @zed");
    }
}
