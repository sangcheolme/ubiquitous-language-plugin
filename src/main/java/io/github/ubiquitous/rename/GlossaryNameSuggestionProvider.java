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

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Rename(⇧F6) 목록에서 IDE의 제안 아래에 이름을 더한다. 목록이 바로 떠야 하므로 여기서는 AI를 호출하지 않는다. */
public final class GlossaryNameSuggestionProvider implements NameSuggestionProvider {

    @Override
    public @Nullable SuggestedNameInfo getSuggestedNames(@NotNull PsiElement element, @Nullable PsiElement context,
                                                         @NotNull Set<String> result) {
        Project project = element.getProject();
        RecentSuggestions recent = RecentSuggestions.getInstance(project);
        Map<String, String> origins = new LinkedHashMap<>();
        if (element instanceof PsiNamedElement named && named.getName() != null) {
            recent.find(named).forEach(name -> origins.put(name, "AI 추천"));
            GlossaryNames.suggest(named.getName(), GlossaryService.getInstance(project).terms())
                    .forEach(name -> origins.putIfAbsent(name, "용어 사전"));
            origins.remove(named.getName());
        }
        // IDE도 같은 이름을 제안했다면 IDE의 제안으로 둔다
        origins.keySet().removeAll(result);
        recent.offer(origins);
        if (origins.isEmpty()) return null;
        result.addAll(origins.keySet());
        return SuggestedNameInfo.NULL_INFO;
    }
}
