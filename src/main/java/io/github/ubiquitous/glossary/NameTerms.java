package io.github.ubiquitous.glossary;

import java.util.ArrayList;
import java.util.Collections;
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

    /** 이름에 이 용어가 쓰였는지. Settlement를 settleMonth처럼 동사로 바꾼 것도 쓰인 것으로 본다. */
    public static boolean uses(String name, Term term) {
        if (!new NameTerms(List.of(term)).in(name).isEmpty()) return true;
        List<String> words = GlossaryNames.words(name), parts = GlossaryNames.words(term.code());
        return !parts.isEmpty() && parts.stream().allMatch(part -> words.stream().anyMatch(word -> sameStem(part, word)));
    }

    /** 앞의 네 글자가 같거나, 한쪽이 pay와 payment처럼 다른 쪽으로 시작하면 같은 말에서 나온 것으로 본다. */
    private static boolean sameStem(String one, String other) {
        int same = 0;
        while (same < Math.min(one.length(), other.length()) && one.charAt(same) == other.charAt(same)) same++;
        return same >= 4 || same >= 3 && same == Math.min(one.length(), other.length()) || one.equals(other);
    }

    /**
     * 코드 이름에서 이름과 겹치는 가장 긴 부분. calculateMarginRate와 ProfitMarginRate는 MarginRate이다.
     * 여러 단어 중 하나만 겹치면 뜻이 달라지므로 빈 문자열이다.
     */
    public static String common(String name, String code) {
        List<String> words = GlossaryNames.words(name), parts = GlossaryNames.words(code);
        // 단어로 나눌 때 버려지는 글자가 있으면 자를 위치를 알 수 없다
        if (String.join("", parts).length() != code.length()) return "";
        for (int size = parts.size(); size > 1; size--) {
            for (int from = 0; from + size <= parts.size(); from++) {
                if (Collections.indexOfSubList(words, parts.subList(from, from + size)) < 0) continue;
                int start = String.join("", parts.subList(0, from)).length();
                String found = code.substring(start, start + String.join("", parts.subList(from, from + size)).length());
                return Character.isUpperCase(code.charAt(0)) ? Character.toUpperCase(found.charAt(0)) + found.substring(1) : found;
            }
        }
        return "";
    }

    /** 마지막 단어는 복수형이어도 맞는다. */
    private static boolean matches(List<String> expected, List<String> words, int start) {
        int last = start + expected.size() - 1;
        if (last >= words.size() || !expected.subList(0, last - start).equals(words.subList(start, last))) return false;
        return expected.getLast().equals(words.get(last)) || GlossaryNames.singulars(words.get(last)).contains(expected.getLast());
    }
}
