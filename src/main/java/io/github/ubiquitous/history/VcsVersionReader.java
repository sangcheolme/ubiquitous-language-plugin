package io.github.ubiquitous.history;

import com.intellij.dvcs.repo.Repository;
import com.intellij.dvcs.repo.VcsRepositoryManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.AbstractVcs;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.history.VcsFileRevision;
import com.intellij.openapi.vcs.history.VcsHistoryProvider;
import com.intellij.openapi.vcs.history.VcsHistorySession;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.vcs.log.Hash;
import com.intellij.vcs.log.VcsLogDiffHandler;
import com.intellij.vcs.log.VcsLogProvider;
import com.intellij.vcs.log.impl.HashImpl;
import com.intellij.vcs.log.impl.VcsProjectLog;
import com.intellij.vcsUtil.VcsUtil;
import io.github.ubiquitous.Texts;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** IDE의 파일 이력 기능으로 읽으므로 Git이 아닌 버전 관리에서도 쓸 수 있다. vcs.xml에서 등록한다. */
final class VcsVersionReader implements VersionReader {

    private final Project project;
    /** 커밋의 내용은 바뀌지 않으므로 다시 읽지 않는다. 메모리가 모자라면 비워진다. */
    private final Map<String, String> contents = Collections.synchronizedMap(ContainerUtil.createSoftValueMap());

    VcsVersionReader(Project project) {
        this.project = project;
    }

    @Override
    public List<TermHistory.Version> read(VirtualFile file, int limit, ProgressIndicator indicator) throws IOException {
        AbstractVcs vcs = ProjectLevelVcsManager.getInstance(project).getVcsFor(file);
        VcsHistoryProvider provider = vcs == null ? null : vcs.getVcsHistoryProvider();
        if (provider == null) throw new IOException(Texts.get("history.no.vcs"));
        try {
            VcsHistorySession session = provider.createSessionFor(VcsUtil.getFilePath(file));
            List<VcsFileRevision> revisions = session == null ? List.of() : session.getRevisionList();
            List<TermHistory.Version> versions = new ArrayList<>();
            indicator.setIndeterminate(false);
            for (VcsFileRevision revision : revisions.subList(0, Math.min(limit, revisions.size()))) {
                indicator.checkCanceled();
                indicator.setFraction((double) versions.size() / Math.min(limit, revisions.size()));
                String text = content(file, revision.getRevisionNumber().asString(), revision::loadContent);
                versions.add(new TermHistory.Version(text, revision.getRevisionDate(),
                        StringUtil.notNullize(revision.getAuthor()), StringUtil.notNullize(revision.getCommitMessage()).strip(),
                        hash(revision.getRevisionNumber().asString()), List.of()));
            }
            return connect(file, versions, indicator);
        } catch (VcsException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private interface Loader {
        byte[] load() throws IOException, VcsException;
    }

    /** 파일을 지웠던 커밋이면 빈 문자열이다. */
    private String content(VirtualFile file, String revision, Loader loader) throws IOException, VcsException {
        String key = file.getPath() + "\n" + file.getCharset() + "\n" + revision, text = contents.get(key);
        if (text == null) {
            byte[] content = loader.load();
            text = content == null ? "" : StringUtil.convertLineSeparators(new String(content, file.getCharset()));
            contents.put(key, text);
        }
        return text;
    }

    /**
     * 파일 이력은 여러 브랜치의 커밋을 날짜순으로 섞어 준다. 합친 적이 있으면 커밋마다 실제로 고친 앞 버전을 찾아 둔다.
     * 찾지 못한 커밋은 그대로 두어 목록의 다음 버전과 비교하게 한다.
     */
    private List<TermHistory.Version> connect(VirtualFile file, List<TermHistory.Version> versions, ProgressIndicator indicator) throws VcsException {
        VirtualFile root = ProjectLevelVcsManager.getInstance(project).getVcsRootFor(file);
        VcsLogProvider log = root == null ? null : VcsProjectLog.getLogProviders(project).get(root);
        List<String> revisions = versions.stream().map(TermHistory.Version::revision).toList();
        if (log == null || log.getDiffHandler() == null || revisions.isEmpty() || revisions.contains("")) return versions;
        Map<String, List<String>> parents = new HashMap<>();
        log.readMetadata(root, revisions, commit -> parents.put(commit.getId().asString(), commit.getParents().stream().map(Hash::asString).toList()));
        if (parents.values().stream().allMatch(list -> list.size() < 2)) return versions;
        List<TermHistory.Version> connected = new ArrayList<>();
        for (int i = 0; i < versions.size(); i++) {
            indicator.checkCanceled();
            TermHistory.Version version = versions.get(i);
            List<String> before = new ArrayList<>();
            for (String parent : parents.getOrDefault(version.revision(), List.of())) {
                String found = revisions.contains(parent) ? parent : same(log.getDiffHandler(), file, parent, versions.subList(i + 1, versions.size()));
                if (found != null) before.add(found);
            }
            connected.add(new TermHistory.Version(version.markdown(), version.date(), version.author(), version.message(), version.revision(), List.copyOf(before)));
        }
        return connected;
    }

    /** 부모 커밋이 이 파일을 고치지 않았으면 목록에 없으므로, 부모 커밋에 있던 내용과 같은 버전을 찾는다. */
    private @Nullable String same(VcsLogDiffHandler log, VirtualFile file, String parent, List<TermHistory.Version> older) {
        try {
            String text = content(file, parent, () -> {
                ContentRevision revision = log.createContentRevision(VcsUtil.getFilePath(file), HashImpl.build(parent));
                String content = revision == null ? null : revision.getContent();
                return content == null ? null : content.getBytes(file.getCharset());
            });
            return older.stream().filter(version -> version.markdown().equals(text)).map(TermHistory.Version::revision).findFirst().orElse(null);
        } catch (IOException | VcsException e) {
            // 그 커밋에서는 파일의 이름이 달랐다
            return null;
        }
    }

    /** Git Log에서 찾을 수 있는 것은 Git과 같은 방식의 커밋 번호뿐이다. */
    private static String hash(String revision) {
        return revision.matches("[0-9a-f]{40}|[0-9a-f]{64}") ? revision : "";
    }

    @Override
    public String branch(VirtualFile file) {
        Repository repository = VcsRepositoryManager.getInstance(project).getRepositoryForFile(file);
        if (repository == null) return "";
        String branch = repository.getCurrentBranchName();
        return branch != null ? branch : StringUtil.first(StringUtil.notNullize(repository.getCurrentRevision()), 8, false);
    }

    @Override
    public void open(VirtualFile file, String revision) {
        VirtualFile root = ProjectLevelVcsManager.getInstance(project).getVcsRootFor(file);
        if (root != null) VcsProjectLog.showRevisionInMainLog(project, root, HashImpl.build(revision));
    }
}
