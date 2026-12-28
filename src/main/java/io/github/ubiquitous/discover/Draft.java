package io.github.ubiquitous.discover;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.Term;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** One draft term made by the AI. {@code from} holds the candidates it is based on. */
public record Draft(Term term, List<Vocabulary.Candidate> from) {

    private record Raw(String type, String word, String code, String description, List<String> from) {
    }

    private record Answer(List<Raw> terms) {
    }

    /** Drops drafts that are not based on a candidate or are already in the glossary. */
    static List<Draft> parse(String json, List<Vocabulary.Candidate> candidates, List<Term> glossary) {
        Answer answer;
        try {
            answer = new Gson().fromJson(json, Answer.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException(Texts.get("ai.unreadable"), e);
        }
        if (answer == null || answer.terms == null) throw new IllegalArgumentException(Texts.get("ai.unreadable"));
        Map<String, Vocabulary.Candidate> byName = new HashMap<>();
        for (Vocabulary.Candidate candidate : candidates) byName.put(candidate.name().toLowerCase(Locale.ROOT), candidate);
        Set<String> taken = new HashSet<>();
        for (Term term : glossary) taken.addAll(List.of(term.word().toLowerCase(Locale.ROOT), term.code().toLowerCase(Locale.ROOT)));

        List<Raw> kept = new ArrayList<>();
        for (Raw raw : answer.terms) {
            if (raw == null || raw.word == null || raw.word.isBlank() || raw.code == null || !raw.code.strip().matches("[A-Za-z]\\w*")
                    || raw.from == null) continue;
            if (raw.from.stream().noneMatch(name -> name != null && byName.containsKey(name.toLowerCase(Locale.ROOT)))) continue;
            String word = raw.word.strip().toLowerCase(Locale.ROOT), code = raw.code.strip().toLowerCase(Locale.ROOT);
            if (taken.contains(word) || taken.contains(code)) continue;
            taken.add(word);
            taken.add(code);
            kept.add(raw);
        }
        return kept.stream().map(raw -> new Draft(
                Term.of(Term.typeFor(raw.type == null ? "" : raw.type, raw.word, glossary), raw.word.strip(), raw.code.strip(),
                        raw.description == null ? "" : raw.description.strip()),
                raw.from.stream().filter(Objects::nonNull).map(name -> byName.get(name.toLowerCase(Locale.ROOT))).filter(Objects::nonNull)
                .distinct().toList())).toList();
    }
}
