package io.github.ubiquitous.history;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.messages.Topic;

import java.io.IOException;
import java.util.List;

/** 버전 관리에서 파일의 이전 버전을 읽는다. IDE에 버전 관리 플러그인이 없으면 이 서비스도 없다. */
public interface VersionReader {

    /** IDE에서 브랜치를 바꾸면 알린다. EDT가 아닐 수 있다. */
    Topic<Runnable> BRANCH_CHANGED = Topic.create("Ubiquitous Language branch", Runnable.class);

    /** 최신순으로 limit개까지 읽는다. 커밋한 적이 없으면 비어 있다. 백그라운드에서 부른다. */
    List<TermHistory.Version> read(VirtualFile file, int limit, ProgressIndicator indicator) throws IOException;

    /** 이력을 읽는 기준인 지금의 브랜치. 브랜치가 아니면 커밋 번호이고, 알 수 없으면 비어 있다. */
    String branch(VirtualFile file);

    /** 커밋을 IDE의 Git Log에서 보여 준다. EDT에서 부른다. */
    void open(VirtualFile file, String revision);
}
