package io.github.ubiquitous.action;

import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import com.intellij.codeInsight.completion.PlainPrefixMatcher;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementBuilder;
import com.intellij.codeInsight.lookup.LookupEvent;
import com.intellij.codeInsight.lookup.LookupListener;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.execution.ExecutionException;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.ai.Suggestion;
import io.github.ubiquitous.ai.UsageLog;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.rename.RenameMarks;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** 열려 있는 Rename(⇧F6) 목록에 AI 추천을 채운다. 설정에서 켠 경우에만 AI를 호출한다. */
public final class RenameRecommender {

    private static final Key<Boolean> QUESTION_SHOWN = Key.create("UbiquitousLanguage.renameQuestionShown");
    private static final Key<Boolean> ERROR_SHOWN = Key.create("UbiquitousLanguage.renameErrorShown");

    private RenameRecommender() {
    }

    /** 목록을 열어 AI 추천을 받거나 물어볼 만한 프로젝트인가. 용어 사전이 없으면 코드를 보내지 않는다. */
    public static boolean isRelevant(Project project) {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        return (settings.renameAi || !settings.renameAiAnswered)
                && GlossaryService.getInstance(project).findFile() != null;
    }

    /**
     * 목록이 열리면 할 일을 준비한다. 할 일이 없으면 null이다.
     * 목록이 열릴 때는 IDE가 이름을 지운 뒤라 요소가 무효일 수 있으므로, 필요한 내용은 여기서 읽어 둔다.
     */
    public static @Nullable Consumer<LookupImpl> prepare(PsiElement element) {
        Project project = element.getProject();
        if (!isRelevant(project)) return null;
        if (!AiSettings.getInstance().getState().renameAi) return lookup -> ask(project);
        if (!(element instanceof PsiNamedElement named) || named.getName() == null
                || element.getContainingFile() == null || !element.isWritable()
                || ProjectFiles.isSecret(element.getContainingFile().getName())) return null;
        NamingTarget target = NamingTarget.ofRename(named);
        return lookup -> start(project, lookup, target);
    }

    private static void start(Project project, LookupImpl lookup, NamingTarget target) {
        ProgressIndicator indicator = new EmptyProgressIndicator();
        Disposer.register(lookup, indicator::cancel);
        lookup.setCalculating(true);
        // IDE가 기본 안내문을 넣은 뒤에 바꾼다
        update(lookup, () -> {
            if (lookup.isCalculating()) {
                message(lookup, Texts.get("rename.loading", AiSettings.getInstance().getState().provider));
            }
        });
        ApplicationManager.getApplication().executeOnPooledThread(() -> load(project, lookup, target, indicator));
    }

    private static void load(Project project, LookupImpl lookup, NamingTarget target, ProgressIndicator indicator) {
        try {
            List<Suggestion.Name> all = AiClient.names(target.request(), GlossaryService.getInstance(project).glossary(),
                    new UsageLog.Meter(UsageLog.Feature.RENAME), indicator).suggestion().names();
            List<String> names = ReadAction.computeBlocking(() -> {
                List<String> accepted = all.stream().map(Suggestion.Name::name).filter(target::accepts).toList();
                if (!accepted.isEmpty()) target.remember(accepted);
                return accepted;
            });
            update(lookup, () -> show(lookup, target.request().currentName(), names));
        } catch (ProcessCanceledException ignored) {
            // 목록을 닫았다
        } catch (ExecutionException e) {
            update(lookup, () -> {
                lookup.setCalculating(false);
                message(lookup, Texts.get("rename.failed"));
                lookup.refreshUi(false, false);
                // Rename은 자주 쓰므로 자세한 알림은 한 번만 띄운다
                if (project.getUserData(ERROR_SHOWN) != null) return;
                project.putUserData(ERROR_SHOWN, true);
                SuggestNamesAction.notify(project, e.getMessage(), NotificationType.ERROR);
            });
        }
    }

    private static void show(LookupImpl lookup, String currentName, List<String> names) {
        lookup.setCalculating(false);
        Set<String> shown = new HashSet<>(lookup.getItems().stream().map(LookupElement::getLookupString).toList());
        shown.add(currentName);
        Set<LookupElement> added = new HashSet<>();
        for (String name : names) {
            if (!shown.add(name)) continue;
            LookupElement item = LookupElementBuilder.create(name).withIcon(RenameMarks.ICON).withTypeText(RenameMarks.ai());
            added.add(item);
            lookup.addItem(item, new PlainPrefixMatcher(""));
        }
        message(lookup, added.isEmpty() ? Texts.get("rename.empty") : Texts.get("rename.done"));
        lookup.addLookupListener(new LookupListener() {
            @Override
            public void itemSelected(@NotNull LookupEvent event) {
                // 처음부터 있던 항목은 IDE가 처리한다. 나중에 더한 항목은 여기서 Rename을 끝낸다
                if (!added.contains(event.getItem())) return;
                TemplateState state = TemplateManagerImpl.getTemplateState(lookup.getEditor());
                if (state == null || state.isFinished()) return;
                PsiDocumentManager.getInstance(lookup.getProject()).commitAllDocuments();
                state.considerNextTabOnLookupItemSelected(event.getItem());
            }
        });
        lookup.refreshUi(false, false);
    }

    private static void message(LookupImpl lookup, String text) {
        lookup.getAdvertiser().clearAdvertisements();
        lookup.addAdvertisement(text, null);
    }

    private static void update(LookupImpl lookup, Runnable runnable) {
        ApplicationManager.getApplication().invokeLater(runnable, ModalityState.nonModal(),
                ignored -> lookup.isLookupDisposed());
    }

    /** 답할 때까지 IDE를 켤 때마다 한 번만 묻는다. */
    private static void ask(Project project) {
        if (project.getUserData(QUESTION_SHOWN) != null) return;
        project.putUserData(QUESTION_SHOWN, true);
        AiSettings.Data settings = AiSettings.getInstance().getState();
        NotificationGroupManager.getInstance().getNotificationGroup("Ubiquitous Language Question")
                .createNotification(Texts.get("rename.question"),
                        Texts.get("rename.question.detail", settings.provider), NotificationType.INFORMATION)
                .addAction(NotificationAction.createSimpleExpiring(Texts.get("rename.on"), () -> {
                    settings.renameAi = true;
                    settings.renameAiAnswered = true;
                    SuggestNamesAction.notify(project, Texts.get("rename.enabled"), NotificationType.INFORMATION);
                }))
                .addAction(NotificationAction.createSimpleExpiring(Texts.get("rename.off"), () -> settings.renameAiAnswered = true))
                .notify(project);
    }
}
