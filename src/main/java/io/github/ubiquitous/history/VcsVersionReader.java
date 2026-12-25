package io.github.ubiquitous.history;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.AbstractVcs;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.history.VcsFileRevision;
import com.intellij.openapi.vcs.history.VcsHistoryProvider;
import com.intellij.openapi.vcs.history.VcsHistorySession;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.vcsUtil.VcsUtil;
import io.github.ubiquitous.Texts;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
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
                String key = file.getPath() + "\n" + file.getCharset() + "\n" + revision.getRevisionNumber().asString();
                String text = contents.get(key);
                if (text == null) {
                    byte[] content = revision.loadContent();
                    // 파일을 지웠던 커밋에는 내용이 없다
                    text = content == null ? "" : StringUtil.convertLineSeparators(new String(content, file.getCharset()));
                    contents.put(key, text);
                }
                versions.add(new TermHistory.Version(text, revision.getRevisionDate(),
                        StringUtil.notNullize(revision.getAuthor()), StringUtil.notNullize(revision.getCommitMessage()).strip()));
            }
            return versions;
        } catch (VcsException e) {
            throw new IOException(e.getMessage(), e);
        }
    }
}
