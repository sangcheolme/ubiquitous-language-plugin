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

/** CLI 실행 파일을 찾고, 터미널에서와 같은 환경으로 실행한다. */
final class Cli {

    /** 값이 있으면 CLI가 로그인한 계정 대신 쓸 수 있는 환경 변수. */
    private static final Map<Provider, List<String>> API_KEYS = Map.of(Provider.CLAUDE, List.of("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN"),
            Provider.CODEX, List.of("CODEX_API_KEY", "OPENAI_API_KEY"));

    private Cli() {
    }

    static GeneralCommandLine command(String executable, List<String> args, Path workDir) {
        Map<String, String> environment = new HashMap<>(EnvironmentUtil.getEnvironmentMap());
        // CLI가 node 스크립트일 때 같은 폴더의 node를 찾을 수 있게 한다
        String own = new File(executable).getParent();
        if (own != null) prepend(environment, own, SystemInfo.isWindows);
        return new GeneralCommandLine(executable)
                .withParameters(args)
                .withWorkingDirectory(workDir)
                .withCharset(StandardCharsets.UTF_8)
                .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.NONE)
                .withEnvironment(environment);
    }

    /** Windows는 환경 변수의 대소문자를 가리지 않아 PATH의 이름이 Path일 수 있다. 하나 더 만들면 원래 경로를 잃는다. */
    static void prepend(Map<String, String> environment, String directory, boolean windows) {
        String name = !windows ? "PATH" : environment.keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("PATH");
        environment.merge(name, directory, (path, own) -> own + File.pathSeparator + path);
    }

    /** CLI가 쓸 수 있는 API 키의 환경 변수 이름. 어떤 인증을 쓸지는 CLI가 정하므로 지우지 않고 화면에서 알리기만 한다. */
    static @Nullable String apiKey(Provider provider, Map<String, String> environment) {
        return API_KEYS.get(provider).stream().filter(name -> !environment.getOrDefault(name, "").isBlank()).findFirst().orElse(null);
    }

    static String resolve(Provider provider, String configuredPath) throws ExecutionException {
        if (!configuredPath.isBlank()) {
            File file = new File(configuredPath.strip());
            if (file.canExecute()) return file.getPath();
            throw new ExecutionException(Texts.get("cli.path", provider, configuredPath));
        }
        // Dock에서 실행한 IDE는 셸의 PATH를 물려받지 못할 수 있어 흔한 설치 위치도 확인한다
        List<String> directories = new ArrayList<>();
        String path = EnvironmentUtil.getValue("PATH");
        if (path != null) directories.addAll(List.of(path.split(File.pathSeparator)));
        directories.addAll(List.of("/opt/homebrew/bin", "/usr/local/bin", System.getProperty("user.home") + "/.local/bin"));
        for (String directory : directories) {
            for (String suffix : SystemInfo.isWindows ? List.of(".exe", ".cmd") : List.of("")) {
                File file = new File(directory, provider.executable() + suffix);
                if (file.isFile() && file.canExecute()) return file.getPath();
            }
        }
        throw new ExecutionException(Texts.get("cli.missing", provider, provider.executable()));
    }

    static String tail(String output) {
        String text = output.strip();
        return text.length() > 500 ? "…" + text.substring(text.length() - 500) : text;
    }
}
