package io.github.ubiquitous.glossary;

import io.github.ubiquitous.ai.NamingRequest;

import java.util.List;

/** 한 시점의 용어 사전. 사전이 바뀌기 전까지 재사용하도록 {@link GlossaryService}가 보관한다. */
public final class Glossary {

    /** 이보다 작은 사전은 고르지 않고 모두 보낸다. */
    private static final int SEND_ALL = 200;
    private static final int SEND_LIMIT = 100;

    private final List<Term> terms;
    private GlossaryNames names;
    private GlossarySearch search;

    public Glossary(List<Term> terms) {
        this.terms = List.copyOf(terms);
    }

    public List<Term> terms() {
        return terms;
    }

    /** AI에 보낼 용어. 큰 사전에서는 대상과 관련 있는 용어만 고른다. */
    public List<Term> relevant(NamingRequest request) {
        return terms.size() <= SEND_ALL ? terms : relevant(request, SEND_LIMIT);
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

    private GlossarySearch search() {
        synchronized (terms) {
            if (search == null) search = new GlossarySearch(terms);
            return search;
        }
    }
}
