package io.github.ubiquitous;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import io.github.ubiquitous.ai.AiClient;
import io.github.ubiquitous.glossary.GlossaryService;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.NotNull;

/** Prepares the AI when a project with a glossary is opened, so that even the first suggestion is fast. */
public final class WarmUpActivity implements ProjectActivity {

    @Override
    public Object execute(@NotNull Project project, @NotNull Continuation<? super Unit> continuation) {
        if (ApplicationManager.getApplication().isUnitTestMode()) return Unit.INSTANCE;
        GlossaryService glossary = GlossaryService.getInstance(project);
        glossary.refresh(false);
        if (ReadAction.computeBlocking(glossary::findFile) != null) AiClient.warmUp();
        return Unit.INSTANCE;
    }
}
