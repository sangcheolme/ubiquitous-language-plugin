package io.github.ubiquitous.ai;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import io.github.ubiquitous.Texts;
import org.jetbrains.annotations.NotNull;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 플러그인이 쓴 토큰 수를 날짜와 기능별로 이 컴퓨터에만 남긴다. 보낸 내용은 남기지 않는다. */
@Service(Service.Level.APP)
@State(name = "UbiquitousLanguageUsage", storages = @Storage(value = "ubiquitousLanguageUsage.xml", roamingType = RoamingType.DISABLED))
public final class UsageLog implements PersistentStateComponent<UsageLog.Data> {

    public static final int DAYS = 30;

    public enum Feature {
        NAMES, RENAME, DISCOVER, EDIT;

        @Override
        public String toString() {
            return Texts.get("tokens." + name().toLowerCase(Locale.ROOT));
        }
    }

    /** XML로 저장하므로 필드가 공개되어 있고 기본 생성자가 있어야 한다. */
    public static class Entry {
        public String date = "";
        public Feature feature = Feature.NAMES;
        public Provider provider = Provider.CLAUDE;
        public int calls;
        public int unknown;
        public long input;
        public long cached;
        public long output;
    }

    public static class Data {
        public List<Entry> entries = new ArrayList<>();
    }

    /** 한 기간에 기능 하나가 쓴 양. */
    public record Total(Feature feature, Provider provider, int calls, TokenUsage usage) {
    }

    /** 작업 하나가 쓴 양을 더하면서 기록에도 남긴다. */
    public static final class Meter {
        private final Feature feature;
        private TokenUsage total = TokenUsage.NONE;

        public Meter(Feature feature) {
            this.feature = feature;
        }

        synchronized void add(Provider provider, TokenUsage usage) {
            total = total.plus(usage);
            getInstance().record(LocalDate.now(), feature, provider, usage);
        }

        public synchronized TokenUsage total() {
            return total;
        }
    }

    private Data data = new Data();

    public static UsageLog getInstance() {
        return ApplicationManager.getApplication().getService(UsageLog.class);
    }

    synchronized void record(LocalDate today, Feature feature, Provider provider, TokenUsage usage) {
        // 날짜는 ISO 형식이라 글자로 비교해도 순서가 맞는다
        String date = today.toString(), oldest = today.minusDays(DAYS - 1).toString();
        data.entries.removeIf(entry -> entry.date.compareTo(oldest) < 0);
        Entry entry = data.entries.stream().filter(each -> each.date.equals(date) && each.feature == feature && each.provider == provider)
                .findFirst().orElse(null);
        if (entry == null) {
            entry = new Entry();
            entry.date = date;
            entry.feature = feature;
            entry.provider = provider;
            data.entries.add(entry);
        }
        entry.calls++;
        entry.unknown += usage.unknown();
        entry.input += usage.input();
        entry.cached += usage.cached();
        entry.output += usage.output();
    }

    /** 오늘까지 days일 동안 쓴 양. 쓰지 않은 기능은 뺀다. */
    public synchronized List<Total> totals(LocalDate today, int days) {
        String from = today.minusDays(days - 1).toString();
        List<Total> totals = new ArrayList<>();
        for (Feature feature : Feature.values()) {
            for (Provider provider : Provider.values()) {
                int calls = 0;
                TokenUsage usage = TokenUsage.NONE;
                for (Entry entry : data.entries) {
                    if (entry.feature != feature || entry.provider != provider || entry.date.compareTo(from) < 0) continue;
                    calls += entry.calls;
                    usage = usage.plus(new TokenUsage(entry.input, entry.cached, entry.output, entry.unknown));
                }
                if (calls > 0) totals.add(new Total(feature, provider, calls, usage));
            }
        }
        return totals;
    }

    public synchronized void clear() {
        data.entries.clear();
    }

    /** 저장하는 동안 다른 스레드가 더할 수 있으므로 복사해서 준다. */
    @Override
    public synchronized @NotNull Data getState() {
        Data copy = new Data();
        for (Entry entry : data.entries) {
            Entry each = new Entry();
            each.date = entry.date;
            each.feature = entry.feature;
            each.provider = entry.provider;
            each.calls = entry.calls;
            each.unknown = entry.unknown;
            each.input = entry.input;
            each.cached = entry.cached;
            each.output = entry.output;
            copy.entries.add(each);
        }
        return copy;
    }

    @Override
    public synchronized void loadState(@NotNull Data state) {
        data = state;
    }
}
