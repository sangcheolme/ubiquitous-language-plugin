package io.github.ubiquitous;

import com.intellij.DynamicBundle;
import com.intellij.openapi.application.ApplicationManager;
import io.github.ubiquitous.settings.AiSettings;

import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.ResourceBundle;

/**
 * UI text. The default bundle is English and the _ko bundle is Korean. To add a language, add a bundle with the same
 * keys and register it in {@link #language}.
 */
public final class Texts {

    private static final ResourceBundle.Control CONTROL = ResourceBundle.Control.getNoFallbackControl(
            ResourceBundle.Control.FORMAT_PROPERTIES);

    private Texts() {
    }

    /** Puts {@code args} in place of {0} and {1} in the text. */
    public static String get(String key, Object... args) {
        String text = bundle(language()).getString(key);
        // Replaces everything in one pass so that a {1} inside an inserted value is not replaced again
        return args.length == 0 ? text : java.util.regex.Pattern.compile("\\{(\\d)}").matcher(text)
                .replaceAll(match -> java.util.regex.Matcher.quoteReplacement(String.valueOf(args[Integer.parseInt(match.group(1))])));
    }

    /** The text in the given language, whatever the UI language is. */
    public static String in(String language, String key) {
        return bundle(language).getString(key);
    }

    static ResourceBundle bundle(String language) {
        return ResourceBundle.getBundle("messages.UbiquitousBundle", "ko".equals(language) ? Locale.KOREAN : Locale.ROOT,
                Texts.class.getClassLoader(), CONTROL);
    }

    public static boolean korean() {
        return "ko".equals(language());
    }

    /** The operating system format could show Korean AM and PM markers on an English screen. */
    public static String dateTime(Date date) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale()).format(date);
    }

    public static String date(Date date) {
        return DateFormat.getDateInstance(DateFormat.MEDIUM, locale()).format(date);
    }

    private static Locale locale() {
        return korean() ? Locale.KOREA : Locale.US;
    }

    /** Without a choice in the settings, Korean is used only when the IDE or the operating system is in Korean. */
    private static String language() {
        if (ApplicationManager.getApplication() != null) {
            String chosen = AiSettings.getInstance().getState().language;
            if (chosen != null && !chosen.isEmpty()) return chosen;
            if (DynamicBundle.getLocale().getLanguage().equals("ko")) return "ko";
        }
        return Locale.getDefault().getLanguage().equals("ko") ? "ko" : "en";
    }
}
