package io.github.ubiquitous.usage;

import com.intellij.lang.LanguageNamesValidation;
import com.intellij.lang.annotation.AnnotationHolder;
import com.intellij.lang.annotation.Annotator;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.lang.refactoring.NamesValidator;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.NameTerms;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Shows the terms inside a name with their glossary descriptions when the mouse is over the name. The IDE's own
 * documentation still appears below, and nothing is drawn in the editor. To work with many languages, it looks at
 * tokens shaped like identifiers instead of the syntax.
 */
public final class TermAnnotator implements Annotator {

    private static final Key<NameTerms> TERMS = Key.create("ubiquitous.language.terms");
    private static final Pattern IDENTIFIER = Pattern.compile("[\\p{L}_$][\\p{L}\\p{N}\\p{M}_$]{1,99}");
    /** Languages where a token is prose, not a name in code. */
    private static final Set<String> PROSE = Set.of("TEXT", "Markdown");
    private static final int MAX_TERMS = 5, MAX_DESCRIPTION = 300;

    @Override
    public void annotate(@NotNull PsiElement element, @NotNull AnnotationHolder holder) {
        if (element.getFirstChild() != null || element.getTextLength() > 100) return;
        String name = element.getText();
        if (!IDENTIFIER.matcher(name).matches() || PROSE.contains(element.getLanguage().getID())) return;
        var session = holder.getCurrentAnnotationSession();
        NameTerms names = session.getUserData(TERMS);
        if (names == null) {
            names = GlossaryService.getInstance(element.getProject()).glossary().inNames();
            session.putUserData(TERMS, names);
        }
        List<Term> terms = names.in(name);
        if (terms.isEmpty() || isKeyword(element, name) || PsiTreeUtil.getParentOfType(element, PsiComment.class, false) != null) return;
        holder.newSilentAnnotation(HighlightSeverity.INFORMATION).range(element).tooltip(tooltip(terms)).create();
    }

    private static boolean isKeyword(PsiElement element, String name) {
        NamesValidator validator = LanguageNamesValidation.INSTANCE.forLanguage(element.getLanguage());
        return validator != null && validator.isKeyword(name, element.getProject());
    }

    static String tooltip(List<Term> terms) {
        return terms.stream().limit(MAX_TERMS).map(term -> {
            String type = term.get(GlossaryMarkdown.TYPE);
            return "<b>" + escape(term.word()) + "</b> = " + escape(term.codeInNames()) + (type.isEmpty() ? "" : " · " + escape(type))
                    + (term.description().isEmpty() ? "" : "<br>" + escape(shorten(term.description())).replace("\n", "<br>"));
        }).collect(Collectors.joining("</div><div style='margin-top:8'>", "<html><div>", "</div></html>"));
    }

    /**
     * Shows only the beginning so that a long description does not cover the code. The whole text is in the glossary
     * window.
     */
    private static String shorten(String text) {
        return StringUtil.shortenTextWithEllipsis(text, MAX_DESCRIPTION, 0, "…");
    }

    private static String escape(String text) {
        return StringUtil.escapeXmlEntities(text);
    }
}
