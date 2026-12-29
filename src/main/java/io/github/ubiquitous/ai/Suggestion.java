package io.github.ubiquitous.ai;

import io.github.ubiquitous.Texts;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import io.github.ubiquitous.glossary.Term;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** What the AI suggested: names for the target, and terms to add to the glossary. */
public record Suggestion(List<Name> names, List<NewTerm> newTerms) {

    /** {@code terms} are the terms this name is based on. */
    public record Name(String name, String reason, List<String> terms) {
    }

    public record NewTerm(String type, String word, String code, String description, String reason) {
    }

    /**
     * Verbs with the same meaning, of which one is enough. Verbs that teams tell apart, such as find and get, are not
     * listed.
     */
    private static final List<Set<String>> SYNONYMS = List.of(Set.of("calculate", "compute", "calc"),
            Set.of("delete", "remove", "erase"), Set.of("get", "fetch", "retrieve"), Set.of("create", "make"),
            Set.of("update", "modify", "edit"));

    /**
     * Maps names that differ only in the verb to the same value. computeMarginRate and calculateMarginRate are equal.
     */
    static String withoutSynonym(String name) {
        int end = 0;
        while (end < name.length() && Character.isLowerCase(name.charAt(end))) end++;
        String verb = name.substring(0, end);
        for (int i = 0; i < SYNONYMS.size(); i++) if (SYNONYMS.get(i).contains(verb)) return i + name.substring(end);
        return name;
    }

    private record NameList(List<String> names) {
    }

    /** Reads a response that holds names only. */
    static Suggestion parseNames(String json) {
        NameList raw;
        try {
            raw = new Gson().fromJson(json, NameList.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException(Texts.get("ai.unreadable"), e);
        }
        if (raw == null || raw.names == null) throw new IllegalArgumentException(Texts.get("ai.no.names"));
        return new Suggestion(raw.names.stream().filter(name -> !blank(name)).distinct()
                .map(name -> new Name(name, "", List.of())).toList(), List.of());
    }

    private record Details(List<Name> reasons, List<NewTerm> newTerms) {
    }

    /** Reads the reasons and term suggestions that arrive after the names. */
    static Suggestion parseDetails(String json, List<Term> glossary) {
        Details raw;
        try {
            raw = new Gson().fromJson(json, Details.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException(Texts.get("ai.unreadable"), e);
        }
        if (raw == null || raw.reasons == null) throw new IllegalArgumentException(Texts.get("ai.no.reasons"));
        return check(new Suggestion(raw.reasons, raw.newTerms), glossary);
    }

    /** Reads an answer that has only term suggestions. */
    static List<NewTerm> parseNewTerms(String json, List<Term> glossary) {
        Details raw;
        try {
            raw = new Gson().fromJson(json, Details.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException(Texts.get("ai.unreadable"), e);
        }
        if (raw == null || raw.newTerms == null) throw new IllegalArgumentException(Texts.get("ai.unreadable"));
        return check(new Suggestion(List.of(), raw.newTerms), glossary).newTerms();
    }

    /** Reads an AI response and drops duplicates and terms that are already in the glossary. */
    public static Suggestion parse(String json, List<Term> glossary) {
        Suggestion raw;
        try {
            raw = new Gson().fromJson(json, Suggestion.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException(Texts.get("ai.unreadable"), e);
        }
        if (raw == null || raw.names == null) throw new IllegalArgumentException(Texts.get("ai.no.names"));
        return check(raw, glossary);
    }

    private static Suggestion check(Suggestion raw, List<Term> glossary) {
        List<Name> names = new ArrayList<>();
        Set<String> seenNames = new HashSet<>();
        for (Name name : raw.names) {
            if (name == null || blank(name.name) || !seenNames.add(name.name)) continue;
            names.add(new Name(name.name, text(name.reason), name.terms == null ? List.of() : name.terms));
        }

        Set<String> known = new HashSet<>();
        for (Term term : glossary) {
            known.add(term.word().toLowerCase(Locale.ROOT));
            known.add(term.code().toLowerCase(Locale.ROOT));
        }
        List<NewTerm> newTerms = new ArrayList<>();
        for (NewTerm term : raw.newTerms == null ? List.<NewTerm>of() : raw.newTerms) {
            if (term == null || blank(term.word) || blank(term.code)) continue;
            // For English terms both spellings can be equal, so remember them only after checking both
            String word = term.word.toLowerCase(Locale.ROOT), code = term.code.toLowerCase(Locale.ROOT);
            if (!known.contains(word) && !known.contains(code)) {
                known.add(word);
                known.add(code);
                newTerms.add(new NewTerm(Term.typeFor(text(term.type), term.word, glossary), term.word, term.code,
                        text(term.description), text(term.reason)));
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
