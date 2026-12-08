package com.lld.notification.template;

import com.lld.notification.model.Channel;
import com.lld.notification.model.Message;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Renders templates. Locale fallback: exact (fr-CA), then language (fr), then English. A missing
 * variable is an error at request time, not a half-filled message at send time. Values going into
 * an email body are HTML-escaped so user data cannot inject markup.
 */
public final class TemplateEngine {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z0-9_.]+)\\s*}}");
    private static final Locale FALLBACK = Locale.ENGLISH;

    private final Map<String, Template> templates = new ConcurrentHashMap<>();

    public void register(Template template) {
        templates.put(key(template.id(), template.channel(), template.locale()), template);
    }

    /** True if the template exists for the channel in the fallback language, so every user can be served. */
    public boolean has(String templateId, Channel channel) {
        return templates.containsKey(key(templateId, channel, FALLBACK));
    }

    public Message render(String templateId, Channel channel, Locale locale, Map<String, String> variables) {
        Template template = resolve(templateId, channel, locale);
        return new Message(
                fill(template.subject(), variables, false, templateId),
                fill(template.body(), variables, channel == Channel.EMAIL, templateId));
    }

    private Template resolve(String templateId, Channel channel, Locale locale) {
        for (Locale candidate : List.of(locale, Locale.forLanguageTag(locale.getLanguage()), FALLBACK)) {
            Template template = templates.get(key(templateId, channel, candidate));
            if (template != null) {
                return template;
            }
        }
        throw new IllegalArgumentException("No template '" + templateId + "' for " + channel);
    }

    private static String fill(String text, Map<String, String> variables, boolean escapeHtml, String templateId) {
        if (text == null) {
            return null;
        }
        Matcher matcher = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String name = matcher.group(1);
            String value = variables.get(name);
            if (value == null) {
                throw new IllegalArgumentException("Template '" + templateId + "' needs variable '" + name + "'");
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(escapeHtml ? escapeHtml(value) : value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    static String escapeHtml(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static String key(String templateId, Channel channel, Locale locale) {
        return templateId + "|" + channel + "|" + locale.toLanguageTag();
    }
}
