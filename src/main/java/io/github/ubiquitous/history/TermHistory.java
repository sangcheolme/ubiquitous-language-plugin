package io.github.ubiquitous.history;

import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

/** Compares versions of the glossary file and finds what changed in each term. */
public final class TermHistory {

    /**
     * One version of the file. A null {@code date} means the current content, not committed yet. {@code revision} is a
     * commit the IDE can open, or empty. {@code parents} are the revisions of the versions this one changed; when
     * empty, it is taken to change the next version in the list.
     */
    public record Version(String markdown, @Nullable Date date, String author, String message, String revision, List<String> parents) {

        public Version(String markdown, @Nullable Date date, String author, String message) {
            this(markdown, date, author, message, "", List.of());
        }
    }

    public enum Kind {ADDED, EDITED, DELETED}

    /** One changed cell. {@code column} is the column title in that version of the file. */
    public record Field(String column, String before, String after) {
    }

    /**
     * What changed in one term in one version. The same id means the same term even after a rename. Additions and
     * deletions have no {@code fields}.
     */
    public record Change(int id, Kind kind, Term term, List<Field> fields, Version version) {
    }

    private TermHistory() {
    }

    /**
     * The terms of one version. {@code ids} are inherited from newer versions, and {@code before} holds the versions
     * this one changed.
     */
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
     * {@code versions} is ordered newest first and starts with the current file. Ids of current terms follow the order
     * of parsing. When {@code complete} is false, older versions exist, so terms of the last version are not reported
     * as added.
     */
    public static List<Change> of(List<Version> versions, boolean complete) {
        List<Node> nodes = versions.stream().map(Node::new).toList();
        // Assign ids only after all newer versions were seen, so that a term split across branches is joined into one
        int next = 0;
        for (int i = 0; i < nodes.size(); i++) {
            Node node = nodes.get(i);
            for (int k = 0; k < node.ids.length; k++) if (node.ids[k] < 0) node.ids[k] = next++;
            // A version with conflict marks or a broken table. Skip it, or every term would look deleted and added
            // again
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
        // Merged history is grouped by branch, so dates are mixed. Sort by date to show who edited last
        if (versions.stream().anyMatch(version -> !version.parents.isEmpty())) {
            changes.sort(Comparator.comparing(change -> change.version.date, Comparator.nullsFirst(Comparator.reverseOrder())));
        }
        return changes;
    }

    /** Finds the versions this one changed. If one cannot be read, compares with the version before it. */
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

    /** For a merge, only content that is in none of the merged branches was changed by that version. */
    private static void compare(Node node, boolean complete, List<Change> changes) {
        if (node.before.isEmpty() && !complete) return;
        Map<String, String> titles = GlossaryMarkdown.titles(node.version.markdown);
        List<Map<String, String>> renamed = new ArrayList<>();
        for (int b = 0; b < node.before.size(); b++) renamed.add(renamed(node.before.get(b).terms, node.terms, node.matches.get(b)));
        for (int i = 0; i < node.terms.size(); i++) {
            List<Field> fields = null;
            for (int b = 0; b < node.before.size(); b++) {
                int match = node.matches.get(b)[i];
                if (match < 0) continue;
                List<Field> changed = compare(node.before.get(b).terms.get(match), node.terms.get(i), titles, renamed.get(b));
                if (fields == null) fields = changed;
                else fields = fields.stream().filter(field -> changed.stream().anyMatch(other -> other.column.equals(field.column)))
                        .toList();
            }
            if (fields == null) changes.add(new Change(node.ids[i], Kind.ADDED, node.terms.get(i), List.of(), node.version));
            else if (!fields.isEmpty()) changes.add(new Change(node.ids[i], Kind.EDITED, node.terms.get(i), fields, node.version));
        }
        if (node.before.isEmpty()) return;
        Node first = node.before.getFirst();
        for (int i = 0; i < first.terms.size(); i++) {
            int index = i, id = first.ids[i];
            if (Arrays.stream(node.matches.getFirst()).anyMatch(match -> match == index)) continue;
            // If one branch had already deleted it, the merge did not
            if (node.before.stream().allMatch(older -> Arrays.stream(older.ids).anyMatch(other -> other == id))) {
                changes.add(new Change(id, Kind.DELETED, first.terms.get(i), List.of(), node.version));
            }
        }
    }

    /**
     * Pairs the most certain matches first. If both the term and the code name changed, the same description means the
     * same term, unless several terms share it, such as a placeholder.
     */
    private static int[] match(List<Term> after, List<Term> before) {
        int[] matches = new int[after.size()];
        Arrays.fill(matches, -1);
        boolean[] used = new boolean[before.size()];
        List<BiPredicate<Term, Term>> rules = List.of(
                (a, b) -> a.word().equals(b.word()) && a.code().equals(b.code()),
                (a, b) -> a.word().equalsIgnoreCase(b.word()),
                (a, b) -> a.code().equalsIgnoreCase(b.code()),
                (a, b) -> !a.description().isEmpty() && a.description().equals(b.description())
                        && describedOnce(after, a) && describedOnce(before, b));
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

    private static boolean describedOnce(List<Term> terms, Term term) {
        return terms.stream().filter(other -> other.description().equals(term.description())).count() == 1;
    }

    /**
     * Maps the new titles of columns added by the user to the old ones. A column is renamed when one disappeared and
     * another appeared with the same value in most of the terms that have one.
     */
    private static Map<String, String> renamed(List<Term> before, List<Term> after, int[] matches) {
        Set<String> gone = columns(before), added = columns(after);
        gone.removeAll(columns(after));
        added.removeAll(columns(before));
        Map<String, String> renamed = new HashMap<>();
        for (String column : added) {
            for (String old : gone) {
                int same = 0, all = 0;
                for (int i = 0; i < matches.length; i++) {
                    if (matches[i] < 0) continue;
                    String from = before.get(matches[i]).get(old), to = after.get(i).get(column);
                    if (from.isEmpty() && to.isEmpty()) continue;
                    all++;
                    if (from.equals(to)) same++;
                }
                if (same * 2 <= all || renamed.containsValue(old)) continue;
                renamed.put(column, old);
                break;
            }
        }
        return renamed;
    }

    private static Set<String> columns(List<Term> terms) {
        Set<String> columns = new LinkedHashSet<>();
        for (Term term : terms) columns.addAll(term.extras().keySet());
        return columns;
    }

    private static List<Field> compare(Term before, Term after, Map<String, String> titles, Map<String, String> renamed) {
        Set<String> columns = new LinkedHashSet<>(GlossaryMarkdown.ROLES);
        columns.addAll(after.extras().keySet());
        for (String column : before.extras().keySet()) if (!renamed.containsValue(column)) columns.add(column);
        // An emptied value is not in the extras of the newer term
        columns.addAll(renamed.keySet());
        List<Field> fields = new ArrayList<>();
        for (String column : columns) {
            String old = before.get(renamed.getOrDefault(column, column)), now = after.get(column);
            if (!old.equals(now)) fields.add(new Field(titles.getOrDefault(column, column), old, now));
        }
        return fields;
    }
}
