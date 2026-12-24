package io.github.ubiquitous.rename;

import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.codeStyle.SuggestedNameInfo;
import com.intellij.refactoring.rename.NameSuggestionProvider;
import io.github.ubiquitous.glossary.GlossaryNames;
import io.github.ubiquitous.glossary.GlossaryService;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.Set;

/** Rename(⇧F6) 목록에 이름을 더한다. 목록이 바로 떠야 하므로 여기서는 AI를 호출하지 않는다. */
public final class GlossaryNameSuggestionProvider implements NameSuggestionProvider {

    @Override
    public @Nullable SuggestedNameInfo getSuggestedNames(@NotNull PsiElement element, @Nullable PsiElement context,
                                                         @NotNull Set<String> result) {
        if (!(element instanceof PsiNamedElement named) || named.getName() == null) return null;
        Project project = element.getProject();
        Set<String> names = new LinkedHashSet<>(RecentSuggestions.getInstance(project).find(named));
        names.addAll(GlossaryNames.suggest(named.getName(), GlossaryService.getInstance(project).terms()));
        names.remove(named.getName());
        if (names.isEmpty()) return null;
        // IDE가 먼저 넣은 후보보다 앞에 보여 준다
        names.addAll(result);
        result.clear();
        result.addAll(names);
        return SuggestedNameInfo.NULL_INFO;
    }
}
