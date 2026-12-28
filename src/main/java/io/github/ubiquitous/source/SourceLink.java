package io.github.ubiquitous.source;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where the source of the glossary is. It is written in the glossary file, not in the settings, so that the whole team
 * uses the same source. {@code hash} is the hash of the table received from the source; if the current table differs,
 * someone edited the file directly.
 */
public record SourceLink(String sourceId, String location, String hash) {

    private static final Pattern MARK = Pattern.compile(
            "<!-- ubiquitous-language source=([a-z-]+) location=([A-Za-z0-9_/.:-]+) hash=([0-9a-f]+) -->");
    /** The marker and the notice right below it. */
    private static final Pattern INTRO = Pattern.compile(MARK.pattern() + "\\n(> [^\\n]*\\n)?\\n?");

    /** Left by git where a merge could not be resolved. */
    private static final Pattern CONFLICT = Pattern.compile("^(<{7}|>{7})( .*)?$", Pattern.MULTILINE);

    /** Two branches that fetched the source at different times conflict on the hash. */
    public static boolean conflicted(String markdown) {
        return CONFLICT.matcher(markdown).find();
    }

    public static @Nullable SourceLink of(String markdown) {
        Matcher matcher = MARK.matcher(markdown);
        return matcher.find() ? new SourceLink(matcher.group(1), matcher.group(2), matcher.group(3)) : null;
    }

    /**
     * The source may be missing if it was linked by another version or another plugin. If the location is broken, no
     * request is sent.
     */
    public GlossarySource source() throws IOException {
        for (GlossarySource source : GlossarySource.EP.getExtensionList()) {
            if (!source.id().equals(sourceId)) continue;
            if (!source.accepts(location)) throw new IOException(Texts.get("source.bad.location", source.name(), location));
            return source;
        }
        throw new IOException(Texts.get("source.unknown", sourceId));
    }

    public boolean sameAs(@Nullable SourceLink other) {
        return other != null && sourceId.equals(other.sourceId) && location.equals(other.location);
    }

    public boolean edited(String markdown) {
        return !hash.equals(GlossaryMarkdown.hash(markdown));
    }

    /**
     * Replaces the glossary table with the content of the source. Text outside the table stays. The first of {@code
     * rows} is the header.
     */
    public static String pull(String markdown, GlossarySource source, String location, List<List<String>> rows) {
        String plain = remove(markdown);
        // For the same source, keep the notice as written so that the file does not change with each member's UI
        // language
        Matcher intro = INTRO.matcher(markdown);
        String notice = intro.find() && intro.group(1).equals(source.id()) && intro.group(2).equals(location) && intro.group(4) != null
                ? intro.group(4) : "> " + Texts.get("source.notice", source.name(), source.url(location)) + "\n";
        // The hash covers only the table, so it can be computed before the notice is added
        String hash = GlossaryMarkdown.hash(GlossaryMarkdown.replaceTables(plain, "", rows));
        return GlossaryMarkdown.replaceTables(plain, "<!-- ubiquitous-language source=" + source.id() + " location=" + location
                + " hash=" + hash + " -->\n" + notice + "\n", rows);
    }

    /** Once unlinked, the file is the source again. */
    public static String remove(String markdown) {
        return INTRO.matcher(markdown).replaceAll("");
    }
}
