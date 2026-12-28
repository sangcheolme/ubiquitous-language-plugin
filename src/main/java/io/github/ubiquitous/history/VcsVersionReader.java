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

/**
 * Reads versions with the IDE's file history, so it works with version control other than Git. Registered in vcs.xml.
 */
final class VcsVersionReader implements VersionReader {

    private final Project project;
    /** The content of a commit never changes, so it is not read again. Cleared when memory runs low. */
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

    /** Empty when the commit deleted the file. */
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
     * File history mixes the commits of several branches by date. If there was a merge, this finds the versions each
     * commit really changed. Commits without a result are left as they are and compared with the next version in the
     * list.
     */
    private List<TermHistory.Version> connect(VirtualFile file, List<TermHistory.Version> versions,
            ProgressIndicator indicator) throws VcsException {
        VirtualFile root = ProjectLevelVcsManager.getInstance(project).getVcsRootFor(file);
        VcsLogProvider log = root == null ? null : VcsProjectLog.getLogProviders(project).get(root);
        List<String> revisions = versions.stream().map(TermHistory.Version::revision).toList();
        if (log == null || log.getDiffHandler() == null || revisions.isEmpty() || revisions.contains("")) return versions;
        Map<String, List<String>> parents = new HashMap<>();
        log.readMetadata(root, revisions, commit -> parents.put(commit.getId().asString(),
                commit.getParents().stream().map(Hash::asString).toList()));
        if (parents.values().stream().allMatch(list -> list.size() < 2)) return versions;
        List<TermHistory.Version> connected = new ArrayList<>();
        for (int i = 0; i < versions.size(); i++) {
            indicator.checkCanceled();
            TermHistory.Version version = versions.get(i);
            List<String> before = new ArrayList<>();
            for (String parent : parents.getOrDefault(version.revision(), List.of())) {
                String found = revisions.contains(parent) ? parent
                        : same(log.getDiffHandler(), file, parent, versions.subList(i + 1, versions.size()));
                if (found != null) before.add(found);
            }
            connected.add(new TermHistory.Version(version.markdown(), version.date(), version.author(), version.message(),
                    version.revision(), List.copyOf(before)));
        }
        return connected;
    }

    /**
     * A parent commit that did not touch this file is not in the list, so find the version with the same content as in
     * the parent.
     */
    private @Nullable String same(VcsLogDiffHandler log, VirtualFile file, String parent, List<TermHistory.Version> older) {
        try {
            String text = content(file, parent, () -> {
                ContentRevision revision = log.createContentRevision(VcsUtil.getFilePath(file), HashImpl.build(parent));
                String content = revision == null ? null : revision.getContent();
                return content == null ? null : content.getBytes(file.getCharset());
            });
            return older.stream().filter(version -> version.markdown().equals(text)).map(TermHistory.Version::revision).findFirst()
                    .orElse(null);
        } catch (IOException | VcsException e) {
            // The file had another name in that commit
            return null;
        }
    }

    /** The Git Log can only find revisions that look like Git hashes. */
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
