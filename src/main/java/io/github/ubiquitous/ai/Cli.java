package io.github.ubiquitous.ai;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.util.EnvironmentUtil;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** CLI 실행 파일을 찾고, 로그인한 계정으로 실행되도록 환경을 맞춘다. */
final class Cli {

    /** 값이 있으면 CLI가 로그인 계정 대신 API 과금을 사용할 수 있어 제거한다. */
    private static final List<String> API_KEYS =
            List.of("ANTHROPIC_API_KEY", "ANTHROPIC_AUTH_TOKEN", "CODEX_API_KEY", "OPENAI_API_KEY");

    private Cli() {
    }

    static GeneralCommandLine command(String executable, List<String> args, Path workDir) {
        Map<String, String> environment = new HashMap<>(EnvironmentUtil.getEnvironmentMap());
        API_KEYS.forEach(environment::remove);
        // CLI가 node 스크립트일 때 같은 폴더의 node를 찾을 수 있게 한다
        environment.merge("PATH", new File(executable).getParent(), (path, own) -> own + File.pathSeparator + path);
        return new GeneralCommandLine(executable)
                .withParameters(args)
                .withWorkingDirectory(workDir)
                .withCharset(StandardCharsets.UTF_8)
                .withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.NONE)
                .withEnvironment(environment);
    }

    static String resolve(Provider provider, String configuredPath) throws ExecutionException {
        if (!configuredPath.isBlank()) {
            File file = new File(configuredPath.strip());
            if (file.canExecute()) return file.getPath();
            throw new ExecutionException(provider + " 실행 파일을 찾을 수 없습니다: " + configuredPath);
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
        throw new ExecutionException(provider + " CLI가 설치되어 있지 않습니다. 터미널에서 '" + provider.executable()
                + "'를 설치하고 로그인하거나, 설정에서 실행 파일 경로를 지정하세요.");
    }

    static String tail(String output) {
        String text = output.strip();
        return text.length() > 500 ? "…" + text.substring(text.length() - 500) : text;
    }
}
