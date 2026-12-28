package io.github.ubiquitous.ui;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.NotNull;

/** Creates the glossary tool window and keeps its text in the language chosen in the settings. */
public final class GlossaryToolWindowFactory implements ToolWindowFactory, DumbAware {

    @Override
    public void init(@NotNull ToolWindow toolWindow) {
        title(toolWindow);
        ApplicationManager.getApplication().getMessageBus().connect(toolWindow.getDisposable())
                .subscribe(AiSettings.LANGUAGE, () -> title(toolWindow));
    }

    /**
     * The title in plugin.xml follows only the IDE language, so it is set again in the language chosen in the settings.
     */
    private static void title(ToolWindow toolWindow) {
        toolWindow.setStripeTitle(Texts.get("toolwindow.stripe.UbiquitousLanguage"));
        toolWindow.setTitle(Texts.get("toolwindow.stripe.UbiquitousLanguage"));
    }

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        fill(project, toolWindow);
        // The text of buttons and tabs is fixed when they are created, so changing the language creates the window
        // again
        ApplicationManager.getApplication().getMessageBus().connect(toolWindow.getDisposable()).subscribe(AiSettings.LANGUAGE, () -> {
            Content old = toolWindow.getContentManager().getContent(0);
            if (old != null && old.getComponent() instanceof GlossaryPanel panel && !panel.canClose()) return;
            toolWindow.getContentManager().removeAllContents(true);
            fill(project, toolWindow);
        });
    }

    private static void fill(Project project, ToolWindow toolWindow) {
        Disposable disposable = Disposer.newDisposable("UbiquitousLanguage");
        Content content = ContentFactory.getInstance().createContent(new GlossaryPanel(project, disposable), null, false);
        content.setDisposer(disposable);
        toolWindow.getContentManager().addContent(content);
    }
}
