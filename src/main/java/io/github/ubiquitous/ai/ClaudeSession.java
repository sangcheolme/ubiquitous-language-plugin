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
 * One claude process waiting for input. Starting takes over a second, so it is started before the request. It serves a
 * single suggestion and is then discarded, so that earlier suggestions do not pile up in the conversation. Names and
 * reasons of one suggestion are asked in sequence, sending the glossary and the code only once.
 */
final class ClaudeSession implements AutoCloseable {

    /** The values fixed when the process starts. A waiting process can be used only if they are equal. */
    record Spec(String executable, String model, String systemPrompt, String schema) {
    }

    /** The process ended before it answered. The request can be retried with a new process. */
    static final class ProcessEndedException extends ExecutionException {
        ProcessEndedException(String message) {
            super(message);
        }
    }

    private static final int TIMEOUT_MS = 120_000;
    /** Editing many files takes long. */
    private static final int EDIT_TIMEOUT_MS = 900_000;

    private final Process process;
    /** The folder to delete at the end. */
    private final Path tempDir;
    private final int timeout;
    /** Tokens used up to the previous question. {@code modelUsage} is the total of the whole conversation. */
    private TokenUsage before = TokenUsage.NONE;

    private ClaudeSession(Process process, Path tempDir, int timeout) {
        this.process = process;
        this.tempDir = tempDir;
        this.timeout = timeout;
    }

    /**
     * Used for suggesting names. The model sometimes thinks even with thinking turned off, so a low effort is needed to
     * get names quickly.
     */
    static ClaudeSession start(Spec spec) throws ExecutionException {
        return start(spec, TIMEOUT_MS, List.of("--tools", "", "--effort", "low"));
    }

    static ClaudeSession start(Spec spec, int timeout) throws ExecutionException {
        return start(spec, timeout, List.of("--tools", ""));
    }

    private static ClaudeSession start(Spec spec, int timeout, List<String> options) throws ExecutionException {
        // Runs in an empty folder outside the project so that project instructions and files do not leak in. Names need
        // no long thinking, which only adds response time
        return start(spec, null, timeout, options, Map.of("MAX_THINKING_TOKENS", "0"));
    }

    /**
     * Starts a process that can read and edit only the files in {@code dir}. It cannot run commands or access the web.
     */
    static ClaudeSession startEditing(Spec spec, Path dir) throws ExecutionException {
        return start(spec, dir, EDIT_TIMEOUT_MS, List.of("--tools", "Read,Edit,Grep,Glob", "--permission-mode", "acceptEdits"), Map.of());
    }

    /** Runs in an empty folder when {@code dir} is null. */
    private static ClaudeSession start(Spec spec, @Nullable Path dir, int timeout, List<String> options, Map<String, String> environment)
            throws ExecutionException {
        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory("ubiquitous-language");
            // claude.cmd on Windows cannot take arguments with line breaks, so pass a file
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

    /**
     * Returns JSON matching the schema and ends the process. The tokens used are recorded in {@code meter} even on
     * failure or cancellation.
     */
    String ask(String prompt, UsageLog.Meter meter, ProgressIndicator indicator) throws ExecutionException {
        return ask(prompt, false, meter, indicator);
    }

    /**
     * With {@code keep}, the process stays alive after the answer. End it with {@link #close} if there is no follow-up
     * question.
     */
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
                    // A failure before the AI was called, such as not being signed in, is not counted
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
            // On cancellation or timeout, ending the process here also releases the blocked read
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
                // The process has already ended. Its remaining output is read below to report the cause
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
        String output = Cli.tail(other.toString());
        throw new ProcessEndedException(output.contains("unknown option") ? Texts.get("ai.old", output) : Texts.get("ai.ended", output));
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
