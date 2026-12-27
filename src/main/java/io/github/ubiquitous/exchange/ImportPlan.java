package io.github.ubiquitous.exchange;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.Term;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 파일의 행마다 무엇을 할지 정한 결과. 사용자가 확인한 뒤 사전에 반영한다. */
public record ImportPlan(List<Row> rows) {

    public enum Status {
        ADD, CHANGE, SAME, KEEP, SKIP;

        @Override
        public String toString() {
            return Texts.get("status." + name().toLowerCase(Locale.ROOT));
        }
    }

    /** number는 파일에서 보이는 1부터의 행 번호다. existing과 changes는 겹치는 용어가 있을 때만, reason은 건너뛸 때만 채운다. */
    public record Row(int number, Status status, Term term, Term existing, Map<String, String> changes, String reason) {
    }

    /**
     * mapping은 파일의 열마다 연결한 사전의 열이며, 가져오지 않는 열은 빈 문자열이다.
     * overwrite가 false면 이미 있는 용어는 그대로 둔다. true여도 파일의 빈 칸으로 기존 값을 지우지 않는다.
     */
    public static ImportPlan of(List<Term> glossary, Sheet sheet, List<String> mapping, boolean overwrite) {
        Map<String, List<Term>> byPair = new HashMap<>(), byWord = new HashMap<>(), byCode = new HashMap<>();
        for (Term term : glossary) {
            byPair.computeIfAbsent(pair(term), key -> new ArrayList<>()).add(term);
            byWord.computeIfAbsent(key(term.word()), key -> new ArrayList<>()).add(term);
            byCode.computeIfAbsent(key(term.code()), key -> new ArrayList<>()).add(term);
        }
        Set<String> seen = new HashSet<>();
        Set<Term> used = new HashSet<>();
        List<Row> rows = new ArrayList<>();
        for (int i = sheet.header() + 1; i < sheet.rows().size(); i++) {
            List<String> cells = sheet.rows().get(i);
            if (cells.stream().allMatch(String::isBlank)) continue;
            Map<String, String> values = new LinkedHashMap<>();
            for (int j = 0; j < mapping.size(); j++) {
                if (!mapping.get(j).isEmpty()) values.put(mapping.get(j), j < cells.size() ? clean(mapping.get(j), cells.get(j)) : "");
            }
            Term term = term(values);
            if (term.word().isEmpty() || term.code().isEmpty()) {
                rows.add(skip(i, term, Texts.get(term.word().isEmpty() ? "import.no.word" : "import.no.code")));
                continue;
            }
            if (!seen.add(pair(term))) {
                rows.add(skip(i, term, Texts.get("import.repeated")));
                continue;
            }
            List<Term> same = byPair.getOrDefault(pair(term), List.of());
            if (same.isEmpty()) same = byWord.getOrDefault(key(term.word()), List.of());
            if (same.isEmpty()) same = byCode.getOrDefault(key(term.code()), List.of());
            if (same.isEmpty()) {
                rows.add(new Row(i + 1, Status.ADD, term, null, Map.of(), ""));
                continue;
            }
            if (same.size() > 1) {
                rows.add(skip(i, term, Texts.get("import.ambiguous", same.size())));
                continue;
            }
            Term existing = same.getFirst();
            Map<String, String> changes = new LinkedHashMap<>();
            values.forEach((column, value) -> {
                if (!value.isEmpty() && !value.equals(clean(column, existing.get(column)))) changes.put(column, value);
            });
            if (changes.isEmpty()) {
                rows.add(new Row(i + 1, Status.SAME, term, existing, changes, ""));
            } else if (overwrite && !used.add(existing)) {
                rows.add(skip(i, term, Texts.get("import.taken")));
            } else {
                rows.add(new Row(i + 1, overwrite ? Status.CHANGE : Status.KEEP, term, existing, changes, ""));
            }
        }
        return new ImportPlan(rows);
    }

    private static Row skip(int index, Term term, String reason) {
        return new Row(index + 1, Status.SKIP, term, null, Map.of(), reason);
    }

    private static Term term(Map<String, String> values) {
        Map<String, String> extras = new LinkedHashMap<>(values);
        GlossaryMarkdown.ROLES.forEach(extras::remove);
        return new Term(values.getOrDefault(GlossaryMarkdown.TERM, ""), values.getOrDefault(GlossaryMarkdown.CODE, ""),
                values.getOrDefault(GlossaryMarkdown.DESCRIPTION, ""), -1, extras);
    }

    /** 마크다운 표에서 다시 읽었을 때와 같은 모양으로 맞춘다. */
    public static String clean(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC).replace("**", "").replace("`", "")
                .replaceAll("[\\s\\u00A0]+", " ").strip();
    }

    /** 여러 줄로 적는 열은 줄바꿈을 지킨다. */
    public static String clean(String column, String text) {
        return GlossaryMarkdown.isMultiline(column) ? String.join("\n", text.strip().lines().map(ImportPlan::clean).toList()) : clean(text);
    }

    private static String key(String text) {
        return clean(text).toLowerCase(Locale.ROOT);
    }

    private static String pair(Term term) {
        return key(term.word()) + "\n" + key(term.code());
    }

    public long count(Status status) {
        return rows.stream().filter(row -> row.status == status).count();
    }

    public List<Term> newTerms() {
        return rows.stream().filter(row -> row.status == Status.ADD).map(Row::term).toList();
    }

    public Map<Term, Map<String, String>> changes() {
        Map<Term, Map<String, String>> changes = new LinkedHashMap<>();
        for (Row row : rows) if (row.status == Status.CHANGE) changes.put(row.existing, row.changes);
        return changes;
    }
}
