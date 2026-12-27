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

/** AI에 보낼 수 있는 프로젝트 파일을 읽는다. 사전, 바이너리, VCS가 무시하는 파일, 비밀 설정은 제외한다. */
public final class ProjectFiles {

    private static final int MAX_FILE_LENGTH = 1_000_000;

    private static final Set<String> CODE = Set.of("java", "kt", "kts", "scala", "groovy", "ts", "tsx", "js", "jsx", "vue", "svelte",
            "py", "go", "rb", "php", "cs", "swift", "rs", "dart", "sql");

    private static final Pattern SECRET = Pattern.compile("(?i)\\.env.*|\\.(?:npmrc|pypirc|netrc|pgpass|htpasswd|git-credentials)|credentials"
            + "|id_(?:rsa|dsa|ecdsa|ed25519)|.*\\.(?:pem|key|p8|p12|pfx|jks|keystore|tfvars|tfstate)|service[._-]?account.*\\.json"
            + "|(?:.*[._-])?(?:credentials?|secrets?)(?:[._-].*)?\\.(?:json|ya?ml|properties|toml|ini|conf|cfg|xml|txt)");

    private ProjectFiles() {
    }

    /** 테스트와 생성된 코드를 뺀 소스 파일을 읽는다. 테스트의 이름은 업무 용어가 아니라 상황을 설명하는 경우가 많다. */
    public static void readCode(Project project, BiConsumer<VirtualFile, String> reader) {
        ProjectFileIndex index = ProjectFileIndex.getInstance(project);
        read(project, file -> file.getExtension() != null && CODE.contains(file.getExtension().toLowerCase(Locale.ROOT))
                && !index.isInTestSourceContent(file) && !index.isInGeneratedSources(file), reader);
    }

    /** 백그라운드에서 호출한다. wanted와 reader는 읽기 잠금 안에서 부른다. */
    public static void read(Project project, Predicate<VirtualFile> wanted, BiConsumer<VirtualFile, String> reader) {
        // git pull처럼 IDE 밖에서 생긴 파일을 모르면 일부를 빠뜨린다
        VfsUtil.markDirtyAndRefresh(false, true, false, ProjectRootManager.getInstance(project).getContentRoots());
        // 파일이 많으면 오래 걸린다. 사용자가 입력하면 멈췄다가 처음부터 다시 모아 IDE가 멈칫하지 않게 한다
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

    /** 비밀번호나 키가 들어 있을 만한 파일. SecretService.java 같은 코드는 아니다. */
    public static boolean isSecret(String name) {
        return SECRET.matcher(name).matches();
    }

    /** 프로젝트 폴더 기준 경로. */
    public static String path(Project project, VirtualFile file) {
        VirtualFile root = ProjectUtil.guessProjectDir(project);
        String path = root == null ? null : VfsUtilCore.getRelativePath(file, root);
        if (path != null) return path;
        // 프로젝트 폴더 밖에 있는 모듈의 파일
        VirtualFile content = ProjectFileIndex.getInstance(project).getContentRootForFile(file);
        String inner = content == null ? null : VfsUtilCore.getRelativePath(file, content);
        return "external/" + (content == null ? "" : Integer.toHexString(content.getPath().hashCode()) + "/")
                + (inner == null ? file.getName() : inner);
    }
}
