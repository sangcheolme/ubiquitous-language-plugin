package io.github.ubiquitous.rename;

import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

/** 이번 실행에서 받은 AI 추천을 기억해 두었다가 Rename 목록에 다시 보여 준다. */
@Service(Service.Level.PROJECT)
public final class RecentSuggestions {

    private static final int LIMIT = 50;

    private record Entry(SmartPsiElementPointer<PsiElement> element, String originalName, List<String> names) {
    }

    private final Deque<Entry> entries = new ArrayDeque<>();
    private volatile Offer offered;

    public static RecentSuggestions getInstance(Project project) {
        return project.getService(RecentSuggestions.class);
    }

    /** 읽기 잠금 안에서 호출한다. */
    public synchronized void remember(PsiNamedElement element, String originalName, List<String> names) {
        entries.removeIf(entry -> element.isEquivalentTo(entry.element.getElement()));
        entries.addFirst(new Entry(SmartPointerManager.createPointer(element), originalName, List.copyOf(names)));
        if (entries.size() > LIMIT) entries.removeLast();
    }

    /** 추천받은 뒤 다른 이름으로 바뀌었다면 뜻이 달라졌을 수 있으므로 보여 주지 않는다. */
    public synchronized List<String> find(PsiNamedElement element) {
        for (Entry entry : entries) {
            if (!element.isEquivalentTo(entry.element.getElement())) continue;
            String name = element.getName();
            return entry.originalName.equals(name) || entry.names.contains(name) ? entry.names : List.of();
        }
        return List.of();
    }

    /** 방금 연 Rename 목록의 대상과, 플러그인이 더한 이름별 출처. */
    record Offer(SmartPsiElementPointer<PsiElement> element, Map<String, String> origins) {
    }

    void offer(PsiElement element, Map<String, String> origins) {
        offered = new Offer(SmartPointerManager.createPointer(element), Map.copyOf(origins));
    }

    @Nullable Offer offered() {
        return offered;
    }
}
