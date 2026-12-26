package io.github.ubiquitous.replace;

import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 이전 용어가 나오는 파일만 임시 폴더에 복사한다. AI는 이 사본만 고치므로, 사용자가 적용하기 전에는 프로젝트가 바뀌지 않는다.
 */
public final class ProjectCopy implements AutoCloseable {

    /** 용어가 나오는 파일과 그때의 내용. */
    public record Source(VirtualFile file, String text) {
    }

    /** newName이 null이면 파일 이름은 그대로다. */
    public record Change(VirtualFile file, String path, String before, String after, @Nullable String newName) {
    }

    /** skipped는 AI가 이유를 밝히고 둔 곳, leftovers는 설명 없이 남은 곳이다. */
    public record Result(List<Change> changes, List<String> skipped, List<String> leftovers) {
    }

    /** AI가 일부러 남긴 줄이나 파일 이름. text가 비어 있으면 파일 전체다. */
    private record Skip(String file, String text, String reason) {
    }

    private final Path dir;
    private final Map<String, Source> sources;
    private final Map<String, String> names = new LinkedHashMap<>();
    private final Set<Skip> skipped = new LinkedHashSet<>();

    private ProjectCopy(Path dir, Map<String, Source> sources) {
        this.dir = dir;
        this.sources = sources;
    }

    /** 백그라운드에서 호출한다. 키는 프로젝트 폴더 기준 경로다. 사전, 바이너리, VCS가 무시하는 파일, 비밀 설정은 제외한다. */
    public static Map<String, Source> find(Project project, TermChange change) {
        Pattern pattern = change.pattern();
        Map<String, Source> found = new LinkedHashMap<>();
        ProjectFiles.read(project, VirtualFile::isWritable, (file, text) -> {
            if (pattern.matcher(text).find() || pattern.matcher(file.getNameWithoutExtension()).find()) {
                found.put(ProjectFiles.path(project, file), new Source(file, text));
            }
        });
        return found;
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
                skipped.add(new Skip(path(skip), GlossaryMarkdown.oneLine(skip.get("text").getAsString()), skip.get("reason").getAsString()));
            }
        } catch (RuntimeException e) {
            throw new IOException(Texts.get("copy.answer"), e);
        }
    }

    private String path(JsonObject object) {
        String file = FileUtil.toSystemIndependentName(object.get("file").getAsString());
        return StringUtil.trimStart(StringUtil.trimStart(file, FileUtil.toSystemIndependentName(dir.toString()) + "/"), "./");
    }

    /** AI가 이유를 밝히지 않았는데 이전 용어가 남은 곳. 빠뜨린 곳이 있으면 코드가 컴파일되지 않을 수 있다. */
    public List<String> leftovers(Pattern pattern) throws IOException {
        List<String> left = new ArrayList<>();
        for (Map.Entry<String, Source> entry : sources.entrySet()) {
            String path = entry.getKey(), name = entry.getValue().file.getName();
            Path edited = dir.resolve(path);
            if (!Files.isRegularFile(edited)) continue;
            String text = StringUtil.convertLineSeparators(Files.readString(edited));
            Set<String> explained = skipped.stream().filter(skip -> skip.file.equals(path)).map(Skip::text).collect(Collectors.toSet());
            if (explained.contains("") && text.equals(entry.getValue().text)) continue;
            String[] lines = text.split("\n");
            for (int i = 0; i < lines.length; i++) {
                if (pattern.matcher(lines[i]).find() && !explained.contains(GlossaryMarkdown.oneLine(lines[i]))) left.add(path + ":" + (i + 1) + ": " + StringUtil.shortenTextWithEllipsis(lines[i].strip(), 160, 0));
            }
            if (!names.containsKey(path) && !explained.contains(name) && pattern.matcher(entry.getValue().file.getNameWithoutExtension()).find()) {
                left.add(path + ": " + Texts.get("copy.file.name"));
            }
        }
        return left;
    }

    /** 사본을 원본과 비교한다. */
    public Result result(Pattern pattern) throws IOException {
        List<String> kept = new ArrayList<>(skipped.stream().map(skip -> skip.file + ": " + skip.reason).distinct().toList());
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
