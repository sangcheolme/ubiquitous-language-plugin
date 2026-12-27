package io.github.ubiquitous.ai;

import io.github.ubiquitous.Texts;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.execution.ExecutionException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 입력을 기다리는 claude 프로세스 하나. 실행 준비에 1초 넘게 걸리므로 요청보다 먼저 켜 둔다.
 * 이전 추천이 대화에 쌓이지 않도록 추천 하나에만 쓰고 버린다. 추천 하나의 이름과 이유는 이어서 물어, 사전과 코드를 한 번만 보낸다.
 */
final class ClaudeSession implements AutoCloseable {

    /** 프로세스를 켤 때 정해지는 값. 이 값이 같아야 미리 켜 둔 프로세스를 쓸 수 있다. */
    record Spec(String executable, String model, String systemPrompt, String schema) {
    }

    /** 답을 받기 전에 프로세스가 끝났다. 새 프로세스로 다시 시도할 수 있다. */
    static final class ProcessEndedException extends ExecutionException {
        ProcessEndedException(String message) {
            super(message);
        }
    }

    private static final int TIMEOUT_MS = 120_000;
    /** 여러 파일을 고치는 일은 오래 걸린다. */
    private static final int EDIT_TIMEOUT_MS = 900_000;

    private final Process process;
    /** 끝나면 지울 폴더. */
    private final Path tempDir;
    private final int timeout;
    /** 앞선 질문까지 쓴 토큰. modelUsage는 대화 전체를 더한 값으로 온다. */
    private TokenUsage before = TokenUsage.NONE;

    private ClaudeSession(Process process, Path tempDir, int timeout) {
        this.process = process;
        this.tempDir = tempDir;
        this.timeout = timeout;
    }

    /** 이름 추천에 쓴다. 생각을 꺼도 모델이 스스로 생각할 때가 있어, 덜 생각하게 해야 이름이 빨리 나온다. */
    static ClaudeSession start(Spec spec) throws ExecutionException {
        return start(spec, TIMEOUT_MS, List.of("--tools", "", "--effort", "low"));
    }

    static ClaudeSession start(Spec spec, int timeout) throws ExecutionException {
        return start(spec, timeout, List.of("--tools", ""));
    }

    private static ClaudeSession start(Spec spec, int timeout, List<String> options) throws ExecutionException {
        // 프로젝트 밖의 빈 폴더에서 실행해 프로젝트 지침이나 파일이 섞이지 않게 한다. 이름 추천에는 긴 사고가 필요 없고, 응답 시간만 늘어난다
        return start(spec, null, timeout, options, Map.of("MAX_THINKING_TOKENS", "0"));
    }

    /** dir 안의 파일만 읽고 고칠 수 있게 켠다. 명령 실행과 웹 접근은 할 수 없다. */
    static ClaudeSession startEditing(Spec spec, Path dir) throws ExecutionException {
        return start(spec, dir, EDIT_TIMEOUT_MS, List.of("--tools", "Read,Edit,Grep,Glob", "--permission-mode", "acceptEdits"), Map.of());
    }

    /** dir이 null이면 빈 폴더에서 실행한다. */
    private static ClaudeSession start(Spec spec, @Nullable Path dir, int timeout, List<String> options, Map<String, String> environment)
            throws ExecutionException {
        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory("ubiquitous-language");
            // Windows의 claude.cmd는 줄바꿈이 든 인자를 받지 못하므로 파일로 넘긴다
            Path system = Files.writeString(tempDir.resolve("system.txt"), spec.systemPrompt);
            List<String> args = new ArrayList<>(List.of("-p", "--safe-mode", "--no-session-persistence",
                    "--input-format", "stream-json", "--output-format", "stream-json", "--verbose",
                    "--json-schema", spec.schema, "--system-prompt-file", system.toString()));
            args.addAll(options);
            if (!spec.model.isBlank()) args.addAll(List.of("--model", spec.model.strip()));
            Process process = Cli.command(spec.executable, args, dir == null ? tempDir : dir)
                    .withRedirectErrorStream(true).withEnvironment(environment).createProcess();
            return new ClaudeSession(process, tempDir, timeout);
        } catch (IOException | ExecutionException e) {
            if (tempDir != null) FileUtil.delete(tempDir.toFile());
            throw e instanceof ExecutionException known ? known : new ExecutionException(e.getMessage(), e);
        }
    }

    boolean isAlive() {
        return process.isAlive();
    }

    /** 스키마에 맞는 JSON을 돌려주고 프로세스를 끝낸다. 쓴 토큰은 실패하거나 취소했을 때도 meter에 적는다. */
    String ask(String prompt, UsageLog.Meter meter, ProgressIndicator indicator) throws ExecutionException {
        return ask(prompt, false, meter, indicator);
    }

    /** keep이면 답을 받은 뒤에도 프로세스를 남긴다. 이어서 묻지 않을 때는 {@link #close}로 끝내야 한다. */
    String ask(String prompt, boolean keep, UsageLog.Meter meter, ProgressIndicator indicator) throws ExecutionException {
        boolean open = false;
        Future<JsonObject> answer = AppExecutorUtil.getAppExecutorService().submit(() -> exchange(prompt));
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
        try {
            while (true) {
                if (indicator.isCanceled()) {
                    meter.add(Provider.CLAUDE, TokenUsage.UNKNOWN);
                    indicator.checkCanceled();
                }
                try {
                    JsonObject event = answer.get(50, TimeUnit.MILLISECONDS);
                    TokenUsage usage = usage(event);
                    // 로그인하지 않았을 때처럼 AI를 부르기 전에 실패했으면 세지 않는다
                    if (usage.unknown() == 0 || event.has("structured_output")) meter.add(Provider.CLAUDE, usage);
                    String text = result(event);
                    open = keep;
                    return text;
                } catch (TimeoutException e) {
                    if (System.nanoTime() > deadline) {
                        meter.add(Provider.CLAUDE, TokenUsage.UNKNOWN);
                        throw new ExecutionException(Texts.get("ai.timeout", "Claude Code"));
                    }
                }
            }
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof ExecutionException cause) throw cause;
            throw new ExecutionException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ExecutionException(e);
        } finally {
            // 취소나 시간 초과라면 여기서 프로세스를 끝내야 읽기 대기도 풀린다
            if (!open) close();
        }
    }

    private TokenUsage usage(JsonObject event) {
        TokenUsage total = TokenUsage.claude(event);
        if (total.unknown() > 0 || !(event.get("modelUsage") instanceof JsonObject models) || models.isEmpty()) return total;
        TokenUsage usage = total.minus(before);
        before = total;
        return usage;
    }

    private JsonObject exchange(String prompt) throws ExecutionException {
        StringBuilder other = new StringBuilder();
        try {
            JsonObject message = new JsonObject();
            message.addProperty("role", "user");
            message.addProperty("content", prompt);
            JsonObject request = new JsonObject();
            request.addProperty("type", "user");
            request.add("message", message);
            try {
                process.getOutputStream().write((request + "\n").getBytes(StandardCharsets.UTF_8));
                process.getOutputStream().flush();
            } catch (IOException ignored) {
                // 이미 끝난 프로세스다. 남긴 출력을 아래에서 읽어 원인을 알린다
            }
            BufferedReader reader = process.inputReader(StandardCharsets.UTF_8);
            for (String line; (line = reader.readLine()) != null; ) {
                JsonObject event = parse(line);
                if (event == null) other.append(line).append('\n');
                else if (event.has("type") && "result".equals(event.get("type").getAsString())) return event;
            }
        } catch (IOException e) {
            other.append(e.getMessage());
        }
        throw new ProcessEndedException(Texts.get("ai.ended", Cli.tail(other.toString())));
    }

    static JsonObject parse(String line) {
        try {
            JsonElement json = JsonParser.parseString(line);
            return json.isJsonObject() ? json.getAsJsonObject() : null;
        } catch (JsonParseException e) {
            return null;
        }
    }

    private static String result(JsonObject event) throws ExecutionException {
        JsonElement structured = event.get("structured_output");
        if (structured != null && structured.isJsonObject()) return structured.toString();
        JsonElement result = event.get("result");
        throw new ExecutionException("Claude Code: "
                + (result != null && result.isJsonPrimitive() ? result.getAsString() : Texts.get("ai.no.result")));
    }

    @Override
    public void close() {
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroy();
        FileUtil.delete(tempDir.toFile());
    }
}
