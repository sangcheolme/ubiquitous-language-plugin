package io.github.ubiquitous.replace;

import io.github.ubiquitous.Texts;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.impl.LoadTextUtil;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.FileStatusManager;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.ubiquitous.glossary.GlossaryService;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 이전 용어가 나오는 파일만 임시 폴더에 복사한다. AI는 이 사본만 고치므로, 사용자가 적용하기 전에는 프로젝트가 바뀌지 않는다.
 */
public final class ProjectCopy implements AutoCloseable {

    private static final int MAX_FILE_LENGTH = 1_000_000;

    /** 용어가 나오는 파일과 그때의 내용. */
    public record Source(VirtualFile file, String text) {
    }

    /** newName이 null이면 파일 이름은 그대로다. */
    public record Change(VirtualFile file, String path, String before, String after, @Nullable String newName) {
    }

    /** skipped는 AI가 이유를 밝히고 둔 곳, leftovers는 설명 없이 남은 곳이다. */
    public record Result(List<Change> changes, List<String> skipped, List<String> leftovers) {
    }

    private final Path dir;
    private final Map<String, Source> sources;
    private final Map<String, String> names = new LinkedHashMap<>();
    private final Map<String, String> skipped = new LinkedHashMap<>();

    private ProjectCopy(Path dir, Map<String, Source> sources) {
        this.dir = dir;
        this.sources = sources;
    }

    /** 백그라운드에서 호출한다. 키는 프로젝트 폴더 기준 경로다. 사전, 바이너리, VCS가 무시하는 파일, 비밀 설정은 제외한다. */
    public static Map<String, Source> find(Project project, TermChange change) {
        // git pull처럼 IDE 밖에서 생긴 파일을 모르면 일부만 바뀌어 코드가 깨진다
        VfsUtil.markDirtyAndRefresh(false, true, false, ProjectRootManager.getInstance(project).getContentRoots());
        Pattern pattern = change.pattern();
        List<VirtualFile> files = new ArrayList<>();
        ReadAction.runBlocking(() -> ProjectFileIndex.getInstance(project).iterateContent(file -> {
            if (!file.isDirectory()) files.add(file);
            return true;
        }));
        VirtualFile glossary = ReadAction.computeBlocking(() -> GlossaryService.getInstance(project).findFile());
        Map<String, Source> found = new LinkedHashMap<>();
        for (VirtualFile file : files) {
            ProgressManager.checkCanceled();
            ReadAction.runBlocking(() -> {
                if (!file.isValid() || file.equals(glossary) || !file.isWritable() || file.getLength() > MAX_FILE_LENGTH
                        || file.getFileType().isBinary() || isSecret(file.getName())
                        || FileStatusManager.getInstance(project).getStatus(file) == FileStatus.IGNORED) return;
                Document document = FileDocumentManager.getInstance().getCachedDocument(file);
                String text = document != null ? document.getText() : LoadTextUtil.loadText(file).toString();
                if (pattern.matcher(text).find() || pattern.matcher(file.getNameWithoutExtension()).find()) {
                    found.put(path(project, file), new Source(file, text));
                }
            });
        }
        return found;
    }

    private static boolean isSecret(String name) {
        return name.startsWith(".env") || name.matches("(?i).*\\.(pem|key|p12|jks|keystore)");
    }

    private static String path(Project project, VirtualFile file) {
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        String path = root == null ? null : VfsUtilCore.getRelativePath(file, root);
        if (path != null) return path;
        // 프로젝트 폴더 밖에 있는 모듈의 파일
        VirtualFile content = ProjectFileIndex.getInstance(project).getContentRootForFile(file);
        String inner = content == null ? null : VfsUtilCore.getRelativePath(file, content);
        return "external/" + (content == null ? "" : Integer.toHexString(content.getPath().hashCode()) + "/")
                + (inner == null ? file.getName() : inner);
    }

    public static ProjectCopy create(Map<String, Source> sources) throws IOException {
        // macOS의 임시 폴더는 심볼릭 링크라서, 실제 경로로 실행해야 AI가 폴더 안의 파일로 인정한다
        ProjectCopy copy = new ProjectCopy(Files.createTempDirectory("ubiquitous-language").toRealPath(), sources);
        try {
            for (Map.Entry<String, Source> source : sources.entrySet()) {
                Path target = copy.dir.resolve(source.getKey());
                Files.createDirectories(target.getParent());
                Files.writeString(target, source.getValue().text);
            }
            return copy;
        } catch (IOException e) {
            copy.close();
            throw e;
        }
    }

    public Path dir() {
        return dir;
    }

    /** AI의 답을 쌓는다. 여러 번 시킬 수 있다. 복사하지 않은 파일이나 이상한 파일명은 무시한다. */
    public void answer(String json) throws IOException {
        try {
            JsonObject answer = JsonParser.parseString(json).getAsJsonObject();
            for (JsonElement element : answer.getAsJsonArray("renames")) {
                JsonObject rename = element.getAsJsonObject();
                String file = path(rename), name = rename.get("name").getAsString();
                if (sources.containsKey(file) && name.matches("[^/\\\\:*?\"<>|]+") && !name.startsWith(".")) names.put(file, name);
            }
            for (JsonElement element : answer.getAsJsonArray("skipped")) {
                JsonObject skip = element.getAsJsonObject();
                skipped.put(path(skip), skip.get("reason").getAsString());
            }
        } catch (RuntimeException e) {
            throw new IOException(Texts.get("copy.answer"), e);
        }
    }

    private String path(JsonObject object) {
        String file = object.get("file").getAsString();
        return StringUtil.trimStart(StringUtil.trimStart(file, dir + "/"), "./");
    }

    /** AI가 이유를 밝히지 않았는데 이전 용어가 남은 곳. 빠뜨린 곳이 있으면 코드가 컴파일되지 않을 수 있다. */
    public List<String> leftovers(Pattern pattern) throws IOException {
        List<String> left = new ArrayList<>();
        for (Map.Entry<String, Source> entry : sources.entrySet()) {
            String path = entry.getKey();
            Path edited = dir.resolve(path);
            if (skipped.containsKey(path) || !Files.isRegularFile(edited)) continue;
            String[] lines = Files.readString(edited).split("\n");
            for (int i = 0; i < lines.length; i++) {
                if (pattern.matcher(lines[i]).find()) left.add(path + ":" + (i + 1) + ": " + StringUtil.shortenTextWithEllipsis(lines[i].strip(), 160, 0));
            }
            if (!names.containsKey(path) && pattern.matcher(entry.getValue().file.getNameWithoutExtension()).find()) {
                left.add(path + ": " + Texts.get("copy.file.name"));
            }
        }
        return left;
    }

    /** 사본을 원본과 비교한다. */
    public Result result(Pattern pattern) throws IOException {
        List<String> kept = new ArrayList<>();
        skipped.forEach((file, reason) -> kept.add(file + ": " + reason));
        List<Change> changes = new ArrayList<>();
        for (Map.Entry<String, Source> entry : sources.entrySet()) {
            Source source = entry.getValue();
            Path edited = dir.resolve(entry.getKey());
            if (!Files.isRegularFile(edited)) {
                kept.add(entry.getKey() + ": " + Texts.get("copy.deleted"));
                continue;
            }
            String after = StringUtil.convertLineSeparators(Files.readString(edited));
            String name = names.get(entry.getKey());
            if (source.file.getName().equals(name)) name = null;
            if (name != null || !after.equals(source.text)) {
                changes.add(new Change(source.file, entry.getKey(), source.text, after, name));
            }
        }
        return new Result(changes, kept, leftovers(pattern));
    }

    /** EDT에서 호출한다. 한 번의 실행 취소로 되돌릴 수 있게 묶어서 적용하고, 적용하지 못한 이유를 돌려준다. */
    public static List<String> apply(Project project, List<Change> changes) {
        List<String> failed = new ArrayList<>();
        WriteCommandAction.writeCommandAction(project).withName(Texts.get("replace.title")).withGlobalUndo().run(() -> {
            for (Change change : changes) {
                VirtualFile file = change.file;
                Document document = file.isValid() && file.isWritable()
                        ? FileDocumentManager.getInstance().getDocument(file) : null;
                if (document == null || !document.getText().equals(change.before)) {
                    failed.add(change.path + ": " + Texts.get("copy.changed"));
                    continue;
                }
                document.setText(change.after);
                FileDocumentManager.getInstance().saveDocument(document);
                if (change.newName == null) continue;
                try {
                    VirtualFile existing = file.getParent().findChild(change.newName);
                    if (existing != null && !existing.equals(file)) throw new IOException(Texts.get("copy.exists"));
                    file.rename(ProjectCopy.class, change.newName);
                } catch (IOException e) {
                    failed.add(change.path + ": " + Texts.get("copy.rename", e.getMessage()));
                }
            }
        });
        return failed;
    }

    @Override
    public void close() {
        FileUtil.delete(dir.toFile());
    }
}
