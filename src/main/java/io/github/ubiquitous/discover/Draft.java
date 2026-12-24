package io.github.ubiquitous.discover;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.Term;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** AI가 만든 용어 초안 하나. from은 근거가 된 후보다. */
public record Draft(Term term, List<Vocabulary.Candidate> from) {

    private record Raw(String word, String code, String description, List<String> avoid, List<String> from) {
    }

    private record Answer(List<Raw> terms) {
    }

    /** Enrollment의 Enroll처럼 형태만 다르거나 MemberGrade의 Grade처럼 일부인 말. 비권장으로 두면 enroll, memberGrade 같은 올바른 이름까지 바꾸게 된다. */
    private static boolean sameWord(String name, String code) {
        String a = name.toLowerCase(), b = code.toLowerCase();
        return a.contains(b) || b.contains(a);
    }

    /** 근거가 후보에 없거나 이미 사전에 있는 용어는 버린다. */
    static List<Draft> parse(String json, List<Vocabulary.Candidate> candidates, List<Term> glossary) {
        Answer answer;
        try {
            answer = new Gson().fromJson(json, Answer.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException(Texts.get("ai.unreadable"), e);
        }
        if (answer == null || answer.terms == null) throw new IllegalArgumentException(Texts.get("ai.unreadable"));
        Map<String, Vocabulary.Candidate> byName = new HashMap<>();
        for (Vocabulary.Candidate candidate : candidates) byName.put(candidate.name().toLowerCase(), candidate);
        Set<String> taken = new HashSet<>();
        for (Term term : glossary) taken.addAll(List.of(term.word().toLowerCase(), term.code().toLowerCase()));

        List<Raw> kept = new ArrayList<>();
        for (Raw raw : answer.terms) {
            if (raw == null || raw.word == null || raw.word.isBlank() || raw.code == null || !raw.code.strip().matches("[A-Za-z]\\w*") || raw.from == null) continue;
            if (raw.from.stream().noneMatch(name -> name != null && byName.containsKey(name.toLowerCase()))) continue;
            String word = raw.word.strip().toLowerCase(), code = raw.code.strip().toLowerCase();
            if (taken.contains(word) || taken.contains(code)) continue;
            taken.add(word);
            taken.add(code);
            kept.add(raw);
        }
        return kept.stream().map(raw -> {
            // 다른 용어의 이름을 비권장으로 두면 올바른 이름까지 바꾸라고 추천하게 된다
            List<String> avoid = raw.avoid == null ? List.of() : raw.avoid.stream().filter(Objects::nonNull).map(String::strip)
                    .filter(name -> !name.isEmpty() && !taken.contains(name.toLowerCase()) && !sameWord(name, raw.code.strip())).distinct().toList();
            return new Draft(new Term(raw.word.strip(), raw.code.strip(), raw.description == null ? "" : raw.description.strip(), String.join(", ", avoid), -1),
                    raw.from.stream().filter(Objects::nonNull).map(name -> byName.get(name.toLowerCase())).filter(Objects::nonNull).distinct().toList());
        }).toList();
    }
}
