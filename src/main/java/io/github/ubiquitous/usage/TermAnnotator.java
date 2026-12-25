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
 * 코드의 이름에 마우스를 올리면 그 속의 용어를 사전의 설명과 함께 보여 준다. IDE의 문서는 그 아래에 그대로 나온다.
 * 편집기에는 아무 표시도 하지 않는다. 여러 언어에 쓰려고 문법이 아니라 식별자 모양의 토큰을 본다.
 */
public final class TermAnnotator implements Annotator {

    private static final Key<NameTerms> TERMS = Key.create("ubiquitous.language.terms");
    private static final Pattern IDENTIFIER = Pattern.compile("[\\p{L}_$][\\p{L}\\p{N}\\p{M}_$]{1,99}");
    /** 토큰 하나가 코드의 이름이 아니라 글이다. */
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
        }).collect(Collectors.joining("<br>", "<html>", "</html>"));
    }

    /** 긴 설명이 코드를 가리지 않게 앞부분만 보여 준다. 전체는 용어 사전 창에서 본다. */
    private static String shorten(String text) {
        return StringUtil.shortenTextWithEllipsis(text, MAX_DESCRIPTION, 0, "…");
    }

    private static String escape(String text) {
        return StringUtil.escapeXmlEntities(text);
    }
}
