package io.github.ubiquitous.action;

import com.intellij.codeInsight.completion.PlainPrefixMatcher;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementBuilder;
import com.intellij.codeInsight.lookup.LookupFocusDegree;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.LookupManagerListener;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.codeInsight.template.TemplateManagerListener;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.refactoring.introduce.inplace.InplaceVariableIntroducer;
import com.intellij.refactoring.rename.inplace.InplaceRefactoring;
import com.intellij.refactoring.rename.inplace.VariableInplaceRenamer;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.UsageLog;
import io.github.ubiquitous.glossary.GlossaryNames;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.rename.RenameMarks;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Adds names to the list the IDE shows after extracting a variable, constant, field, parameter or method. Unlike Rename,
 * these refactorings do not ask plugins for names, so the names are added once the list opens.
 */
public final class ExtractedNames implements LookupManagerListener, TemplateManagerListener {

    /**
     * The answer for one extraction. An option such as replacing all occurrences starts the template again with the same
     * {@code refactoring}, and then the AI must not be asked twice.
     */
    private record Answer(WeakReference<InplaceRefactoring> refactoring, List<String> names, @Nullable List<Suggestion.NewTerm> newTerms) {
    }

    /** Set on a list once names were added to it. */
    private static final Key<Boolean> FILLED = Key.create("UbiquitousLanguage.extractedNamesFilled");
    private static final Key<Answer> ANSWER = Key.create("UbiquitousLanguage.extractedNames");

    /** Whether the IDE is asking for a new name instead of renaming something. */
    public static boolean isExtracting(InplaceRefactoring refactoring) {
        // Methods are extracted with an anonymous subclass, so it can only be recognized by not being a rename
        return refactoring instanceof InplaceVariableIntroducer || !(refactoring instanceof VariableInplaceRenamer);
    }

    /**
     * Handles extracted methods. With several candidates the IDE opens the list before it marks the editor, so
     * {@link #activeLookupChanged} misses it. With a single one it opens no list, so open one when there are names to add.
     */
    @Override
    public void templateStarted(@NotNull TemplateState state) {
        Project project = state.getProject();
        // The IDE marks the editor right after this event
        ApplicationManager.getApplication().invokeLater(() -> {
            if (state.isFinished() || !(state.getEditor() instanceof Editor editor)) return;
            InplaceRefactoring refactoring = editor.getUserData(InplaceRefactoring.INPLACE_RENAMER);
            if (refactoring == null || refactoring instanceof InplaceVariableIntroducer || !isExtracting(refactoring)) return;
            if (LookupManager.getActiveLookup(editor) instanceof LookupImpl open) {
                fill(project, open, refactoring, state);
                return;
            }
            TextRange range = nameRange(state);
            if (range == null) return;
            String name = range.substring(editor.getDocument().getText());
            if (!asksAi(project)) {
                if (isRelevant(project)) RenameRecommender.ask(project, true);
                if (names(project).suggest(name).isEmpty()) return;
            }
            LookupElement item = LookupElementBuilder.create(name);
            Lookup opened = LookupManager.getInstance(project).showLookup(editor, new LookupElement[]{item}, "");
            if (!(opened instanceof LookupImpl lookup)) return;
            // Like the IDE's own list here, Enter accepts what is typed until the user moves into the list
            lookup.setLookupFocusDegree(LookupFocusDegree.UNFOCUSED);
            RenameMarks.finishOnSelect(lookup, Set.of(item), chosen -> { });
        }, ModalityState.nonModal(), project.getDisposed());
    }

    @Override
    public void activeLookupChanged(@Nullable Lookup oldLookup, @Nullable Lookup newLookup) {
        if (!(newLookup instanceof LookupImpl lookup)) return;
        Editor editor = lookup.getEditor();
        InplaceRefactoring refactoring = editor.getUserData(InplaceRefactoring.INPLACE_RENAMER);
        TemplateState state = TemplateManagerImpl.getTemplateState(editor);
        if (refactoring == null || !isExtracting(refactoring) || state == null || state.isFinished()) return;
        Project project = lookup.getProject();
        // The list is not filled yet
        ApplicationManager.getApplication().invokeLater(() -> fill(project, lookup, refactoring, state), ModalityState.nonModal(),
                ignored -> lookup.isLookupDisposed() || state.isFinished());
    }

    private static void fill(Project project, LookupImpl lookup, InplaceRefactoring refactoring, TemplateState state) {
        Editor editor = lookup.getEditor();
        TextRange range = nameRange(state);
        if (range == null || lookup.getUserData(FILLED) != null) return;
        lookup.putUserData(FILLED, true);
        addGlossaryNames(project, lookup);
        if (!isRelevant(project)) return;
        AiSettings.Data settings = AiSettings.getInstance().getState();
        if (!asksAi(project)) {
            RenameRecommender.ask(project, true);
            return;
        }
        PsiDocumentManager documents = PsiDocumentManager.getInstance(project);
        documents.commitDocument(editor.getDocument());
        PsiFile file = documents.getPsiFile(editor.getDocument());
        if (file == null) return;
        PsiElement element = NamingTarget.findElement(editor);
        if (ProjectFiles.isSecret(NamingTarget.contextFile(file, element).getName())) return;
        NamingTarget target = NamingTarget.ofExtracted(file, element, range);
        Consumer<String> chosen = name -> {
            Answer answer = editor.getUserData(ANSWER);
            RenameNewTerms.getInstance(project).extracted(target, name, state, answer == null ? null : answer.newTerms);
        };
        Answer answer = editor.getUserData(ANSWER);
        if (answer != null && answer.refactoring.refersTo(refactoring)) {
            RenameRecommender.show(lookup, target, answer.names, chosen);
            return;
        }
        RenameRecommender.start(project, lookup, target, UsageLog.Feature.EXTRACT, (names, newTerms) ->
                editor.putUserData(ANSWER, new Answer(new WeakReference<>(refactoring), List.copyOf(names), newTerms)), chosen);
    }

    /** Without a glossary no code is sent. Someone who declined this for Rename is not asked again. */
    private static boolean isRelevant(Project project) {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        boolean declined = settings.extractAiAnswered || settings.renameAiAnswered && !settings.renameAi;
        return (settings.extractAi || !declined) && GlossaryService.getInstance(project).findFile() != null;
    }

    private static boolean asksAi(Project project) {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        return settings.extractAi && settings.agreed() && isRelevant(project);
    }

    /** Where the name is being entered, or null while another part of the template is, such as the type of a variable. */
    private static @Nullable TextRange nameRange(TemplateState state) {
        TextRange current = state.getCurrentVariableRange();
        if (current == null || current.isEmpty()) return null;
        // The first is used for variables and the second for methods
        for (String variable : List.of("PrimaryVariable", "Primary_0")) {
            if (current.equals(state.getVariableRange(variable))) return current;
        }
        return null;
    }

    private static GlossaryNames names(Project project) {
        return GlossaryService.getInstance(project).glossary().names();
    }

    /** Names the IDE suggests, with their words replaced by the terms of the glossary. */
    private static void addGlossaryNames(Project project, LookupImpl lookup) {
        List<String> shown = lookup.getItems().stream().map(LookupElement::getLookupString).toList();
        Set<String> names = new LinkedHashSet<>();
        for (String name : shown) names.addAll(names(project).suggest(name));
        shown.forEach(names::remove);
        if (names.isEmpty()) return;
        Set<LookupElement> added = new LinkedHashSet<>();
        for (String name : names) {
            LookupElement item = LookupElementBuilder.create(name).withIcon(RenameMarks.ICON)
                    .withTypeText(Texts.get("rename.mark.glossary"));
            added.add(item);
            lookup.addItem(item, new PlainPrefixMatcher(""));
        }
        RenameMarks.finishOnSelect(lookup, added, name -> { });
        lookup.refreshUi(false, false);
    }
}
