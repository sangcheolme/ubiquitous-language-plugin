package io.github.ubiquitous.ai;

import io.github.ubiquitous.Texts;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.process.CapturingProcessHandler;
import com.intellij.execution.process.ProcessOutput;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.io.FileUtil;
import io.github.ubiquitous.glossary.Glossary;
import io.github.ubiquitous.settings.AiSettings;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 터미널에서 로그인해 둔 Claude Code 또는 Codex CLI로 추천을 받는다.
 * Claude는 이름을 먼저 빠르게 받고 이유와 용어 제안을 나중에 받는다. Codex는 한 번에 모두 받는다.
 */
public final class AiClient {

    private static final int CODEX_TIMEOUT_MS = 120_000;
    private static final int CODEX_EDIT_TIMEOUT_MS = 900_000;
    /** 용어 수십 개를 한 번에 쓰므로 이름 추천보다 오래 걸린다. */
    private static final int DISCOVER_TIMEOUT_MS = 300_000;

    /** detailed가 false면 names에 이름만 있고, 이유와 용어 제안은 {@link #details}로 받아야 한다. */
    public record Names(Suggestion suggestion, boolean detailed) {
    }

    private AiClient() {
    }

    /** 다음 추천이 바로 시작되도록 프로세스를 준비한다. 백그라운드에서 호출한다. */
    public static void warmUp() {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        if (settings.provider != Provider.CLAUDE) {
            ClaudeStandby.getInstance().stop();
            return;
        }
        try {
            ClaudeStandby.getInstance().prepare(namesSpec(settings));
        } catch (ExecutionException ignored) {
            // 실행 파일이 없다는 안내는 실제로 추천을 요청할 때 한다
        }
    }

    public static Names names(NamingRequest request, Glossary glossary, ProgressIndicator indicator)
            throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        String prompt = Prompt.user(request, glossary.relevant(request), glossary.terms().size());
        if (settings.provider == Provider.CODEX) {
            return new Names(correct(parse(runCodex(settings, Prompt.all() + "\nAnswer right away without running tools or commands.", Prompt.SCHEMA,
                    prompt, null, CODEX_TIMEOUT_MS, indicator), glossary), request, glossary), true);
        }
        ClaudeSession.Spec spec = namesSpec(settings);
        String json;
        ClaudeSession standby = ClaudeStandby.getInstance().take(spec);
        try {
            json = askStandby(standby, spec, prompt, indicator);
        } finally {
            ApplicationManager.getApplication().executeOnPooledThread(AiClient::warmUp);
        }
        try {
            return new Names(correct(Suggestion.parseNames(json), request, glossary), false);
        } catch (IllegalArgumentException e) {
            throw new ExecutionException(e.getMessage(), e);
        }
    }

    /** 이미 추천한 이름들의 이유와, 사전에 추가할 용어를 받는다. */
    public static Suggestion details(NamingRequest request, List<Suggestion.Name> names, Glossary glossary,
                                     ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        String recommended = String.join(", ", names.stream().map(Suggestion.Name::name).toList());
        // 추천한 이름에 쓰인 용어도 근거로 찾을 수 있게 검색에 넣는다
        NamingRequest search = new NamingRequest(request.kind(), request.currentName(),
                request.intent() + "\n" + recommended, request.language(), request.fileName(), request.code(), request.focus());
        String prompt = Prompt.user(request, glossary.relevant(search), glossary.terms().size())
                + "\nRecommended names: " + recommended + "\n";
        ClaudeSession session = ClaudeSession.start(new ClaudeSession.Spec(
                Cli.resolve(Provider.CLAUDE, settings.claudePath), settings.claudeModel, Prompt.details(), Prompt.SCHEMA));
        return parse(session.ask(prompt, indicator), glossary);
    }

    /** 코드에서 모은 이름으로 용어 초안을 만들게 하고, {@link Prompt#DISCOVER_SCHEMA} 형식의 결과를 받는다. */
    public static String discover(String prompt, ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        if (settings.provider == Provider.CODEX) {
            return runCodex(settings, Prompt.discover(), Prompt.DISCOVER_SCHEMA, prompt, null, DISCOVER_TIMEOUT_MS, indicator);
        }
        return ClaudeSession.start(new ClaudeSession.Spec(Cli.resolve(Provider.CLAUDE, settings.claudePath),
                settings.claudeModel, Prompt.discover(), Prompt.DISCOVER_SCHEMA), DISCOVER_TIMEOUT_MS).ask(prompt, indicator);
    }

    /** dir 안의 파일에 용어 변경을 반영하게 하고, {@link Prompt#EDIT_SCHEMA} 형식의 결과를 받는다. */
    public static String edit(Path dir, String prompt, ProgressIndicator indicator) throws ExecutionException {
        AiSettings.Data settings = AiSettings.getInstance().getState();
        if (settings.provider == Provider.CODEX) {
            return runCodex(settings, Prompt.edit(), Prompt.EDIT_SCHEMA, prompt, dir, CODEX_EDIT_TIMEOUT_MS, indicator);
        }
        return ClaudeSession.startEditing(new ClaudeSession.Spec(Cli.resolve(Provider.CLAUDE, settings.claudePath),
                settings.claudeModel, Prompt.edit(), Prompt.EDIT_SCHEMA), dir).ask(prompt, indicator);
    }

    /** 보내지 않은 용어의 비권장 표현을 AI가 썼을 수 있으므로 전체 사전으로 다시 확인한다. */
    private static Suggestion correct(Suggestion suggestion, NamingRequest request, Glossary glossary) {
        Map<String, Suggestion.Name> names = new LinkedHashMap<>();
        for (Suggestion.Name name : suggestion.names()) {
            String corrected = glossary.names().correct(name.name(), request.kind());
            names.putIfAbsent(corrected, new Suggestion.Name(corrected, name.reason(), name.terms()));
        }
        return new Suggestion(List.copyOf(names.values()), suggestion.newTerms());
    }

    private static String askStandby(ClaudeSession standby, ClaudeSession.Spec spec, String prompt,
                                     ProgressIndicator indicator) throws ExecutionException {
        if (standby != null) {
            try {
                return standby.ask(prompt, indicator);
            } catch (ClaudeSession.ProcessEndedException ignored) {
                // 오래 기다리는 동안 끊긴 프로세스일 수 있으므로 새로 켜서 한 번 더 시도한다
            }
        }
        return ClaudeSession.start(spec).ask(prompt, indicator);
    }

    private static ClaudeSession.Spec namesSpec(AiSettings.Data settings) throws ExecutionException {
        return new ClaudeSession.Spec(Cli.resolve(Provider.CLAUDE, settings.claudePath), settings.claudeModel,
                Prompt.NAMES, Prompt.NAMES_SCHEMA);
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
                                   @Nullable Path editDir, int timeout, ProgressIndicator indicator) throws ExecutionException {
        Path workDir = null;
        try {
            workDir = Files.createTempDirectory("ubiquitous-language");
            Path schema = Files.writeString(workDir.resolve("schema.json"), schemaJson);
            Path answer = workDir.resolve("answer.json");
            Path input = Files.writeString(workDir.resolve("prompt.txt"),
                    system + "\n\n" + prompt);
            List<String> args = new ArrayList<>(List.of("exec", "--sandbox", editDir == null ? "read-only" : "workspace-write", "--skip-git-repo-check",
                    "--ephemeral", "--output-schema", schema.toString(), "--output-last-message", answer.toString()));
            if (!settings.codexModel.isBlank()) args.addAll(List.of("--model", settings.codexModel.strip()));
            args.add("-");
            ProcessOutput output = new CapturingProcessHandler(
                    Cli.command(Cli.resolve(Provider.CODEX, settings.codexPath), args,
                            editDir == null ? workDir : editDir).withInput(input.toFile()))
                    .runProcessWithProgressIndicator(indicator, timeout);
            if (output.isCancelled()) throw new ProcessCanceledException();
            if (output.isTimeout()) throw new ExecutionException(Texts.get("ai.timeout", "Codex"));
            if (output.getExitCode() != 0 || !Files.exists(answer)) {
                throw new ExecutionException(Texts.get("ai.codex.failed", output.getExitCode(),
                        Cli.tail(output.getStderr().isBlank() ? output.getStdout() : output.getStderr())));
            }
            return Files.readString(answer);
        } catch (IOException e) {
            throw new ExecutionException(e.getMessage(), e);
        } finally {
            if (workDir != null) FileUtil.delete(workDir.toFile());
        }
    }
}
