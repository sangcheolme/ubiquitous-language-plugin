package io.github.ubiquitous.history;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.vfs.VirtualFile;

import java.io.IOException;
import java.util.List;

/** 버전 관리에서 파일의 이전 버전을 읽는다. IDE에 버전 관리 플러그인이 없으면 이 서비스도 없다. */
public interface VersionReader {

    /** 최신순으로 limit개까지 읽는다. 커밋한 적이 없으면 비어 있다. 백그라운드에서 부른다. */
    List<TermHistory.Version> read(VirtualFile file, int limit, ProgressIndicator indicator) throws IOException;
}
