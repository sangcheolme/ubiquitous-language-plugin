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

/** Records the tokens used by the plugin by date and feature, on this computer only. What was sent is not recorded. */
@Service(Service.Level.APP)
@State(name = "UbiquitousLanguageUsage", storages = @Storage(value = "ubiquitousLanguageUsage.xml", roamingType = RoamingType.DISABLED))
public final class UsageLog implements PersistentStateComponent<UsageLog.Data> {

    public static final int DAYS = 30;

    public enum Feature {
        NAMES, RENAME, EXTRACT, DISCOVER, EDIT;

        @Override
        public String toString() {
            return Texts.get("tokens." + name().toLowerCase(Locale.ROOT));
        }
    }

    /** Stored as XML, so it needs public fields and a default constructor. */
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

    /** What one feature used in a period. */
    public record Total(Feature feature, Provider provider, int calls, TokenUsage usage) {
    }

    /** Adds up what one task uses and records it as well. */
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
        // ISO dates sort correctly as text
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

    /** What was used over the last {@code days} days including today. Unused features are left out. */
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

    /** Another thread may add an entry while this is being saved, so return a copy. */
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
