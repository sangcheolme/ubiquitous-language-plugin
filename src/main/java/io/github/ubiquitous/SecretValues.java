package io.github.ubiquitous;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds passwords and keys written as plain values. It guesses from the shape of the text and can be wrong, so its
 * answer is only a hint to the user.
 * <p>
 * It looks for names such as password and then reads only a short piece of text after each of them. Every repetition has
 * a limit, so that a strange file cannot make it slow.
 */
final class SecretValues {

    private static final String PASSWORD = "passw(?:or)?d|passwd|pwd|passphrase|passcode";
    private static final Pattern NAME = Pattern.compile("(?i)(" + PASSWORD + ")"
            // The longer names come first, because the first match counts
            + "|(?:api|access|private|secret|signing|encryption|account|master|auth)[._-]?key(?:[._-]?id)?"
            + "|connection[._-]?string|token|credentials?|secret");
    /** Known shapes of keys, whatever the name is. */
    private static final Pattern KNOWN = Pattern.compile("-----BEGIN [A-Z ]{0,30}PRIVATE KEY|\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b"
            + "|\\bgh[pousr]_[0-9A-Za-z]{30}|\\bgithub_pat_[0-9A-Za-z_]{30}|\\bglpat-[0-9A-Za-z_-]{20}|\\bxox[abeprs]-[0-9A-Za-z-]{10}"
            + "|\\bAIza[0-9A-Za-z_-]{35}|\\bsk-[0-9A-Za-z_-]{20}|\\bsk_live_[0-9A-Za-z]{16}|\\beyJ[0-9A-Za-z_-]{10,2000}\\.eyJ");
    /** scheme://user:password@host */
    private static final Pattern LOGIN = Pattern.compile("://[^\\s/:@\"'<>]{0,100}:([^\\s/@\"'<>]{3,200})@");

    /** DB_PASSWORD_PROD is a password too, but password_length is not. */
    private static final String SUFFIX = "(?:[._-]?(?:\\d{1,3}|prod|production|dev|development|test|staging|local|default|value))?";
    private static final String GAP = "[ \\t]{0,20}", BREAK = "\\s{0,80}";
    /** password: x, "password":"x", password = x, password: String = x, ["password"] = x, password := x, password => x */
    private static final Pattern ASSIGNED = Pattern.compile("(?i)" + SUFFIX + "[\"'`]?]?" + GAP
            + "(?::" + GAP + "[\\w?<>.]{1,40}" + GAP + "=(?![=>])"
            + "|:=|=>|:|=(?![=~]))" + GAP + "(?:[|>][+-]?\\d?" + GAP + "\\r?\\n" + BREAK + ")?");
    /** name="password" value="x", and name: PASSWORD with value: x on the next line */
    private static final Pattern PAIRED = Pattern.compile("(?i)" + SUFFIX + "[\"']?,?" + BREAK + "[\"']?value[\"']?" + GAP + "[:=]" + GAP);
    /** value="x" name="password" */
    private static final Pattern PAIRED_BEFORE =
            Pattern.compile("(?i)value[\"']?" + GAP + "[:=]" + GAP
                    + "[\"']([^\"'\\n]{1,200})[\"'],?" + BREAK + "[\"']?(?:name|key)[\"']?" + GAP
                    + "[:=]" + GAP + "[\"']?[\\w.-]{0,60}$");
    private static final Pattern ELEMENT = Pattern.compile("(?i)" + SUFFIX + ">\\s{0,40}([^<\\s]{1,300})\\s{0,40}</");
    /** variable "db_password" { default = "x" } in Terraform */
    private static final Pattern BLOCK = Pattern.compile("(?i)" + SUFFIX + "\"" + GAP + "\\{[^}]{0,300}?\\bdefault" + GAP + "=" + GAP);
    /** getenv("DB_PASSWORD", "x") */
    private static final Pattern ARGUMENT = Pattern.compile("(?i)" + SUFFIX + "[\"']" + GAP + "," + GAP + "(?=[\"'])");
    /** --password x, ENV DB_PASSWORD x, PASSWORD 'x' in SQL */
    private static final Pattern SPACED = Pattern.compile("[ \\t]{1,20}");
    private static final Pattern SPACED_BEFORE = Pattern.compile("(?:--[\\w-]{0,40}|\\b(?:ENV|ARG)[ \\t]{1,5}\\w{0,40})$");

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$[{(].*|\\$[A-Z_][A-Z0-9_]*|\\$[a-z_]+\\.[\\w.]+|#\\{.*|\\{.*|\\[.*"
            + "|%[\\w({].*|<.*"
            + "|\\*+|[xX]{3,}|\\.{3,}|ENC\\(.*|![A-Z].*|!vault.*|@\\w+/.*", Pattern.DOTALL);
    private static final Pattern WORD = Pattern.compile("(?i)null|none|nil|true|false|undefined|string|required|optional|bearer|basic");
    /** What can follow a value without quotes. A sentence is a label, not a password. */
    private static final Pattern END = Pattern.compile("[ \\t]{0,200}(?:$|[\\r\\n,;&)}\\]\"'`<|\\\\]|#|//|--|[\\w.-]{1,60}=)");

    private SecretValues() {
    }

    /** With {@code code}, only values in quotes count, because password = request is not a password there. */
    static boolean in(String text, boolean code) {
        if (KNOWN.matcher(text).find()) return true;
        for (Matcher login = LOGIN.matcher(text); login.find(); ) {
            if (!PLACEHOLDER.matcher(login.group(1)).matches() && !login.group(1).matches("\\d{1,5}")) return true;
        }
        Matcher name = NAME.matcher(text);
        while (name.find()) if (hasValue(text, name.start(), name.end(), name.group(1) != null, code)) return true;
        return false;
    }

    private static boolean hasValue(String text, int start, int end, boolean password, boolean code) {
        for (Pattern pattern : new Pattern[]{ASSIGNED, PAIRED, BLOCK}) {
            Matcher matcher = at(pattern, text, end);
            if (matcher.lookingAt() && isSecret(text, matcher.end(), password, code)) return true;
        }
        Matcher element = at(ELEMENT, text, end);
        if (element.lookingAt() && isSecret(element.group(1), password)) return true;
        Matcher argument = at(ARGUMENT, text, end);
        // A list such as "password", "username" has the same shape, so a digit or a symbol is needed
        if (argument.lookingAt() && isSecret(text, argument.end(), password, code)
                && quoted(text, argument.end()).matches("(?s).*[^\\p{L}_.\\s-].*")) return true;
        String before = text.substring(Math.max(0, start - 60), start);
        Matcher spaced = at(SPACED, text, end);
        if (spaced.lookingAt() && spaced.end() < text.length() && (SPACED_BEFORE.matcher(before).find() && !code
                || text.charAt(spaced.end()) == '\'') && isSecret(text, spaced.end(), password, code)) return true;
        Matcher paired = PAIRED_BEFORE.matcher(text.substring(Math.max(0, start - 400), start));
        return end < text.length() && "\"'".indexOf(text.charAt(end)) >= 0 && paired.find() && isSecret(paired.group(1), password);
    }

    private static Matcher at(Pattern pattern, String text, int start) {
        return pattern.matcher(text).region(start, Math.min(text.length(), start + 800));
    }

    /** Whether the value starting at {@code start} is a secret. */
    private static boolean isSecret(String text, int start, boolean password, boolean code) {
        if (start >= text.length()) return false;
        if ("\"'`".indexOf(text.charAt(start)) >= 0) return isSecret(quoted(text, start), password);
        if (code) return false;
        int end = start;
        while (end < text.length() && end - start < 300 && !Character.isWhitespace(text.charAt(end))
                && ",;&\"'`<>)}]".indexOf(text.charAt(end)) < 0) end++;
        String value = text.substring(start, end);
        // The # of a comment after an empty value
        if (value.equals("#")) return false;
        return isSecret(value, password) && END.matcher(text).region(end, Math.min(text.length(), end + 300)).lookingAt();
    }

    /** The text in quotes starting at {@code start}, on one line. */
    private static String quoted(String text, int start) {
        char quote = text.charAt(start);
        int end = start + 1;
        while (end < text.length() && end - start < 300 && text.charAt(end) != quote && text.charAt(end) != '\n') {
            end += text.charAt(end) == '\\' ? 2 : 1;
        }
        return text.substring(start + 1, Math.min(end, text.length()));
    }

    private static boolean isSecret(String value, boolean password) {
        if (value.length() < 4 || PLACEHOLDER.matcher(value).matches() || WORD.matcher(value).matches()) return false;
        // A label or a message, such as "Enter your password" or its translation
        if (value.chars().anyMatch(c -> c > 127 || Character.isWhitespace(c))) return false;
        // A number of tokens or seconds
        if (!password && value.matches("[\\d.]+[a-z]{0,2}")) return false;
        // The name of a setting or a label, such as "user.password" or "Password"
        return !(value.matches("[A-Za-z_.:/-]+") && NAME.matcher(value.toLowerCase(Locale.ROOT)).find());
    }
}
