package io.github.ubiquitous.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import io.github.ubiquitous.ai.Provider;
import com.intellij.util.messages.Topic;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/** The path of the CLI and the consent to send code differ per computer, so they are left out of settings sync. */
@Service(Service.Level.APP)
@State(name = "UbiquitousLanguageAi", storages = @Storage(value = "ubiquitousLanguageAi.xml", roamingType = RoamingType.DISABLED))
public final class AiSettings implements PersistentStateComponent<AiSettings.Data> {

    /** The UI language was changed. Open windows listen to this and redraw. */
    @Topic.AppLevel
    public static final Topic<Runnable> LANGUAGE = new Topic<>("Ubiquitous Language display language", Runnable.class);

    public static class Data {
        public Provider provider = Provider.CLAUDE;
        public String claudePath = "";
        public String claudeModel = "sonnet";
        public String codexPath = "";
        public String codexModel = "";
        /** The UI language. Empty follows the IDE and the operating system. */
        public String language = "";
        /** Calls the AI on every Rename (⇧F6). */
        public boolean renameAi = false;
        /** The user has already decided about {@link #renameAi}. */
        public boolean renameAiAnswered = false;
        /**
         * Calls the AI whenever a variable, method and so on is extracted. Separate from {@link #renameAi}, because that
         * consent was only about renaming and variables are extracted far more often.
         */
        public boolean extractAi = false;
        /** The user has already decided about {@link #extractAi}. */
        public boolean extractAiAnswered = false;
        /** Starts the AI in advance so that suggestions do not wait for it. */
        public boolean standby = true;
        /** The AIs the user agreed to send code and terms to. */
        public List<Provider> agreed = new ArrayList<>();

        /** Whether code may be sent to the AI selected now. */
        public boolean agreed() {
            return agreed.contains(provider);
        }

        public void agree() {
            if (!agreed()) agreed.add(provider);
        }
    }

    private Data data = new Data();

    public static AiSettings getInstance() {
        return ApplicationManager.getApplication().getService(AiSettings.class);
    }

    @Override
    public @NotNull Data getState() {
        return data;
    }

    @Override
    public void loadState(@NotNull Data state) {
        data = state;
        // Before 0.20, the consent given when turning on Rename was not stored separately
        if (data.renameAi && data.agreed.isEmpty()) data.agree();
    }
}
