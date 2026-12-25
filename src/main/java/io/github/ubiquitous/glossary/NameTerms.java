package io.github.ubiquitous.glossary;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 코드의 이름 속에 들어 있는 용어를 찾는다. MemberService에는 회원(Member)이 들어 있다. */
public final class NameTerms {

    private record Entry(List<String> words, Term term) {
    }

    /** 첫 단어로 찾는다. */
    private final Map<String, List<Entry>> entries = new HashMap<>();

    NameTerms(List<Term> glossary) {
        for (Term term : glossary) {
            Set<List<String>> forms = new LinkedHashSet<>();
            for (String text : List.of(term.code(), term.abbreviation(), term.word())) {
                // 한글 이름에는 띄어쓰기가 없다
                forms.add(GlossaryNames.words(text.replaceAll("(?<=\\p{Lo})\\s+(?=\\p{Lo})", "")));
            }
            for (List<String> words : forms) {
                if (!words.isEmpty()) entries.computeIfAbsent(words.getFirst(), key -> new ArrayList<>()).add(new Entry(words, term));
            }
        }
    }

    /**
     * 이름에 나오는 순서대로 돌려준다. '주문 상품'이 맞는 곳에서 '주문'을 따로 찾지 않는다.
     * 동사는 findMember처럼 소문자로 시작하는 이름의 첫 단어일 때만 찾는다.
     */
    public List<Term> in(String name) {
        List<String> words = GlossaryNames.words(name);
        Set<Term> found = new LinkedHashSet<>();
        boolean verb = !name.isEmpty() && Character.isLowerCase(name.charAt(0));
        for (int i = 0; i < words.size(); ) {
            int longest = 0;
            List<Term> terms = new ArrayList<>();
            Set<String> keys = new LinkedHashSet<>(List.of(words.get(i)));
            keys.addAll(GlossaryNames.singulars(words.get(i)));
            for (String key : keys) {
                for (Entry entry : entries.getOrDefault(key, List.of())) {
                    int size = entry.words.size();
                    if (size < longest || entry.term.isVerb() && (i > 0 || !verb) || !matches(entry.words, words, i)) continue;
                    if (size > longest) terms.clear();
                    longest = size;
                    terms.add(entry.term);
                }
            }
            found.addAll(terms);
            i += Math.max(1, longest);
        }
        return List.copyOf(found);
    }

    /** 마지막 단어는 복수형이어도 맞는다. */
    private static boolean matches(List<String> expected, List<String> words, int start) {
        int last = start + expected.size() - 1;
        if (last >= words.size() || !expected.subList(0, last - start).equals(words.subList(start, last))) return false;
        return expected.getLast().equals(words.get(last)) || GlossaryNames.singulars(words.get(last)).contains(expected.getLast());
    }
}
