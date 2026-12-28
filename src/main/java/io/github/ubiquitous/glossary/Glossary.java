package io.github.ubiquitous.glossary;

import io.github.ubiquitous.ai.NamingRequest;

import java.util.List;
import java.util.stream.Stream;

/** The glossary at one point in time. {@link GlossaryService} keeps it for reuse until the glossary changes. */
public final class Glossary {

    /** A glossary smaller than this is sent whole. */
    private static final int SEND_ALL = 200;
    private static final int SEND_LIMIT = 100;

    /** Only a few verbs are meant to be agreed on, so if wrong types make them many, only the first ones are sent. */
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

    /** The naming rules the team wrote as sentences, or an empty string. */
    public String rules() {
        return rules;
    }

    /** The verbs the team agreed to use in method names. */
    public List<Term> verbs() {
        return verbs;
    }

    /**
     * The terms to send to the AI. From a large glossary only terms related to the target are chosen. Verbs can be used
     * in any name, so they are always included.
     */
    public List<Term> relevant(NamingRequest request) {
        return terms.size() <= SEND_ALL ? terms
                : Stream.concat(relevant(request, SEND_LIMIT).stream(), verbs.stream()).toList();
    }

    public List<Term> relevant(NamingRequest request, int limit) {
        return search().find(request, limit, false);
    }

    /** Finds only terms that share characters with the target, most relevant first. */
    public List<Term> search(NamingRequest request, int limit) {
        return search().find(request, limit, true);
    }

    public GlossaryNames names() {
        synchronized (this) {
            if (names == null) names = new GlossaryNames(terms);
            return names;
        }
    }

    /** Finds terms inside names in the code. */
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
