package io.github.ubiquitous;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.impl.LoadTextUtil;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.FileStatusManager;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import io.github.ubiquitous.glossary.GlossaryService;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Reads the project files that may be sent to the AI. Leaves out the glossary, binaries, files ignored by version
 * control and secret settings.
 */
public final class ProjectFiles {

    private static final int MAX_FILE_LENGTH = 1_000_000;

    private static final Set<String> CODE = Set.of("java", "kt", "kts", "scala", "groovy", "ts", "tsx", "js", "jsx", "vue", "svelte",
            "py", "go", "rb", "php", "cs", "swift", "rs", "dart", "sql");

    private static final Pattern SECRET =
            Pattern.compile("(?i)\\.env.*|\\.(?:npmrc|pypirc|netrc|pgpass|htpasswd|git-credentials)|credentials"
            + "|id_(?:rsa|dsa|ecdsa|ed25519)|.*\\.(?:pem|key|p8|p12|pfx|jks|keystore|tfvars|tfstate)|service[._-]?account.*\\.json"
            + "|(?:.*[._-])?(?:credentials?|secrets?)(?:[._-].*)?\\.(?:json|ya?ml|properties|toml|ini|conf|cfg|xml|txt)");

    private ProjectFiles() {
    }

    /**
     * Reads source files other than tests and generated code. Names in tests usually describe a situation, not a
     * business term.
     */
    public static void readCode(Project project, BiConsumer<VirtualFile, String> reader) {
        ProjectFileIndex index = ProjectFileIndex.getInstance(project);
        read(project, file -> file.getExtension() != null && CODE.contains(file.getExtension().toLowerCase(Locale.ROOT))
                && !index.isInTestSourceContent(file) && !index.isInGeneratedSources(file), reader);
    }

    /** Call this in the background. {@code wanted} and {@code reader} are called inside a read action. */
    public static void read(Project project, Predicate<VirtualFile> wanted, BiConsumer<VirtualFile, String> reader) {
        // Files created outside the IDE, for example by git pull, would be missed otherwise
        VfsUtil.markDirtyAndRefresh(false, true, false, ProjectRootManager.getInstance(project).getContentRoots());
        // This is slow in a large project. When the user types, it stops and collects again from the start so that the
        // IDE does not freeze
        List<VirtualFile> files = ReadAction.nonBlocking(() -> {
            List<VirtualFile> found = new ArrayList<>();
            ProjectFileIndex.getInstance(project).iterateContent(file -> {
                ProgressManager.checkCanceled();
                if (!file.isDirectory()) found.add(file);
                return true;
            });
            return found;
        }).expireWith(project).executeSynchronously();
        VirtualFile glossary = ReadAction.computeBlocking(() -> GlossaryService.getInstance(project).findFile());
        for (VirtualFile file : files) {
            ProgressManager.checkCanceled();
            ReadAction.runBlocking(() -> {
                if (!file.isValid() || file.equals(glossary) || file.getLength() > MAX_FILE_LENGTH
                        || file.getFileType().isBinary() || isSecret(file.getName()) || !wanted.test(file)
                        || FileStatusManager.getInstance(project).getStatus(file) == FileStatus.IGNORED) return;
                Document document = FileDocumentManager.getInstance().getCachedDocument(file);
                reader.accept(file, document != null ? document.getText() : LoadTextUtil.loadText(file).toString());
            });
        }
    }

    /** A file that may hold passwords or keys. Code such as SecretService.java is not one. */
    public static boolean isSecret(String name) {
        return SECRET.matcher(name).matches();
    }

    /** The path relative to the project folder. */
    public static String path(Project project, VirtualFile file) {
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        String path = root == null ? null : VfsUtilCore.getRelativePath(file, root);
        if (path != null) return path;
        // A file of a module outside the project folder
        VirtualFile content = ProjectFileIndex.getInstance(project).getContentRootForFile(file);
        String inner = content == null ? null : VfsUtilCore.getRelativePath(file, content);
        return "external/" + (content == null ? "" : Integer.toHexString(content.getPath().hashCode()) + "/")
                + (inner == null ? file.getName() : inner);
    }
}
