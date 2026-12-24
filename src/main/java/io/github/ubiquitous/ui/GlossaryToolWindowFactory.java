package io.github.ubiquitous.ui;

import io.github.ubiquitous.Texts;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import org.jetbrains.annotations.NotNull;

public final class GlossaryToolWindowFactory implements ToolWindowFactory, DumbAware {

    /** plugin.xml의 제목은 IDE 언어만 따르므로, 설정에서 고른 언어로 다시 적는다. */
    @Override
    public void init(@NotNull ToolWindow toolWindow) {
        toolWindow.setStripeTitle(Texts.get("toolwindow.stripe.UbiquitousLanguage"));
        toolWindow.setTitle(Texts.get("toolwindow.stripe.UbiquitousLanguage"));
    }

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        GlossaryPanel panel = new GlossaryPanel(project, toolWindow.getDisposable());
        Content content = ContentFactory.getInstance().createContent(panel, null, false);
        toolWindow.getContentManager().addContent(content);
    }
}
