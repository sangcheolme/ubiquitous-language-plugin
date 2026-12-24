package io.github.ubiquitous.glossary;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * 코딩 에이전트의 지침 파일에 용어 사전 도구를 쓰라는 문장을 넣는다.
 * 에이전트는 도구가 연결되어 있어도 지침이 없으면 거의 부르지 않는다.
 */
public final class AgentGuide {

    public static final String TEXT = """
            ## 용어 사전

            이 프로젝트의 클래스, 메서드, 필드 이름을 짓기 전에 `find_glossary_terms` 도구로 용어를 확인하고, \
            작성한 뒤 `check_names`로 검사한다.
            """;
    private static final String MARK = "find_glossary_terms";
    private static final String CLAUDE = "CLAUDE.md";
    private static final String AGENTS = "AGENTS.md";

    /** recommended는 처음부터 선택해 둘 파일인지를 뜻한다. */
    public record Target(String file, String agents, boolean exists, boolean added, boolean recommended) {
    }

    private AgentGuide() {
    }

    public static List<Target> targets(Project project) {
        String claude = read(project, CLAUDE), agents = read(project, AGENTS);
        boolean none = claude == null && agents == null;
        // CLAUDE.md가 AGENTS.md를 불러오면 AGENTS.md에만 넣어도 두 곳에 모두 적용된다
        boolean imported = claude != null && claude.contains("@" + AGENTS);
        boolean agentsAdded = agents != null && agents.contains(MARK);
        boolean claudeAdded = claude != null && claude.contains(MARK) || imported && agentsAdded;
        return List.of(
                new Target(CLAUDE, "Claude Code", claude != null, claudeAdded,
                        !claudeAdded && !imported && (none || claude != null)),
                new Target(AGENTS, "Codex 등", agents != null, agentsAdded,
                        !agentsAdded && (none || agents != null || imported)));
    }

    /** EDT에서 호출한다. 이미 지침이 있는 파일은 건너뛰고, 실제로 바꾼 파일을 돌려준다. */
    public static List<String> add(Project project, List<String> files) throws IOException {
        List<String> changed = new ArrayList<>();
        WriteCommandAction.writeCommandAction(project).withName("에이전트 지침 추가").run(() -> {
            VirtualFile root = ProjectUtil.guessProjectDir(project);
            if (root == null) throw new IOException("프로젝트 폴더를 찾을 수 없습니다.");
            for (String name : files) {
                VirtualFile file = root.findChild(name);
                if (file == null) file = root.createChildData(AgentGuide.class, name);
                Document document = FileDocumentManager.getInstance().getDocument(file);
                if (document == null) throw new IOException("파일을 열 수 없습니다: " + file.getPath());
                if (document.getText().contains(MARK)) continue;
                String before = document.getText().stripTrailing();
                document.setText(before.isEmpty() ? TEXT : before + "\n\n" + TEXT);
                FileDocumentManager.getInstance().saveDocument(document);
                changed.add(name);
            }
        });
        return changed;
    }

    private static @Nullable String read(Project project, String name) {
        return ReadAction.computeBlocking(() -> {
            VirtualFile root = ProjectUtil.guessProjectDir(project);
            VirtualFile file = root == null ? null : root.findChild(name);
            Document document = file == null ? null : FileDocumentManager.getInstance().getDocument(file);
            return document == null ? null : document.getText();
        });
    }
}
