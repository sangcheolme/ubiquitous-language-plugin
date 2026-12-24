package io.github.ubiquitous.ai;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import io.github.ubiquitous.glossary.Term;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public record Suggestion(List<Name> names, List<NewTerm> newTerms) {

    /** terms는 이 이름의 근거가 된 한국어 용어다. */
    public record Name(String name, String reason, List<String> terms) {
    }

    public record NewTerm(String korean, String english, String description, String reason) {
    }

    private record NameList(List<String> names) {
    }

    /** 이름만 있는 응답을 읽는다. */
    static Suggestion parseNames(String json) {
        NameList raw;
        try {
            raw = new Gson().fromJson(json, NameList.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("AI 응답을 해석할 수 없습니다.", e);
        }
        if (raw == null || raw.names == null) throw new IllegalArgumentException("AI 응답에 추천 이름이 없습니다.");
        return new Suggestion(raw.names.stream().filter(name -> !blank(name)).distinct()
                .map(name -> new Name(name, "", List.of())).toList(), List.of());
    }

    /** AI 응답을 읽고, 이미 사전에 있는 용어와 중복된 항목을 걸러 낸다. */
    public static Suggestion parse(String json, List<Term> glossary) {
        Suggestion raw;
        try {
            raw = new Gson().fromJson(json, Suggestion.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("AI 응답을 해석할 수 없습니다.", e);
        }
        if (raw == null || raw.names == null) throw new IllegalArgumentException("AI 응답에 추천 이름이 없습니다.");

        List<Name> names = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        for (Name name : raw.names) {
            if (name == null || blank(name.name) || !seenNames.add(name.name)) continue;
            names.add(new Name(name.name, text(name.reason), name.terms == null ? List.of() : name.terms));
        }

        Set<String> known = new HashSet<>();
        for (Term term : glossary) {
            known.add(term.korean().toLowerCase());
            known.add(term.english().toLowerCase());
        }
        List<NewTerm> newTerms = new ArrayList<>();
        for (NewTerm term : raw.newTerms == null ? List.<NewTerm>of() : raw.newTerms) {
            if (term == null || blank(term.korean) || blank(term.english)) continue;
            boolean newKorean = known.add(term.korean.toLowerCase());
            boolean newEnglish = known.add(term.english.toLowerCase());
            if (newKorean && newEnglish) {
                newTerms.add(new NewTerm(term.korean, term.english, text(term.description), text(term.reason)));
            }
        }
        return new Suggestion(names, newTerms);
    }

    private static boolean blank(String text) {
        return text == null || text.isBlank();
    }

    private static String text(String text) {
        return text == null ? "" : text;
    }
}
