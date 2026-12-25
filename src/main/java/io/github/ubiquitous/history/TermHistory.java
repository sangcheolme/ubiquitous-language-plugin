package io.github.ubiquitous.history;

import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/** 용어 사전 파일의 여러 버전을 비교해 용어마다 무엇이 바뀌었는지 찾는다. */
public final class TermHistory {

    /**
     * 파일의 한 버전. date가 null이면 아직 커밋하지 않은 지금의 내용이다.
     * revision은 IDE에서 열 수 있는 커밋 번호이며, 없으면 비어 있다.
     * parents는 이 버전이 고친 앞 버전들의 revision이다. 비어 있으면 목록에서 바로 다음 버전을 고친 것으로 본다.
     */
    public record Version(String markdown, @Nullable Date date, String author, String message, String revision, List<String> parents) {

        public Version(String markdown, @Nullable Date date, String author, String message) {
            this(markdown, date, author, message, "", List.of());
        }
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

    /** 한 버전의 용어. ids는 더 새로운 버전에서 이어받는다. before는 이 버전이 고친 앞 버전들이다. */
    private static final class Node {
        final Version version;
        final List<Term> terms;
        final int[] ids;
        List<Node> before = List.of();
        List<int[]> matches = List.of();

        Node(Version version) {
            this.version = version;
            terms = GlossaryMarkdown.parse(version.markdown);
            ids = new int[terms.size()];
            Arrays.fill(ids, -1);
        }
    }

    /**
     * versions는 최신순이며 첫 번째가 지금의 파일이다. 지금 있는 용어의 id는 parse한 순서다.
     * complete가 false이면 더 오래된 버전이 있다는 뜻이라, 마지막 버전의 용어를 새로 추가한 것으로 보지 않는다.
     */
    public static List<Change> of(List<Version> versions, boolean complete) {
        List<Node> nodes = versions.stream().map(Node::new).toList();
        // 더 새로운 버전을 모두 본 뒤에 번호를 정해야, 여러 브랜치로 갈라졌던 용어가 하나로 이어진다
        int next = 0;
        for (int i = 0; i < nodes.size(); i++) {
            Node node = nodes.get(i);
            for (int k = 0; k < node.ids.length; k++) if (node.ids[k] < 0) node.ids[k] = next++;
            // 충돌 표시가 남았거나 표가 깨진 버전이다. 모든 용어를 지웠다가 다시 더한 것으로 보지 않게 건너뛴다
            if (i > 0 && node.terms.isEmpty()) continue;
            Set<Node> before = new LinkedHashSet<>();
            collect(nodes, i, before, new HashSet<>());
            node.before = List.copyOf(before);
            node.matches = node.before.stream().map(older -> match(node.terms, older.terms)).toList();
            for (int b = 0; b < node.before.size(); b++) {
                int[] ids = node.before.get(b).ids, matches = node.matches.get(b);
                for (int k = 0; k < matches.length; k++) if (matches[k] >= 0 && ids[matches[k]] < 0) ids[matches[k]] = node.ids[k];
            }
        }
        List<Change> changes = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) if (i == 0 || !nodes.get(i).terms.isEmpty()) compare(nodes.get(i), complete, changes);
        // 합친 이력은 브랜치별로 묶여 있어 날짜가 뒤섞인다. 가장 최근에 고친 사람을 알 수 있게 날짜순으로 놓는다
        if (versions.stream().anyMatch(version -> !version.parents.isEmpty())) {
            changes.sort(Comparator.comparing(change -> change.version.date, Comparator.nullsFirst(Comparator.reverseOrder())));
        }
        return changes;
    }

    /** 고친 앞 버전을 찾는다. 읽을 수 없는 버전이면 그보다 앞의 버전과 비교한다. */
    private static void collect(List<Node> nodes, int index, Set<Node> before, Set<Integer> seen) {
        List<Integer> parents = new ArrayList<>();
        for (String parent : nodes.get(index).version.parents) {
            for (int i = index + 1; i < nodes.size(); i++) {
                if (!nodes.get(i).version.revision.equals(parent)) continue;
                parents.add(i);
                break;
            }
        }
        if (parents.isEmpty() && index + 1 < nodes.size()) parents.add(index + 1);
        for (int parent : parents) {
            if (!seen.add(parent)) continue;
            if (nodes.get(parent).terms.isEmpty()) collect(nodes, parent, before, seen);
            else before.add(nodes.get(parent));
        }
    }

    /** 브랜치를 합친 버전이면, 합친 브랜치 어디에도 없던 내용만 그 버전에서 바뀐 것이다. */
    private static void compare(Node node, boolean complete, List<Change> changes) {
        if (node.before.isEmpty() && !complete) return;
        Map<String, String> titles = GlossaryMarkdown.titles(node.version.markdown);
        for (int i = 0; i < node.terms.size(); i++) {
            List<Field> fields = null;
            for (int b = 0; b < node.before.size(); b++) {
                int match = node.matches.get(b)[i];
                if (match < 0) continue;
                List<Field> changed = compare(node.before.get(b).terms.get(match), node.terms.get(i), titles);
                if (fields == null) fields = changed;
                else fields = fields.stream().filter(field -> changed.stream().anyMatch(other -> other.column.equals(field.column))).toList();
            }
            if (fields == null) changes.add(new Change(node.ids[i], Kind.ADDED, node.terms.get(i), List.of(), node.version));
            else if (!fields.isEmpty()) changes.add(new Change(node.ids[i], Kind.EDITED, node.terms.get(i), fields, node.version));
        }
        if (node.before.isEmpty()) return;
        Node first = node.before.getFirst();
        for (int i = 0; i < first.terms.size(); i++) {
            int index = i, id = first.ids[i];
            if (Arrays.stream(node.matches.getFirst()).anyMatch(match -> match == index)) continue;
            // 한 브랜치에서 이미 지웠으면 합친 버전에서 지운 것이 아니다
            if (node.before.stream().allMatch(older -> Arrays.stream(older.ids).anyMatch(other -> other == id))) {
                changes.add(new Change(id, Kind.DELETED, first.terms.get(i), List.of(), node.version));
            }
        }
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
