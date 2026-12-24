package io.github.ubiquitous.rename;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.codeStyle.SuggestedNameInfo;
import com.intellij.refactoring.rename.NameSuggestionProvider;
import io.github.ubiquitous.action.RenameRecommender;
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
            recent.find(named).forEach(name -> origins.put(name, RenameMarks.ai()));
            GlossaryService.getInstance(project).glossary().names().suggest(named.getName())
                    .forEach(name -> origins.putIfAbsent(name, Texts.get("rename.mark.glossary")));
            origins.remove(named.getName());
        }
        // IDE도 같은 이름을 제안했다면 IDE의 제안으로 둔다
        origins.keySet().removeAll(result);
        // 이미 받아 둔 추천이 있으면 다시 요청하지 않는다
        recent.offer(origins, origins.containsValue(RenameMarks.ai()) ? null : RenameRecommender.prepare(element));
        if (origins.isEmpty()) {
            // 후보가 하나도 없으면 목록이 열리지 않아 AI 추천을 보여 줄 곳이 없다
            if (result.isEmpty() && element instanceof PsiNamedElement named && named.getName() != null
                    && RenameRecommender.isRelevant(project)) result.add(named.getName());
            return null;
        }
        result.addAll(origins.keySet());
        return SuggestedNameInfo.NULL_INFO;
    }
}
