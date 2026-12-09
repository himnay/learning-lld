package com.lld.socialmedia.post;

import com.lld.socialmedia.SocialException;

import java.text.Normalizer;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns raw text into what a post stores. Text is NFC-normalised, so "é" typed as one code point or as "e" plus a
 * combining accent is the same text and the same length, and length is counted in code points, not UTF-16 chars: an
 * emoji outside the Basic Multilingual Plane counts once, not twice.
 */
public final class TextParser {

    public static final int MAX_LENGTH = 280;

    // A hashtag starts the text or follows a character that cannot belong to a word, a URL path or an HTML entity
    // ("site.example/#top" and "&#39;" are not hashtags), and must contain a letter ("#1" is not a hashtag).
    private static final Pattern HASHTAG = Pattern.compile("(?<![\\p{L}\\p{N}\\p{M}_&/#@])#([\\p{L}\\p{N}\\p{M}_]{1,100})");
    // A mention cannot follow a character that belongs to an email address ("ann@site.example" mentions no one) and
    // ends where a handle must end: "@ann's" mentions ann, "@ann_the_magnificent" (too long) mentions no one.
    private static final Pattern MENTION = Pattern.compile("(?<![\\p{L}\\p{N}_@])@([A-Za-z0-9_]{3,15})(?![A-Za-z0-9_@])");
    private static final Pattern LETTER = Pattern.compile("\\p{L}");

    private TextParser() {
    }

    /** Normalised, stripped text, or an exception explaining why it cannot be posted. */
    public static String clean(String raw) {
        if (raw == null) {
            throw new SocialException("A post needs some text");
        }
        String text = Normalizer.normalize(raw, Normalizer.Form.NFC).strip();
        boolean blank = text.codePoints().allMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp)
                || Character.getType(cp) == Character.FORMAT);
        if (blank) {
            throw new SocialException("A post needs some text");
        }
        int length = length(text);
        if (length > MAX_LENGTH) {
            throw new SocialException("A post is at most " + MAX_LENGTH + " characters, not " + length);
        }
        return text;
    }

    public static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    /** Hashtags in order of first appearance, lower case and NFKC-folded, each once. */
    public static Set<String> hashtags(String text) {
        Set<String> tags = new LinkedHashSet<>();
        Matcher matcher = HASHTAG.matcher(text);
        while (matcher.find()) {
            String tag = matcher.group(1);
            if (LETTER.matcher(tag).find()) {
                tags.add(Normalizer.normalize(tag, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT));
            }
        }
        return Collections.unmodifiableSet(tags);
    }

    /** Mentioned handles in order of first appearance, lower case, each once; whether they exist is checked later. */
    public static Set<String> mentions(String text) {
        Set<String> handles = new LinkedHashSet<>();
        Matcher matcher = MENTION.matcher(text);
        while (matcher.find()) {
            handles.add(matcher.group(1).toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableSet(handles);
    }

    /** The first {@code max} code points, with an ellipsis if anything was cut. */
    public static String snippet(String text, int max) {
        if (length(text) <= max) {
            return text;
        }
        return text.substring(0, text.offsetByCodePoints(0, max)).strip() + "…";
    }
}
