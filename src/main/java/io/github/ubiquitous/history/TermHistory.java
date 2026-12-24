package io.github.ubiquitous.history;

import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/** 용어 사전 파일의 여러 버전을 비교해 용어마다 무엇이 바뀌었는지 찾는다. */
public final class TermHistory {

    /** 파일의 한 버전. date가 null이면 아직 커밋하지 않은 지금의 내용이다. */
    public record Version(String markdown, @Nullable Date date, String author, String message) {
    }

    public enum Kind {ADDED, EDITED, DELETED}

    /** 바뀐 칸 하나. column은 그 버전의 파일에 적힌 열 제목이다. */
    public record Field(String column, String before, String after) {
    }

    /** 한 버전에서 용어 하나가 바뀐 내용. id가 같으면 이름이 바뀌었어도 같은 용어다. 추가와 삭제는 fields가 비어 있다. */
    public record Change(int id, Kind kind, Term term, List<Field> fields, Version version) {
    }

    private TermHistory() {
    }

    /**
     * versions는 최신순이며 첫 번째가 지금의 파일이다. 지금 있는 용어의 id는 parse한 순서다.
     * complete가 false이면 더 오래된 버전이 있다는 뜻이라, 마지막 버전의 용어를 새로 추가한 것으로 보지 않는다.
     */
    public static List<Change> of(List<Version> versions, boolean complete) {
        List<Change> changes = new ArrayList<>();
        Version newer = versions.getFirst();
        List<Term> terms = GlossaryMarkdown.parse(newer.markdown);
        int[] ids = new int[terms.size()];
        Arrays.setAll(ids, i -> i);
        int next = ids.length;
        for (Version older : versions.subList(1, versions.size())) {
            List<Term> before = GlossaryMarkdown.parse(older.markdown);
            // 충돌 표시가 남았거나 표가 깨진 버전이다. 모든 용어를 지웠다가 다시 더한 것으로 보지 않게 건너뛴다
            if (before.isEmpty()) continue;
            int[] matches = match(terms, before), olderIds = new int[before.size()];
            Arrays.fill(olderIds, -1);
            Map<String, String> titles = GlossaryMarkdown.titles(newer.markdown);
            for (int i = 0; i < terms.size(); i++) {
                if (matches[i] < 0) {
                    changes.add(new Change(ids[i], Kind.ADDED, terms.get(i), List.of(), newer));
                    continue;
                }
                olderIds[matches[i]] = ids[i];
                List<Field> fields = compare(before.get(matches[i]), terms.get(i), titles);
                if (!fields.isEmpty()) changes.add(new Change(ids[i], Kind.EDITED, terms.get(i), fields, newer));
            }
            for (int i = 0; i < before.size(); i++) {
                if (olderIds[i] >= 0) continue;
                olderIds[i] = next++;
                changes.add(new Change(olderIds[i], Kind.DELETED, before.get(i), List.of(), newer));
            }
            newer = older;
            terms = before;
            ids = olderIds;
        }
        if (complete) for (int i = 0; i < terms.size(); i++) changes.add(new Change(ids[i], Kind.ADDED, terms.get(i), List.of(), newer));
        return changes;
    }

    /** 확실한 것부터 짝을 짓는다. 용어와 코드 이름을 함께 바꿨으면 설명이 같은 것을 같은 용어로 본다. */
    private static int[] match(List<Term> after, List<Term> before) {
        int[] matches = new int[after.size()];
        Arrays.fill(matches, -1);
        boolean[] used = new boolean[before.size()];
        List<BiPredicate<Term, Term>> rules = List.of(
                (a, b) -> a.word().equals(b.word()) && a.code().equals(b.code()),
                (a, b) -> a.word().equalsIgnoreCase(b.word()),
                (a, b) -> a.code().equalsIgnoreCase(b.code()),
                (a, b) -> !a.description().isEmpty() && a.description().equals(b.description()));
        for (BiPredicate<Term, Term> rule : rules) {
            for (int i = 0; i < matches.length; i++) {
                for (int j = 0; j < used.length && matches[i] < 0; j++) {
                    if (used[j] || !rule.test(after.get(i), before.get(j))) continue;
                    matches[i] = j;
                    used[j] = true;
                }
            }
        }
        return matches;
    }

    private static List<Field> compare(Term before, Term after, Map<String, String> titles) {
        Set<String> columns = new LinkedHashSet<>(GlossaryMarkdown.ROLES);
        columns.addAll(after.extras().keySet());
        columns.addAll(before.extras().keySet());
        List<Field> fields = new ArrayList<>();
        for (String column : columns) {
            String old = before.get(column), now = after.get(column);
            if (!old.equals(now)) fields.add(new Field(titles.getOrDefault(column, column), old, now));
        }
        return fields;
    }
}
