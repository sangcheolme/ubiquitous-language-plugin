package io.github.ubiquitous.ai;

import io.github.ubiquitous.Texts;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.process.CapturingProcessHandler;
import com.intellij.execution.process.ProcessOutput;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.util.EnvironmentUtil;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Gets suggestions from the Claude Code or Codex CLI that the user is signed in to in the terminal. Claude returns
 * names first, then reasons and term suggestions in the same conversation. Codex returns everything at once.
 */
public final class AiClient {

    private static final int CODEX_TIMEOUT_MS = 120_000;
    private static final int CODEX_EDIT_TIMEOUT_MS = 900_000;
    /** Writes dozens of terms at once, so it takes longer than suggesting names. */
    private static final int DISCOVER_TIMEOUT_MS = 300_000;

    /** What the CLI itself adds to every request, measured with a prompt of a few letters. */
    private static final int CLAUDE_TOKENS = 1_300, CODEX_TOKENS = 12_000;

    /**
     * When {@code detailed} is false, {@code suggestion} holds names only; get the reasons and term suggestions with
     * {@link #details}.
     */
    public record Names(Suggestion suggestion, boolean detailed, @Nullable ClaudeSession session) implements AutoCloseable {

        /** Ends the process that was kept, when no reasons will be asked for. Does nothing if it has already ended. */
        @Override
        public void close() {
            if (session != null) session.close();
        }
    }

    private AiClient() {
    }

    /** Prepares a process so that the next suggestion starts at once. Call this in the background. */
    public static void warmUp() {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        // Do not keep a process running for someone who has never used the plugin
        if (settings.provider != Provider.CLAUDE || !settings.standby || !settings.agreed()) {
            ClaudeStandby.getInstance().stop();
            return;
        }
        try {
            ClaudeStandby.getInstance().prepare(namesSpec(settings));
        } catch (ExecutionException ignored) {
            // A missing executable is reported when the user actually asks for a suggestion
        }
    }

    /** The environment variable of an API key that may be used instead of the signed-in account, or null. */
    public static @Nullable String apiKey(Provider provider) {
        return Cli.apiKey(provider, EnvironmentUtil.getEnvironmentMap());
    }

    /** Gets names only. */
    public static Names names(NamingRequest request, Glossary glossary, UsageLog.Meter meter, ProgressIndicator indicator)
            throws ExecutionException {
        return names(request, glossary, false, meter, indicator);
    }

    /**
     * With {@code keep}, the conversation stays open so that {@link #details} can continue it. The caller must close
     * it.
     */
    public static Names names(NamingRequest request, Glossary glossary, boolean keep, UsageLog.Meter meter, ProgressIndicator indicator)
            throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        String prompt = Prompt.user(request, glossary.relevant(request), glossary);
        if (settings.provider == Provider.CODEX) {
            return new Names(correct(parse(runCodex(settings, Prompt.all() + "\nAnswer right away without running tools or commands.",
                    Prompt.SCHEMA,
                    prompt, null, CODEX_TIMEOUT_MS, meter, indicator), glossary), request, glossary), true, null);
        }
        ClaudeSession.Spec spec = namesSpec(settings);
        ClaudeSession session = ClaudeStandby.getInstance().take(spec);
        try {
            String json = null;
            if (session != null) {
                try {
                    json = session.ask(prompt, keep, meter, indicator);
                } catch (ClaudeSession.ProcessEndedException ignored) {
                    // The process may have died during a long wait, so try once more with a new one
                }
            }
            if (json == null) {
                session = ClaudeSession.start(spec);
                json = session.ask(prompt, keep, meter, indicator);
            }
            return new Names(correct(Suggestion.parseNames(json), request, glossary), false, keep ? session : null);
        } catch (IllegalArgumentException e) {
            session.close();
            throw new ExecutionException(e.getMessage(), e);
        } finally {
            ApplicationManager.getApplication().executeOnPooledThread(AiClient::warmUp);
        }
    }

    /**
     * Gets the reasons for the names already suggested and the terms to add to the glossary. {@code answer} is the
     * conversation that produced the names, and {@code names} are the ones shown. If the conversation is still open it
     * is continued, so the glossary and the code are not sent again.
     */
    public static Suggestion details(NamingRequest request, Names answer, List<Suggestion.Name> names, Glossary glossary,
                                     UsageLog.Meter meter, ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        String recommended = String.join(", ", names.stream().map(Suggestion.Name::name).toList());
        // Search with the suggested names too, so that the terms used in them can be cited
        NamingRequest search = new NamingRequest(request.kind(), request.currentName(),
                request.intent() + "\n" + recommended, request.language(), request.fileName(), request.code(), request.focus(),
                request.placeholder());
        List<Term> related = glossary.relevant(search);
        String question = Prompt.details(recommended), json = null;
        if (answer.session() != null) {
            List<Term> sent = glossary.relevant(request);
            try {
                json = answer.session().ask(Prompt.more(related.stream().filter(term -> !sent.contains(term)).toList()) + question,
                        meter, indicator);
            } catch (ClaudeSession.ProcessEndedException ignored) {
                // The conversation ended in the meantime, so ask from the start
            }
        }
        if (json == null) json = ClaudeSession.start(namesSpec(settings))
            .ask(Prompt.user(request, related, glossary) + "\n" + question, meter, indicator);
        try {
            return Suggestion.parseDetails(json, glossary.terms());
        } catch (IllegalArgumentException e) {
            throw new ExecutionException(e.getMessage(), e);
        }
    }

    /**
     * Drafts the terms of a name already chosen. {@code uncovered} are its words that are not in the glossary.
     */
    public static List<Suggestion.NewTerm> newTerms(NamingRequest request, String name, List<String> uncovered, Glossary glossary,
                                                    UsageLog.Meter meter, ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        String prompt = Prompt.user(request, glossary.relevant(request), glossary) + Prompt.chosen(name, uncovered);
        String json = settings.provider == Provider.CODEX
                ? runCodex(settings, Prompt.newTerms() + "\nAnswer right away without running tools or commands.", Prompt.NEW_TERMS_SCHEMA,
                        prompt, null, CODEX_TIMEOUT_MS, meter, indicator)
                : ClaudeSession.start(new ClaudeSession.Spec(Cli.resolve(Provider.CLAUDE, settings.claudePath), settings.claudeModel,
                        Prompt.newTerms(), Prompt.NEW_TERMS_SCHEMA)).ask(prompt, meter, indicator);
        try {
            return Suggestion.parseNewTerms(json, glossary.terms());
        } catch (IllegalArgumentException e) {
            throw new ExecutionException(e.getMessage(), e);
        }
    }

    /** Estimates the tokens sent when drafting terms with the AI chosen in the settings. */
    public static long estimateDiscover(String prompt) {
        boolean codex = AiSettings.getInstance().getState().provider == Provider.CODEX;
        return (codex ? CODEX_TOKENS : CLAUDE_TOKENS) + TokenUsage.estimate(Prompt.discover() + Prompt.DISCOVER_SCHEMA + prompt);
    }

    /**
     * Asks for draft terms based on names collected from the code. Returns the result in the {@link
     * Prompt#DISCOVER_SCHEMA} format.
     */
    public static String discover(String prompt, ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        UsageLog.Meter meter = new UsageLog.Meter(UsageLog.Feature.DISCOVER);
        if (settings.provider == Provider.CODEX) {
            return runCodex(settings, Prompt.discover(), Prompt.DISCOVER_SCHEMA, prompt, null, DISCOVER_TIMEOUT_MS, meter, indicator);
        }
        return ClaudeSession.start(new ClaudeSession.Spec(Cli.resolve(Provider.CLAUDE, settings.claudePath),
                settings.claudeModel, Prompt.discover(), Prompt.DISCOVER_SCHEMA), DISCOVER_TIMEOUT_MS).ask(prompt, meter, indicator);
    }

    /**
     * Lets the AI apply a term change to the files in {@code dir}. Returns the result in the {@link Prompt#EDIT_SCHEMA}
     * format.
     */
    public static String edit(Path dir, String prompt, ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        UsageLog.Meter meter = new UsageLog.Meter(UsageLog.Feature.EDIT);
        if (settings.provider == Provider.CODEX) {
            return runCodex(settings, Prompt.edit(), Prompt.EDIT_SCHEMA, prompt, dir, CODEX_EDIT_TIMEOUT_MS, meter, indicator);
        }
        return ClaudeSession.startEditing(new ClaudeSession.Spec(Cli.resolve(Provider.CLAUDE, settings.claudePath),
                settings.claudeModel, Prompt.edit(), Prompt.EDIT_SCHEMA), dir).ask(prompt, meter, indicator);
    }

    /**
     * The AI may have used a term instead of its code name, so names are checked against the whole glossary. Of names
     * that differ only in the verb, the first is kept.
     */
    private static Suggestion correct(Suggestion suggestion, NamingRequest request, Glossary glossary) {
        Map<String, Suggestion.Name> names = new LinkedHashMap<>();
        for (Suggestion.Name name : suggestion.names()) {
            String corrected = glossary.names().correct(name.name(), request.kind());
            names.putIfAbsent(Suggestion.withoutSynonym(corrected), new Suggestion.Name(corrected, name.reason(), name.terms()));
        }
        return new Suggestion(List.copyOf(names.values()), suggestion.newTerms());
    }

    private static ClaudeSession.Spec namesSpec(AiSettings.Data settings) throws ExecutionException {
        return new ClaudeSession.Spec(Cli.resolve(Provider.CLAUDE, settings.claudePath), settings.claudeModel,
                Prompt.NAMES, Prompt.STEPS_SCHEMA);
    }

    private static Suggestion parse(String json, Glossary glossary) throws ExecutionException {
        try {
            return Suggestion.parse(json, glossary.terms());
        } catch (IllegalArgumentException e) {
            throw new ExecutionException(e.getMessage(), e);
        }
    }

    /** With {@code editDir}, files in that folder can be edited; without it, access is read-only. */
    private static String runCodex(AiSettings.Data settings, String system, String schemaJson, String prompt,
                                   @Nullable Path editDir, int timeout, UsageLog.Meter meter,
                                   ProgressIndicator indicator) throws ExecutionException {
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("ubiquitous-language");
            Path schema = Files.writeString(workDir.resolve("schema.json"), schemaJson);
            Path answer = workDir.resolve("answer.json");
            Path input = Files.writeString(workDir.resolve("prompt.txt"),
                    system + "\n\n" + prompt);
            List<String> args = new ArrayList<>(List.of("exec", "--sandbox", editDir == null ? "read-only" : "workspace-write",
                    "--skip-git-repo-check",
                    "--ephemeral", "--json", "--output-schema", schema.toString(), "--output-last-message", answer.toString()));
            if (!settings.codexModel.isBlank()) args.addAll(List.of("--model", settings.codexModel.strip()));
            args.add("-");
            ProcessOutput output = new CapturingProcessHandler(
                    Cli.command(Cli.resolve(Provider.CODEX, settings.codexPath), args,
                            editDir == null ? workDir : editDir).withInput(input.toFile()))
                    .runProcessWithProgressIndicator(indicator, timeout);
            List<JsonObject> events = output.getStdoutLines().stream().map(ClaudeSession::parse).filter(Objects::nonNull).toList();
            TokenUsage usage = events.stream().filter(event -> isType(event, "turn.completed")).map(TokenUsage::codex)
                    .reduce(TokenUsage::plus).orElse(TokenUsage.UNKNOWN);
            // A failure before the AI was called, such as not being signed in, is not counted
            if (usage.unknown() == 0 || output.isCancelled() || output.isTimeout() || output.getExitCode() == 0)
                meter.add(Provider.CODEX, usage);
            if (output.isCancelled()) throw new ProcessCanceledException();
            if (output.isTimeout()) throw new ExecutionException(Texts.get("ai.timeout", "Codex"));
            if (output.getExitCode() != 0 || !Files.exists(answer)) {
                throw new ExecutionException(Texts.get("ai.codex.failed", output.getExitCode(),
                        Cli.tail(codexError(events, output))));
            }
            return Files.readString(answer);
        } catch (IOException e) {
            throw new ExecutionException(e.getMessage(), e);
        } finally {
            if (workDir != null) FileUtil.delete(workDir.toFile());
        }
    }

    private static boolean isType(JsonObject event, String type) {
        return event.get("type") instanceof JsonPrimitive value && value.getAsString().equals(type);
    }

    /** With --json, errors also arrive as events. */
    private static String codexError(List<JsonObject> events, ProcessOutput output) {
        for (JsonObject event : events.reversed()) {
            JsonObject error = isType(event, "error") ? event : isType(event, "turn.failed")
                    && event.get("error") instanceof JsonObject inner ? inner : null;
            if (error != null && error.get("message") instanceof JsonPrimitive message) return message.getAsString();
        }
        return output.getStderr().isBlank() ? output.getStdout() : output.getStderr();
    }
}
