package io.github.ubiquitous.glossary;

import io.github.ubiquitous.ai.NamingRequest;

import java.util.List;
import java.util.stream.Stream;

/** 한 시점의 용어 사전. 사전이 바뀌기 전까지 재사용하도록 {@link GlossaryService}가 보관한다. */
public final class Glossary {

    /** 이보다 작은 사전은 고르지 않고 모두 보낸다. */
    private static final int SEND_ALL = 200;
    private static final int SEND_LIMIT = 100;

    /** 동사는 몇 개만 정해 쓰는 것이므로, 분류를 잘못 적어 많아지면 앞에서부터 보낸다. */
    private static final int MAX_VERBS = 50;

    private final List<Term> terms;
    private final List<Term> verbs;
    private final String rules;
    private GlossaryNames names;
    private GlossarySearch search;
    private NameTerms inNames;

    public Glossary(List<Term> terms) {
        this(terms, "");
    }

    public Glossary(List<Term> terms, String rules) {
        this.terms = List.copyOf(terms);
        this.rules = NamingRules.limited(rules);
        verbs = terms.stream().filter(Term::isVerb).limit(MAX_VERBS).toList();
    }

    public List<Term> terms() {
        return terms;
    }

    /** 팀이 문장으로 적은 이름 규칙. 없으면 빈 글이다. */
    public String rules() {
        return rules;
    }

    /** 팀이 메서드 이름에 쓰기로 정한 동사. */
    public List<Term> verbs() {
        return verbs;
    }

    /** AI에 보낼 용어. 큰 사전에서는 대상과 관련 있는 용어만 고르고, 동사는 어느 이름에나 쓰이므로 늘 넣는다. */
    public List<Term> relevant(NamingRequest request) {
        return terms.size() <= SEND_ALL ? terms
                : Stream.concat(relevant(request, SEND_LIMIT).stream(), verbs.stream()).toList();
    }

    public List<Term> relevant(NamingRequest request, int limit) {
        return search().find(request, limit, false);
    }

    /** 겹치는 글자가 있는 용어만 관련이 큰 순서로 찾는다. */
    public List<Term> search(NamingRequest request, int limit) {
        return search().find(request, limit, true);
    }

    public GlossaryNames names() {
        synchronized (this) {
            if (names == null) names = new GlossaryNames(terms);
            return names;
        }
    }

    /** 코드의 이름 속에서 용어를 찾는다. */
    public NameTerms inNames() {
        synchronized (this) {
            if (inNames == null) inNames = new NameTerms(terms);
            return inNames;
        }
    }

    private GlossarySearch search() {
        synchronized (terms) {
            if (search == null) search = new GlossarySearch(terms.stream().filter(term -> !term.isVerb()).toList());
            return search;
        }
    }
}
