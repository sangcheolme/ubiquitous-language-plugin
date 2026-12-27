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

/** CLI의 경로와, 코드를 보내도 된다는 답은 컴퓨터마다 다르므로 설정 동기화로 옮기지 않는다. */
@Service(Service.Level.APP)
@State(name = "UbiquitousLanguageAi", storages = @Storage(value = "ubiquitousLanguageAi.xml", roamingType = RoamingType.DISABLED))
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
        /** Rename(⇧F6)을 할 때마다 AI를 호출한다. */
        public boolean renameAi = false;
        /** renameAi를 켤지 사용자가 이미 정했다. */
        public boolean renameAiAnswered = false;
        /** 추천을 기다리지 않도록 AI를 미리 켜 둔다. */
        public boolean standby = true;
        /** 코드와 용어를 보내도 된다고 사용자가 답한 AI. */
        public List<Provider> agreed = new ArrayList<>();

        /** 지금 고른 AI에 코드를 보내도 된다. */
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
        // 0.20 이전에는 Rename을 켤 때 받은 동의를 따로 적어 두지 않았다
        if (data.renameAi && data.agreed.isEmpty()) data.agree();
    }
}
