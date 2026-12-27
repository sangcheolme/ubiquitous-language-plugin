package io.github.ubiquitous.source;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 용어 사전의 원본이 있는 곳. 팀원도 같은 원본을 쓰도록 설정이 아니라 용어 사전 파일에 적어 둔다.
 * hash는 원본에서 받은 표의 해시이며, 지금 표와 다르면 누가 파일을 직접 고친 것이다.
 */
public record SourceLink(String sourceId, String location, String hash) {

    private static final Pattern MARK = Pattern.compile(
            "<!-- ubiquitous-language source=([a-z-]+) location=([A-Za-z0-9_/.:-]+) hash=([0-9a-f]+) -->");
    /** 표시와 바로 아래의 안내 문장. */
    private static final Pattern INTRO = Pattern.compile(MARK.pattern() + "\\n(> [^\\n]*\\n)?\\n?");

    public static @Nullable SourceLink of(String markdown) {
        Matcher matcher = MARK.matcher(markdown);
        return matcher.find() ? new SourceLink(matcher.group(1), matcher.group(2), matcher.group(3)) : null;
    }

    /** 다른 버전의 플러그인이나 다른 플러그인이 연결한 원본이면 찾지 못할 수 있다. 위치가 망가졌으면 요청을 보내지 않는다. */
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

    /** 용어 표를 원본의 내용으로 바꾼다. 표가 아닌 글은 그대로 둔다. rows의 첫 행은 머리글이다. */
    public static String pull(String markdown, GlossarySource source, String location, List<List<String>> rows) {
        String plain = remove(markdown);
        // 팀원마다 화면 언어가 달라도 파일이 바뀌지 않게, 같은 원본이면 적혀 있는 안내를 그대로 둔다
        Matcher intro = INTRO.matcher(markdown);
        String notice = intro.find() && intro.group(1).equals(source.id()) && intro.group(2).equals(location) && intro.group(4) != null
                ? intro.group(4) : "> " + Texts.get("source.notice", source.name(), source.url(location)) + "\n";
        // 해시는 표만으로 계산하므로 안내를 넣기 전에 구할 수 있다
        String hash = GlossaryMarkdown.hash(GlossaryMarkdown.replaceTables(plain, "", rows));
        return GlossaryMarkdown.replaceTables(plain, "<!-- ubiquitous-language source=" + source.id() + " location=" + location
                + " hash=" + hash + " -->\n" + notice + "\n", rows);
    }

    /** 연결을 끊으면 파일이 다시 원본이 된다. */
    public static String remove(String markdown) {
        return INTRO.matcher(markdown).replaceAll("");
    }
}
