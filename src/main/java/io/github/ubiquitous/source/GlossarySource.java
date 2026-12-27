package io.github.ubiquitous.source;

import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.registry.Registry;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * 프로젝트 밖에 있는 용어 사전의 원본. 새 원본은 이 인터페이스를 구현하고 plugin.xml의 glossarySource로 등록한다.
 * 사본을 용어 사전 파일에 저장하고, 충돌을 확인하고, 화면에 보여 주는 일은 공통 코드가 한다.
 */
public interface GlossarySource {

    ExtensionPointName<GlossarySource> EP = ExtensionPointName.create("io.github.sangcheolme.ubiquitous-language.glossarySource");

    /** 실제 계정으로 확인하지 않은 원본도 고를 수 있게 하는 레지스트리 키. */
    String EXPERIMENTAL = "ubiquitous.language.experimental.sources";

    /** 사용자가 고를 수 있는 원본. 이미 연결한 원본은 시험 중이어도 보여 준다. */
    static List<GlossarySource> available(@Nullable String linked) {
        return EP.getExtensionList().stream()
                .filter(source -> !source.experimental() || source.id().equals(linked) || Registry.is(EXPERIMENTAL, false)).toList();
    }

    /** 원본에서 읽은 표. 구현은 {@link #write}에 필요한 위치 정보를 함께 담을 수 있다. */
    interface Table {
        /** 첫 행은 용어와 코드 이름 열이 있는 머리글이다. 빈 행과 제목이 없는 열은 뺀다. */
        List<List<String>> rows();
    }

    /** 용어 사전 파일에 적는 이름. 영문 소문자와 -만 쓰고, 정한 뒤에는 바꾸지 않는다. */
    String id();

    /** 화면에 보여 줄 이름. */
    String name();

    /** 아직 실제 계정으로 확인하지 않았다. {@link #EXPERIMENTAL}을 켠 사람에게만 보여 준다. */
    default boolean experimental() {
        return false;
    }

    /** 용어 사전 파일에 적힌 위치를 쓸 수 있는지. 사람이 파일을 고치다 망가뜨렸을 수 있다. */
    default boolean accepts(String location) {
        return true;
    }

    /** 사람이 브라우저에서 열 주소. */
    String url(String location);

    /** 저장해 둔 로그인으로 location을 읽어 볼 수 있다. 백그라운드에서 부른다. */
    boolean ready(String location);

    /** 저장해 둔 로그인. 키는 {@link #signOut}에 쓰고 값은 화면에 보여 준다. 백그라운드에서 부른다. */
    Map<String, String> logins();

    /** 계정을 여러 개 로그인해 두고 위치에 맞는 것을 골라 쓸 수 있다. */
    default boolean manyLogins() {
        return false;
    }

    /** 용어 사전과 연결하지 않고 로그인만 한다. 사용자가 취소하면 그대로 끝난다. parent 위에 창을 띄우며 EDT에서 부른다. */
    void signIn(JComponent parent) throws IOException;

    /** {@link #logins}의 키로 고른 로그인을 지운다. 연결과 사본은 그대로 둔다. 백그라운드에서 부른다. */
    void signOut(String login);

    /**
     * 사용자에게 로그인과 선택을 받고 위치를 돌려준다. 취소하면 null이다. EDT에서 부른다.
     * 위치에는 영문, 숫자, 그리고 _ - / . : 만 쓴다. wanted가 있으면 그 위치에 접근할 권한만 다시 받는다.
     */
    @Nullable String connect(Project project, @Nullable String wanted) throws IOException;

    /** 백그라운드에서 부른다. 권한이 없으면 {@link AccessRequiredException}을 던진다. */
    Table read(String location) throws IOException;

    /**
     * before를 읽은 뒤의 변경을 저장한다. 전부 저장하거나 하나도 저장하지 않아야 한다.
     * 한 번에 저장할 수 없는 서비스라면 실패했을 때 앞서 저장한 것을 되돌린다. 백그라운드에서 부른다.
     */
    void write(String location, Table before, TableChange change) throws IOException;

    /** 로그인하지 않았거나, 만료되었거나, 이 위치에 권한이 없다. 다시 {@link #connect}하면 해결할 수 있다. */
    final class AccessRequiredException extends IOException {
        public AccessRequiredException(String message) {
            super(message);
        }
    }
}
