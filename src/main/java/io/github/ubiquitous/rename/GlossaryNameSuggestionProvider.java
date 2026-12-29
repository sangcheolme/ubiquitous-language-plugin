package io.github.ubiquitous.rename;

import io.github.ubiquitous.Texts;
import io.github.ubiquitous.action.RenameNewTerms;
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

/**
 * Adds names below the IDE's own suggestions in the Rename (⇧F6) list. The list must open at once, so the AI is not
 * called here.
 */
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
        // If the IDE suggests the same name, leave it as the IDE's
        origins.keySet().removeAll(result);
        // Do not ask again when there is a suggestion already
        boolean received = origins.containsValue(RenameMarks.ai());
        recent.offer(origins, received ? null : RenameRecommender.prepare(element),
                received ? RenameNewTerms.prepare(element) : name -> { });
        if (origins.isEmpty()) {
            // Without any candidate the list does not open, and there is nowhere to show AI suggestions
            if (result.isEmpty() && element instanceof PsiNamedElement named && named.getName() != null
                    && RenameRecommender.isRelevant(project)) result.add(named.getName());
            return null;
        }
        result.addAll(origins.keySet());
        return SuggestedNameInfo.NULL_INFO;
    }
}
