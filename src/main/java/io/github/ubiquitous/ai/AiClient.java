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
 * 터미널에서 로그인해 둔 Claude Code 또는 Codex CLI로 추천을 받는다.
 * Claude는 이름을 먼저 빠르게 받고, 같은 대화에서 이유와 용어 제안을 나중에 받는다. Codex는 한 번에 모두 받는다.
 */
public final class AiClient {

    private static final int CODEX_TIMEOUT_MS = 120_000;
    private static final int CODEX_EDIT_TIMEOUT_MS = 900_000;
    /** 용어 수십 개를 한 번에 쓰므로 이름 추천보다 오래 걸린다. */
    private static final int DISCOVER_TIMEOUT_MS = 300_000;

    /** Claude Code가 요청마다 붙이는 양이다. 두 글자만 보내도 1,300토큰쯤 쓴다. */
    private static final int CLI_TOKENS = 1_300;

    /** detailed가 false면 names에 이름만 있고, 이유와 용어 제안은 {@link #details}로 받아야 한다. */
    public record Names(Suggestion suggestion, boolean detailed, @Nullable ClaudeSession session) implements AutoCloseable {

        /** 이유를 묻지 않고 끝낼 때 남겨 둔 프로세스를 끝낸다. 이미 끝났으면 아무 일도 하지 않는다. */
        @Override
        public void close() {
            if (session != null) session.close();
        }
    }

    private AiClient() {
    }

    /** 다음 추천이 바로 시작되도록 프로세스를 준비한다. 백그라운드에서 호출한다. */
    public static void warmUp() {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        // 한 번도 쓰지 않은 사람의 컴퓨터에서 프로세스를 켜 두지 않는다
        if (settings.provider != Provider.CLAUDE || !settings.standby || !settings.agreed()) {
            ClaudeStandby.getInstance().stop();
            return;
        }
        try {
            ClaudeStandby.getInstance().prepare(namesSpec(settings));
        } catch (ExecutionException ignored) {
            // 실행 파일이 없다는 안내는 실제로 추천을 요청할 때 한다
        }
    }

    /** 로그인한 계정 대신 쓰일 수 있는 API 키의 환경 변수 이름. 없으면 null이다. */
    public static @Nullable String apiKey(Provider provider) {
        return Cli.apiKey(provider, EnvironmentUtil.getEnvironmentMap());
    }

    /** 이름만 받는다. */
    public static Names names(NamingRequest request, Glossary glossary, UsageLog.Meter meter, ProgressIndicator indicator)
            throws ExecutionException {
        return names(request, glossary, false, meter, indicator);
    }

    /** keep이면 {@link #details}가 이어서 물을 수 있게 대화를 남긴다. 받은 쪽에서 닫아야 한다. */
    public static Names names(NamingRequest request, Glossary glossary, boolean keep, UsageLog.Meter meter, ProgressIndicator indicator)
            throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        String prompt = Prompt.user(request, glossary.relevant(request), glossary);
        if (settings.provider == Provider.CODEX) {
            return new Names(correct(parse(runCodex(settings, Prompt.all() + "\nAnswer right away without running tools or commands.", Prompt.SCHEMA,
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
                    // 오래 기다리는 동안 끊긴 프로세스일 수 있으므로 새로 켜서 한 번 더 시도한다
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
     * 이미 추천한 이름들의 이유와, 사전에 추가할 용어를 받는다. answer는 이름을 받은 대화이고 names는 그중 보여 준 이름이다.
     * 대화가 남아 있으면 이어서 물어 사전과 코드를 다시 보내지 않는다.
     */
    public static Suggestion details(NamingRequest request, Names answer, List<Suggestion.Name> names, Glossary glossary,
                                     UsageLog.Meter meter, ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        String recommended = String.join(", ", names.stream().map(Suggestion.Name::name).toList());
        // 추천한 이름에 쓰인 용어도 근거로 찾을 수 있게 검색에 넣는다
        NamingRequest search = new NamingRequest(request.kind(), request.currentName(),
                request.intent() + "\n" + recommended, request.language(), request.fileName(), request.code(), request.focus());
        List<Term> related = glossary.relevant(search);
        String question = Prompt.details(recommended), json = null;
        if (answer.session() != null) {
            List<Term> sent = glossary.relevant(request);
            try {
                json = answer.session().ask(Prompt.more(related.stream().filter(term -> !sent.contains(term)).toList()) + question, meter, indicator);
            } catch (ClaudeSession.ProcessEndedException ignored) {
                // 그사이 끊긴 대화면 처음부터 다시 묻는다
            }
        }
        if (json == null) json = ClaudeSession.start(namesSpec(settings)).ask(Prompt.user(request, related, glossary) + "\n" + question, meter, indicator);
        try {
            return Suggestion.parseDetails(json, glossary.terms());
        } catch (IllegalArgumentException e) {
            throw new ExecutionException(e.getMessage(), e);
        }
    }

    /** 용어 초안을 만들 때 보낼 토큰을 어림한다. */
    public static long estimateDiscover(String prompt) {
        return CLI_TOKENS + TokenUsage.estimate(Prompt.discover() + Prompt.DISCOVER_SCHEMA + prompt);
    }

    /** 코드에서 모은 이름으로 용어 초안을 만들게 하고, {@link Prompt#DISCOVER_SCHEMA} 형식의 결과를 받는다. */
    public static String discover(String prompt, ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        UsageLog.Meter meter = new UsageLog.Meter(UsageLog.Feature.DISCOVER);
        if (settings.provider == Provider.CODEX) {
            return runCodex(settings, Prompt.discover(), Prompt.DISCOVER_SCHEMA, prompt, null, DISCOVER_TIMEOUT_MS, meter, indicator);
        }
        return ClaudeSession.start(new ClaudeSession.Spec(Cli.resolve(Provider.CLAUDE, settings.claudePath),
                settings.claudeModel, Prompt.discover(), Prompt.DISCOVER_SCHEMA), DISCOVER_TIMEOUT_MS).ask(prompt, meter, indicator);
    }

    /** dir 안의 파일에 용어 변경을 반영하게 하고, {@link Prompt#EDIT_SCHEMA} 형식의 결과를 받는다. */
    public static String edit(Path dir, String prompt, ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        UsageLog.Meter meter = new UsageLog.Meter(UsageLog.Feature.EDIT);
        if (settings.provider == Provider.CODEX) {
            return runCodex(settings, Prompt.edit(), Prompt.EDIT_SCHEMA, prompt, dir, CODEX_EDIT_TIMEOUT_MS, meter, indicator);
        }
        return ClaudeSession.startEditing(new ClaudeSession.Spec(Cli.resolve(Provider.CLAUDE, settings.claudePath),
                settings.claudeModel, Prompt.edit(), Prompt.EDIT_SCHEMA), dir).ask(prompt, meter, indicator);
    }

    /** AI가 코드 이름 대신 용어를 그대로 썼을 수 있으므로 전체 사전으로 다시 확인한다. 동사만 다른 이름은 앞의 것만 남긴다. */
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

    /** editDir이 있으면 그 폴더의 파일을 고칠 수 있고, 없으면 읽기만 한다. */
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
            List<String> args = new ArrayList<>(List.of("exec", "--sandbox", editDir == null ? "read-only" : "workspace-write", "--skip-git-repo-check",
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
            // 로그인하지 않았을 때처럼 AI를 부르기 전에 실패했으면 세지 않는다
            if (usage.unknown() == 0 || output.isCancelled() || output.isTimeout() || output.getExitCode() == 0) meter.add(Provider.CODEX, usage);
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

    /** --json을 켜면 오류도 이벤트로 나온다. */
    private static String codexError(List<JsonObject> events, ProcessOutput output) {
        for (JsonObject event : events.reversed()) {
            JsonObject error = isType(event, "error") ? event : isType(event, "turn.failed") && event.get("error") instanceof JsonObject inner ? inner : null;
            if (error != null && error.get("message") instanceof JsonPrimitive message) return message.getAsString();
        }
        return output.getStderr().isBlank() ? output.getStdout() : output.getStderr();
    }
}
