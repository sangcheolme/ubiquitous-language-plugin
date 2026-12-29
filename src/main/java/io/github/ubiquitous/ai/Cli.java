package io.github.ubiquitous.ai;

import io.github.ubiquitous.Texts;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.util.EnvironmentUtil;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Finds the CLI executable and runs it in the same environment as the terminal. */
final class Cli {

    /** Environment variables that, when set, the CLI may use instead of the signed-in account. */
    private static final Map<Provider, List<String>> API_KEYS =
            Map.of(Provider.CLAUDE, List.of("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN"),
            Provider.CODEX, List.of("CODEX_API_KEY", "OPENAI_API_KEY"));

    private Cli() {
    }

    static GeneralCommandLine command(String executable, List<String> args, Path workDir) {
        Map<String, String> environment = new HashMap<>(EnvironmentUtil.getEnvironmentMap());
        // When the CLI is a node script, let it find node in the same folder
        String own = new File(executable).getParent();
        if (own != null) prepend(environment, own, SystemInfo.isWindows);
        return new GeneralCommandLine(executable)
                .withParameters(args)
                .withWorkingDirectory(workDir)
                .withCharset(StandardCharsets.UTF_8)
                .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.NONE)
                .withEnvironment(environment);
    }

    /**
     * Windows ignores case in variable names, so PATH may be called Path. Adding a second one would lose the original
     * path.
     */
    static void prepend(Map<String, String> environment, String directory, boolean windows) {
        String name = !windows ? "PATH" : environment.keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("PATH");
        environment.merge(name, directory, (path, own) -> own + File.pathSeparator + path);
    }

    /**
     * The environment variable of an API key the CLI may use. Which credentials to use is up to the CLI, so the
     * variable is not removed, only shown to the user.
     */
    static @Nullable String apiKey(Provider provider, Map<String, String> environment) {
        return API_KEYS.get(provider).stream().filter(name -> !environment.getOrDefault(name, "").isBlank()).findFirst().orElse(null);
    }

    static String resolve(Provider provider, String configuredPath) throws ExecutionException {
        if (!configuredPath.isBlank()) {
            File file = new File(configuredPath.strip());
            if (file.canExecute()) return file.getPath();
            throw new ExecutionException(Texts.get("cli.path", provider, configuredPath));
        }
        for (String directory : directories(provider, EnvironmentUtil.getValue("PATH"), System.getProperty("user.home"), SystemInfo.isMac)) {
            for (String suffix : SystemInfo.isWindows ? List.of(".exe", ".cmd") : List.of("")) {
                File file = new File(directory, provider.executable() + suffix);
                if (file.isFile() && file.canExecute()) return file.getPath();
            }
        }
        throw new ExecutionException(Texts.get("cli.missing", provider, provider.executable()));
    }

    /**
     * Where to look for the executable. An IDE started from the Dock may not inherit the shell's PATH, so common install
     * locations are checked too. The Codex inside the ChatGPT app comes last, so one installed for the terminal is used
     * first.
     */
    static List<String> directories(Provider provider, @Nullable String path, String home, boolean mac) {
        List<String> directories = new ArrayList<>();
        if (path != null) directories.addAll(List.of(path.split(File.pathSeparator)));
        directories.addAll(List.of("/opt/homebrew/bin", "/usr/local/bin", home + "/.local/bin"));
        if (mac && provider == Provider.CODEX) {
            for (String root : List.of("", home)) directories.add(root + "/Applications/ChatGPT.app/Contents/Resources/codex-cli/bin");
        }
        return directories;
    }

    static String tail(String output) {
        String text = output.strip();
        return text.length() > 500 ? "…" + text.substring(text.length() - 500) : text;
    }
}
