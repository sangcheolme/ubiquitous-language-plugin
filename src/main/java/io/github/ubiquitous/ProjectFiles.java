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

    /** A language missing here makes its terms look unused, so it is better to list too many. */
    private static final Set<String> CODE = Set.of(("""
            java kt kts scala sc groovy clj cljs cljc
            js jsx mjs cjs ts tsx mts cts vue svelte astro coffee
            c h cc cpp cxx c++ hh hpp hxx h++ inl ino m mm cu
            cs fs fsx vb razor cshtml
            py pyi rb php go rs swift dart lua ex exs erl hrl
            hs elm ml mli r jl pl pm nim zig cr d gd sol
            pas dpr f90 f95 f03 cob cbl abap cls trigger
            sh bash zsh ps1 psm1 sql graphql gql proto prisma
            """).strip().split("\\s+"));

    private static final Pattern SECRET =
            Pattern.compile("(?i)\\.env.*|.+\\.env(?:\\.(?:local|dev|development|prod|production|stage|staging|test|example|sample))?"
            + "|\\.dev\\.vars.*|\\.(?:npmrc|pypirc|netrc|pgpass|htpasswd|git-credentials|dockercfg|s3cfg|boto|vault-token)|credentials"
            + "|id_(?:rsa|dsa|ecdsa|ed25519)|.*\\.(?:pem|key|p8|p12|pfx|ppk|jks|keystore|kdbx|ovpn)"
            + "|.*\\.(?:tfvars|tfstate)(?:\\.json|\\.backup)?|service[._-]?account.*\\.json"
            + "|(?:.*[._-])?kubeconfig(?:[._-].*)?|local\\.(?:properties|settings\\.json)|google-services\\.json|googleservice-info\\.plist"
            + "|(?:.*[._-])?(?:auth|oauth2?)(?:[._-].*)?\\.(?:json|properties|toml|ini|conf|cfg|txt)"
            + "|(?:.*[._-])?(?:credentials?|secrets?)(?:[._-].*)?\\.(?:json|ya?ml|properties|toml|ini|conf|cfg|xml|txt)");

    /** Folders where command line tools keep keys and logins. */
    private static final Set<String> SECRET_FOLDERS = Set.of(".ssh", ".aws", ".kube", ".gnupg", ".docker", ".azure", ".gcloud");

    private static final Pattern PRIVATE_KEY = Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY");
    private static final String SECRET_NAME =
            "(?:passw(?:or)?d|pwd|passphrase|token|credentials?|(?:api|access|private|secret|signing|encryption)[._-]?key|secret)";
    /**
     * A password or key written as a plain value in a settings file. Placeholders such as ${DB_PASSWORD}, sentences and
     * labels such as password=Password are not one.
     */
    private static final Pattern SECRET_VALUE = Pattern.compile("(?im)^[\\s\\-]*(?:export\\s+)?[\"']?[\\w.-]*" + SECRET_NAME
            + "[\"']?[ \\t]*[:=][ \\t]*[\"']?(?![$#%*{\\[<]|ENC\\(|(?:null|none|true|false|passwords?|secret|token)\\b)"
            + "[^\\s\"']{4,}[\"']?[ \\t]*,?[ \\t]*(?:#.*)?$"
            + "|<([\\w.-]*" + SECRET_NAME + ")>\\s*(?![$#%*{])[^<\\s]{4,}\\s*</"
            + "|\\w://[^\\s/:@\"'$]+:(?![$#%*{])[^\\s/@\"']+@");

    private ProjectFiles() {
    }

    private static boolean isCode(String name) {
        return CODE.contains(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
    }

    /** A file such as application.yml, which is not code and can hold settings. */
    public static boolean isSettings(String name) {
        return !isCode(name) && !name.toLowerCase(Locale.ROOT).matches(".*\\.(?:md|markdown|adoc|rst|html?|css|scss|sass|less|svg|csv)");
    }

    /** Whether the content looks like it holds a password or a key. It can be wrong, so let the user decide. */
    public static boolean mayHoldSecret(String name, String text) {
        return PRIVATE_KEY.matcher(text).find() || isSettings(name) && SECRET_VALUE.matcher(text).find();
    }

    /**
     * Reads source files other than tests and generated code. Names in tests usually describe a situation, not a
     * business term.
     */
    public static void readCode(Project project, BiConsumer<VirtualFile, String> reader) {
        ProjectFileIndex index = ProjectFileIndex.getInstance(project);
        read(project, file -> file.getExtension() != null && isCode(file.getName())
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
                        || file.getFileType().isBinary() || isSecret(file.getName()) || inSecretFolder(file) || !wanted.test(file)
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

    private static boolean inSecretFolder(VirtualFile file) {
        VirtualFile parent = file.getParent();
        return parent != null && SECRET_FOLDERS.contains(parent.getName().toLowerCase(Locale.ROOT));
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
