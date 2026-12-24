package io.github.ubiquitous.mcp;

import com.intellij.openapi.project.Project;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.GlossaryNames;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;

import java.util.List;

/** 코딩 에이전트에게 돌려줄 답을 만든다. AI를 호출하지 않고 사전도 바꾸지 않는다. */
final class GlossaryTools {

    private static final int LIMIT = 30;
    private static final String NO_GLOSSARY = "This project has no glossary file. Name things as you normally would.";

    private GlossaryTools() {
    }

    static String find(Project project, String text) {
        Glossary glossary = GlossaryService.getInstance(project).glossary();
        List<Term> all = glossary.terms();
        if (all.isEmpty()) return NO_GLOSSARY;
        List<Term> found = all.size() <= LIMIT ? all
                : glossary.search(new NamingRequest("", "", text, "", "", "", ""), LIMIT);
        if (found.isEmpty()) {
            return "No matching term among " + all.size() + " terms. Try again with synonyms, also in the language of the glossary. "
                    + "If the concept is really missing, tell the user which term could be added.";
        }
        StringBuilder answer = new StringBuilder("Use the spelling after '=' in names. "
                + "Never use a word marked 'avoid'. Ignore terms that are not related.\n");
        for (Term term : found) answer.append(term.toLine()).append('\n');
        return answer.toString();
    }

    static String check(Project project, List<String> names) {
        Glossary glossary = GlossaryService.getInstance(project).glossary();
        if (glossary.terms().isEmpty()) return NO_GLOSSARY;
        StringBuilder answer = new StringBuilder();
        for (String name : names) {
            List<GlossaryNames.Finding> findings = glossary.names().check(name);
            if (findings.isEmpty()) {
                answer.append("- ").append(name).append(": OK\n");
                continue;
            }
            answer.append("- ").append(name).append(": discouraged. Suggested name: ")
                    .append(glossary.names().suggest(name).getFirst()).append('\n');
            for (GlossaryNames.Finding finding : findings) {
                answer.append("    '").append(finding.expression()).append("' should be ")
                        .append(finding.term().toLine().substring(2)).append('\n');
            }
        }
        return answer + "Keep the original name if the flagged word has a different meaning there, "
                + "for example when it is the verb of a method name.\n";
    }
}
