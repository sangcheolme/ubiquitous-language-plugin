package io.github.ubiquitous.glossary;

import io.github.ubiquitous.ai.NamingRequest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * Finds terms that share text with the target. Rare shared words and fully matched term names score higher. Korean
 * attaches particles and endings, and Japanese and Chinese have no spaces, so text without letter case is compared in
 * pairs of characters.
 */
final class GlossarySearch {

    private static final double DESCRIPTION = 0.35;
    private static final double CODE = 0.3;
    private static final Pattern WORD = Pattern.compile("\\p{Lo}[\\p{Lo}\\p{Lm}\\p{M}]*|\\p{Lu}+(?!\\p{Ll})|\\p{Lu}?\\p{Ll}+");
    /** Keywords that appear in any code and say nothing about the target. */
    private static final Set<String> KEYWORDS = Set.of("abstract", "boolean", "class", "const", "def", "double",
            "else", "enum", "extend", "extends", "final", "float", "for", "fun", "function", "if", "implements",
            "import", "int", "interface", "let", "long", "new", "null", "override", "package", "private",
            "protected", "public", "return", "static", "string", "this", "val", "var", "void");

    /** The name or the description of a term. {@code total} is the score when everything matches. */
    private record Field(int term, boolean description, double total) {
    }

    private final List<Term> terms;
    private final List<Field> fields = new ArrayList<>();
    private final Map<String, int[]> postings = new HashMap<>();
    private final Map<String, Double> weights = new HashMap<>();

    GlossarySearch(List<Term> terms) {
        this.terms = terms;
        List<Set<String>> tokens = new ArrayList<>();
        List<int[]> owners = new ArrayList<>();
        Map<String, Integer> frequency = new HashMap<>();
        for (int i = 0; i < terms.size(); i++) {
            Term term = terms.get(i);
            Set<String> all = new HashSet<>();
            for (String name : List.of(term.word(), term.code(), term.abbreviation())) addField(tokens, owners, all, i, name, false);
            addField(tokens, owners, all, i, term.description(), true);
            for (String token : all) frequency.merge(token, 1, Integer::sum);
        }
        frequency.forEach((token, count) -> weights.put(token, Math.log(1 + (double) terms.size() / count)));

        Map<String, List<Integer>> lists = new HashMap<>();
        for (int f = 0; f < tokens.size(); f++) {
            double total = 0;
            for (String token : tokens.get(f)) {
                total += weights.get(token);
                lists.computeIfAbsent(token, key -> new ArrayList<>()).add(f);
            }
            fields.add(new Field(owners.get(f)[0], owners.get(f)[1] == 1, total));
        }
        lists.forEach((token, list) -> postings.put(token, list.stream().mapToInt(Integer::intValue).toArray()));
    }

    private static void addField(List<Set<String>> tokens, List<int[]> owners, Set<String> all, int term,
                                 String text, boolean description) {
        Set<String> found = tokens(text, false);
        if (found.isEmpty()) return;
        tokens.add(found);
        owners.add(new int[]{term, description ? 1 : 0});
        all.addAll(found);
    }

    /** Returns the most relevant first. Without {@code matchedOnly}, fills up with terms that do not match. */
    List<Term> find(NamingRequest request, int limit, boolean matchedOnly) {
        Map<String, Double> query = new HashMap<>();
        Set<String> code = tokens(request.code(), true);
        code.removeAll(KEYWORDS);
        put(query, code, CODE);
        Set<String> focus = tokens(request.focus(), true);
        focus.removeAll(KEYWORDS);
        put(query, focus, 1);
        put(query, tokens(request.fileName(), true), 0.5);
        put(query, tokens(request.currentName(), true), 1);
        put(query, tokens(request.intent(), true), 1);

        double[] matched = new double[fields.size()];
        query.forEach((token, weight) -> {
            for (int field : postings.getOrDefault(token, new int[0])) matched[field] += weight * weights.get(token);
        });
        double[] scores = new double[terms.size()];
        for (int f = 0; f < matched.length; f++) {
            if (matched[f] == 0) continue;
            Field field = fields.get(f);
            // A name that matches fully comes before a compound that matches in part
            scores[field.term] += field.description ? DESCRIPTION * matched[f] : matched[f] * matched[f] / field.total;
        }
        return IntStream.range(0, scores.length).filter(term -> !matchedOnly || scores[term] > 0).boxed()
                .sorted(Comparator.comparingDouble((Integer term) -> scores[term]).reversed())
                .limit(limit).map(terms::get).toList();
    }

    private static void put(Map<String, Double> query, Collection<String> tokens, double weight) {
        for (String token : tokens) query.merge(token, weight, Math::max);
    }

    /**
     * With {@code query}, adds first characters so that '팀을' (team + particle) also finds the one-character term '팀'
     * (team).
     */
    private static Set<String> tokens(String text, boolean query) {
        Set<String> result = new HashSet<>();
        WORD.matcher(text).results().forEach(match -> {
            String word = match.group().toLowerCase(Locale.ROOT);
            if (!Character.isIdeographic(word.codePointAt(0)) && Character.getType(word.charAt(0)) != Character.OTHER_LETTER) {
                if (word.length() > 1) result.add(singular(word));
                return;
            }
            if (query || word.length() == 1) result.add(word.substring(0, 1));
            for (int i = 0; i + 2 <= word.length(); i++) result.add(word.substring(i, i + 2));
        });
        return result;
    }

    private static String singular(String word) {
        if (word.length() > 4 && word.endsWith("ies")) return word.substring(0, word.length() - 3) + "y";
        return word.length() > 3 && word.endsWith("s") && !word.endsWith("ss") && !word.endsWith("us")
                ? word.substring(0, word.length() - 1) : word;
    }
}
