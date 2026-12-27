package io.github.ubiquitous.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import io.github.ubiquitous.ai.Provider;
import com.intellij.util.messages.Topic;
import org.jetbrains.annotations.NotNull;

@Service(Service.Level.APP)
@State(name = "UbiquitousLanguageAi", storages = @Storage("ubiquitousLanguageAi.xml"))
public final class AiSettings implements PersistentStateComponent<AiSettings.Data> {

    /** 화면 언어를 바꿨다. 이미 열린 창은 이것을 듣고 다시 그린다. */
    @Topic.AppLevel
    public static final Topic<Runnable> LANGUAGE = new Topic<>("Ubiquitous Language display language", Runnable.class);

    public static class Data {
        public Provider provider = Provider.CLAUDE;
        public String claudePath = "";
        public String claudeModel = "sonnet";
        public String codexPath = "";
        public String codexModel = "";
        /** 화면 언어. 비어 있으면 IDE와 운영체제를 따른다. */
        public String language = "";
        /** 직접 등록한 구글 앱의 OAuth 클라이언트 ID. 비어 있으면 플러그인에 들어 있는 앱을 쓴다. 비밀번호는 IDE의 암호 저장소에 둔다. */
        public String googleClientId = "";
        /** Rename(⇧F6)을 할 때마다 AI를 호출한다. */
        public boolean renameAi = false;
        /** renameAi를 켤지 사용자가 이미 정했다. */
        public boolean renameAiAnswered = false;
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
    }
}
