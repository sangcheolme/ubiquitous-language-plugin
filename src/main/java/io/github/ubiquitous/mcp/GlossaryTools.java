package io.github.ubiquitous.mcp;

import com.intellij.openapi.project.Project;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;

import java.util.List;

/** Builds the answers for coding agents. It does not call the AI or change the glossary. */
final class GlossaryTools {

    private static final int LIMIT = 30;
    private static final String NO_GLOSSARY = "This project has no glossary file. Name things as you normally would.";

    private GlossaryTools() {
    }

    static String find(Project project, String text) {
        Glossary glossary = GlossaryService.getInstance(project).glossary();
        List<Term> all = glossary.terms();
        String rules = glossary.rules().isEmpty() ? ""
                : "\nNaming rules the team wrote. Follow the ones that apply, but keep the glossary spelling:\n" + glossary.rules() + "\n";
        if (all.isEmpty()) return rules.isEmpty() ? NO_GLOSSARY : "The glossary has no terms yet." + rules;
        List<Term> found = all.size() <= LIMIT ? all
                : glossary.search(new NamingRequest("", "", text, "", "", "", ""), LIMIT);
        StringBuilder verbs = new StringBuilder();
        if (all.size() > LIMIT && !glossary.verbs().isEmpty()) {
            for (Term verb : glossary.verbs()) verbs.append(verb.toLine()).append('\n');
        }
        if (found.isEmpty()) {
            return "No matching term among " + all.size() + " terms. Try again with synonyms, also in the language of the glossary. "
                    + "If the concept is really missing, tell the user which term could be added with add_glossary_terms."
                    + (verbs.isEmpty() ? "" : "\nVerbs the team agreed on for methods:\n" + verbs) + rules;
        }
        StringBuilder answer =
                new StringBuilder("Use the spelling after '=' in names. If an abbreviation is given, it is the only short form allowed. "
                + "Ignore terms that are not related.\n");
        if (!glossary.verbs().isEmpty())
            answer.append("When the description of a verb below matches both what a method does and what it returns, start the name with "
                + "it instead of a synonym.\n");
        for (Term term : found) answer.append(term.toLine()).append('\n');
        return answer.append(verbs).append(rules).toString();
    }
}
