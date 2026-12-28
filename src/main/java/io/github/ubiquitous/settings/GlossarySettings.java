package io.github.ubiquitous.settings;

import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.project.Project;
import com.intellij.util.messages.Topic;
import org.jetbrains.annotations.NotNull;

/** Settings stored per project: the path of the glossary file. */
@Service(Service.Level.PROJECT)
@State(name = "UbiquitousLanguageGlossary", storages = @Storage("ubiquitousLanguage.xml"))
public final class GlossarySettings implements PersistentStateComponent<GlossarySettings.Data> {

    /** Reports that the path of the glossary file was changed. */
    public static final Topic<Runnable> CHANGED = Topic.create("Ubiquitous Language glossary path", Runnable.class);

    public static class Data {
        public String path = "";
    }

    private Data data = new Data();

    public static GlossarySettings getInstance(Project project) {
        return project.getService(GlossarySettings.class);
    }

    public String path() {
        return data.path == null ? "" : data.path.strip();
    }

    @Override
    public @NotNull Data getState() {
        return data;
    }

    @Override
    public void loadState(@NotNull Data state) {
        data = state;
    }
}
