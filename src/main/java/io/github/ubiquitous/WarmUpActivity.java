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

/** 용어 사전이 있는 프로젝트를 열면 첫 추천부터 빠르도록 AI를 준비한다. */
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
