package io.github.ubiquitous.replace;

import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryMarkdown;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.GlobalUndoableAction;
import com.intellij.openapi.command.undo.UndoManager;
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
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Copies only the files containing the old term to a temporary folder. The AI edits just this copy, so the project does
 * not change until the user applies the result.
 */
public final class ProjectCopy implements AutoCloseable {

    /** A file containing the term, and its content at that time. */
    public record Source(VirtualFile file, String text) {
    }

    /** A null {@code newName} keeps the file name. */
    public record Change(VirtualFile file, String path, String before, String after, @Nullable String newName) {
    }

    /**
     * {@code skipped} are places the AI left with a reason, {@code leftovers} those left without one, and {@code unsent}
     * files with the old term that the AI did not get.
     */
    public record Result(List<Change> changes, List<String> skipped, List<String> leftovers, List<String> unsent) {

        Result withUnsent(List<String> files) {
            return new Result(changes, skipped, leftovers, files);
        }
    }

    /** A line or file name the AI left on purpose. An empty {@code text} means the whole file. */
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

    /**
     * Call this in the background. Keys are paths relative to the project folder. Leaves out the glossary, binaries,
     * files ignored by version control and secret settings.
     */
    public static Map<String, Source> find(Project project, TermChange change) {
        return find(project, change, new ArrayList<>());
    }

    /** Adds the secret files containing the term to {@code secret}. They are not sent, but the user should know. */
    static Map<String, Source> find(Project project, TermChange change, List<String> secret) {
        Pattern pattern = change.pattern();
        Map<String, Source> found = new LinkedHashMap<>();
        BiPredicate<VirtualFile, String> uses = (file, text) ->
                pattern.matcher(text).find() || pattern.matcher(file.getNameWithoutExtension()).find();
        ProjectFiles.read(project, VirtualFile::isWritable, (file, text) -> {
            if (uses.test(file, text)) found.put(ProjectFiles.path(project, file), new Source(file, text));
        }, (file, text) -> {
            if (uses.test(file, text)) secret.add(ProjectFiles.path(project, file));
        });
        return found;
    }

    public static ProjectCopy create(Map<String, Source> sources) throws IOException {
        // The temporary folder on macOS is a symbolic link; the AI accepts files as inside the folder only when run at
        // the real path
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

    /**
     * Collects an answer of the AI. It can be asked several times. Ignores files that were not copied and strange file
     * names.
     */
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
                skipped.add(new Skip(path(skip), GlossaryMarkdown.oneLine(skip.get("text").getAsString()),
                        skip.get("reason").getAsString()));
            }
        } catch (RuntimeException e) {
            throw new IOException(Texts.get("copy.answer"), e);
        }
    }

    private String path(JsonObject object) {
        String file = FileUtil.toSystemIndependentName(object.get("file").getAsString());
        return StringUtil.trimStart(StringUtil.trimStart(file, FileUtil.toSystemIndependentName(dir.toString()) + "/"), "./");
    }

    /**
     * Places where the old term is left without a reason from the AI. If something was missed, the code may not
     * compile.
     */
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
                if (pattern.matcher(lines[i]).find() && !explained.contains(GlossaryMarkdown.oneLine(lines[i])))
                    left.add(path + ":" + (i + 1) + ": " + StringUtil.shortenTextWithEllipsis(lines[i].strip(), 160, 0));
            }
            if (!names.containsKey(path) && !explained.contains(name)
                    && pattern.matcher(entry.getValue().file.getNameWithoutExtension()).find()) {
                left.add(path + ": " + Texts.get("copy.file.name"));
            }
        }
        return left;
    }

    /** Compares the copy with the original. */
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
        return new Result(changes, kept, leftovers(pattern), List.of());
    }

    /**
     * Call this on the EDT. Applies everything as one undo step and returns the reasons for what could not be applied.
     * {@code undone} runs with true after the step is undone and with false after it is redone.
     */
    public static List<String> apply(Project project, List<Change> changes, Consumer<Boolean> undone) {
        List<String> failed = new ArrayList<>();
        WriteCommandAction.writeCommandAction(project).withName(Texts.get("replace.title")).withGlobalUndo().run(() -> {
            UndoManager.getInstance(project).undoableActionPerformed(new GlobalUndoableAction() {
                @Override
                public void undo() {
                    undone.accept(true);
                }

                @Override
                public void redo() {
                    undone.accept(false);
                }
            });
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
