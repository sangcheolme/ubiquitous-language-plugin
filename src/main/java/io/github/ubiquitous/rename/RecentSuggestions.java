package io.github.ubiquitous.rename;

import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;

import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 이번 실행에서 받은 AI 추천을 기억해 두었다가 Rename 목록에 다시 보여 준다. */
@Service(Service.Level.PROJECT)
public final class RecentSuggestions {

    private static final int LIMIT = 50;

    /**
     * 추천받은 대상의 자리. Rename이 이름을 지웠다가 다시 쓰는 동안 클래스나 필드의 포인터는 무효가 되고 되살아나지 않으므로,
     * 그때는 파일과 바깥 요소의 이름으로 찾는다.
     */
    public record Place(SmartPsiElementPointer<PsiElement> element, String path) {
        /** 읽기 잠금 안에서 호출한다. */
        public static Place of(PsiNamedElement element) {
            return new Place(SmartPointerManager.createPointer(element), pathOf(element));
        }

        private static String pathOf(PsiElement element) {
            StringBuilder path = new StringBuilder(element.getClass().getName());
            PsiElement parent = element.getParent();
            for (; parent != null && !(parent instanceof PsiFile); parent = parent.getParent()) {
                if (parent instanceof PsiNamedElement named) path.append('|').append(named.getName());
            }
            VirtualFile file = parent instanceof PsiFile psiFile ? psiFile.getOriginalFile().getVirtualFile() : null;
            return path.append('|').append(file == null ? "" : file.getUrl()).toString();
        }

        private boolean matches(PsiElement other) {
            PsiElement known = element.getElement();
            return known != null ? other.isEquivalentTo(known) : path.equals(pathOf(other));
        }
    }

    private record Entry(Place place, String originalName, List<String> names) {
    }

    private final Deque<Entry> entries = new ArrayDeque<>();
    private volatile Offer offered;

    public static RecentSuggestions getInstance(Project project) {
        return project.getService(RecentSuggestions.class);
    }

    /** 읽기 잠금 안에서 호출한다. */
    public synchronized void remember(Place place, String originalName, List<String> names) {
        PsiElement element = place.element.getElement();
        entries.removeIf(entry -> element != null && element.isEquivalentTo(entry.place.element.getElement())
                || entry.place.path.equals(place.path) && entry.originalName.equals(originalName));
        entries.addFirst(new Entry(place, originalName, List.copyOf(names)));
        if (entries.size() > LIMIT) entries.removeLast();
    }

    /** 추천받은 뒤 다른 이름으로 바뀌었다면 뜻이 달라졌을 수 있으므로 보여 주지 않는다. */
    public synchronized List<String> find(PsiNamedElement element) {
        for (Entry entry : entries) {
            String name = element.getName();
            if ((entry.originalName.equals(name) || entry.names.contains(name)) && entry.place.matches(element)) return entry.names;
        }
        return List.of();
    }

    @TestOnly
    public synchronized void clear() {
        entries.clear();
    }

    /** 방금 연 Rename 목록에 더한 이름별 출처와, 목록이 열리면 AI 추천을 채울 작업. 채울 것이 없으면 recommend는 null이다. */
    record Offer(Map<String, String> origins, @Nullable Consumer<LookupImpl> recommend) {
    }

    void offer(Map<String, String> origins, @Nullable Consumer<LookupImpl> recommend) {
        offered = new Offer(Map.copyOf(origins), recommend);
    }

    @Nullable Offer offered() {
        return offered;
    }
}
