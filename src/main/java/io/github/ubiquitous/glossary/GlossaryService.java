package io.github.ubiquitous.glossary;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.ubiquitous.settings.GlossarySettings;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.text.Normalizer;
import java.util.List;

/** 프로젝트의 용어 사전 파일을 찾고 읽고 쓴다. 마크다운 파일이 유일한 원본이다. */
@Service(Service.Level.PROJECT)
public final class GlossaryService {

    private static final String DEFAULT_FILE = "용어사전.md";
    private static final List<String> NAME_HINTS = List.of("용어사전", "용어집", "glossary", "ubiquitous");

    private static final Glossary EMPTY = new Glossary(List.of());

    private record Cached(VirtualFile file, long stamp, Glossary glossary) {
    }

    private final Project project;
    private volatile Cached cached;

    public GlossaryService(Project project) {
        this.project = project;
    }

    public static GlossaryService getInstance(Project project) {
        return project.getService(GlossaryService.class);
    }

    /** 설정한 경로가 있으면 그 파일만, 없으면 프로젝트 루트와 docs 폴더에서 이름으로 찾는다. */
    public @Nullable VirtualFile findFile() {
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        String configured = GlossarySettings.getInstance(project).path();
        if (!configured.isEmpty()) {
            if (FileUtil.isAbsolute(configured)) {
                return LocalFileSystem.getInstance().refreshAndFindFileByPath(configured);
            }
            return root == null ? null : root.findFileByRelativePath(configured);
        }
        if (root == null) return null;
        VirtualFile found = findIn(root);
        VirtualFile docs = root.findChild("docs");
        return found != null || docs == null ? found : findIn(docs);
    }

    public List<Term> terms() {
        return glossary().terms();
    }

    /** 사전이 바뀌지 않았으면 앞서 읽은 것을 그대로 돌려준다. */
    public Glossary glossary() {
        return ReadAction.computeBlocking(() -> {
            VirtualFile file = findFile();
            Document document = file == null ? null : FileDocumentManager.getInstance().getDocument(file);
            if (document == null) return EMPTY;
            Cached last = cached;
            if (last != null && last.file.equals(file) && last.stamp == document.getModificationStamp()) {
                return last.glossary;
            }
            Glossary glossary = new Glossary(GlossaryMarkdown.parse(document.getText()));
            cached = new Cached(file, document.getModificationStamp(), glossary);
            return glossary;
        });
    }

    /** EDT에서 호출한다. 자동 탐색으로 찾은 파일이 없으면 프로젝트 루트에 새로 만든다. */
    public void add(List<Term> terms) throws IOException {
        if (terms.isEmpty()) return;
        String configured = GlossarySettings.getInstance(project).path();
        if (findFile() == null && !configured.isEmpty()) {
            throw new IOException("설정한 용어 사전 파일을 찾을 수 없습니다: " + configured);
        }
        WriteCommandAction.writeCommandAction(project).withName("용어 사전에 추가").run(() -> {
            VirtualFile file = findFile();
            if (file == null) {
                VirtualFile root = ProjectUtil.guessProjectDir(project);
                if (root == null) throw new IOException("프로젝트 폴더를 찾을 수 없습니다.");
                file = root.createChildData(this, DEFAULT_FILE);
                file.setBinaryContent("# 용어 사전\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            Document document = FileDocumentManager.getInstance().getDocument(file);
            if (document == null) throw new IOException("용어 사전 파일을 열 수 없습니다: " + file.getPath());
            document.setText(GlossaryMarkdown.append(document.getText(), terms));
            FileDocumentManager.getInstance().saveDocument(document);
        });
    }

    private static @Nullable VirtualFile findIn(VirtualFile directory) {
        for (VirtualFile child : directory.getChildren()) {
            if (child.isDirectory() || !"md".equalsIgnoreCase(child.getExtension())) continue;
            // macOS에서는 한글 파일명이 자모로 분리되어 저장될 수 있다
            String name = Normalizer.normalize(child.getName(), Normalizer.Form.NFC).toLowerCase().replace(" ", "");
            if (NAME_HINTS.stream().anyMatch(name::contains)) return child;
        }
        return null;
    }
}
