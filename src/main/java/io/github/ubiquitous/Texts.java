package io.github.ubiquitous;

import com.intellij.DynamicBundle;
import com.intellij.openapi.application.ApplicationManager;
import io.github.ubiquitous.settings.AiSettings;

import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.ResourceBundle;

/** 화면 문구. 기본 파일은 영어이고, _ko 파일이 한국어다. 새 언어는 같은 키로 파일을 더하고 {@link #language}에 넣는다. */
public final class Texts {

    private static final ResourceBundle.Control CONTROL = ResourceBundle.Control.getNoFallbackControl(
            ResourceBundle.Control.FORMAT_PROPERTIES);

    private Texts() {
    }

    /** 문구의 {0}, {1} 자리에 args를 넣는다. */
    public static String get(String key, Object... args) {
        String text = bundle(language()).getString(key);
        // 바꾼 값에 {1}이 들어 있어도 다시 바꾸지 않도록 한 번에 바꾼다
        return args.length == 0 ? text : java.util.regex.Pattern.compile("\\{(\\d)}").matcher(text)
                .replaceAll(match -> java.util.regex.Matcher.quoteReplacement(String.valueOf(args[Integer.parseInt(match.group(1))])));
    }

    /** 화면 언어와 관계없이 정한 언어의 문구. */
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

    /** 운영체제의 형식을 쓰면 영어 화면에도 오전과 오후가 한국어로 나올 수 있다. */
    public static String dateTime(Date date) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale()).format(date);
    }

    public static String date(Date date) {
        return DateFormat.getDateInstance(DateFormat.MEDIUM, locale()).format(date);
    }

    private static Locale locale() {
        return korean() ? Locale.KOREA : Locale.US;
    }

    /** 설정에서 고르지 않았으면 IDE나 운영체제가 한국어일 때만 한국어로 보여 준다. */
    private static String language() {
        if (ApplicationManager.getApplication() != null) {
            String chosen = AiSettings.getInstance().getState().language;
            if (chosen != null && !chosen.isEmpty()) return chosen;
            if (DynamicBundle.getLocale().getLanguage().equals("ko")) return "ko";
        }
        return Locale.getDefault().getLanguage().equals("ko") ? "ko" : "en";
    }
}
