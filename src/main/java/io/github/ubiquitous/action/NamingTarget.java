package io.github.ubiquitous.action;

import io.github.ubiquitous.Texts;
import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.lang.Language;
import com.intellij.lang.LanguageNamesValidation;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.refactoring.rename.RenamePsiElementProcessor;
import com.intellij.usageView.UsageViewUtil;
import io.github.ubiquitous.ai.NamingRequest;
import io.github.ubiquitous.rename.RecentSuggestions;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** 추천 이름을 적용할 대상. 기존 요소는 리팩터링으로 바꾸고, 선택한 글이나 빈 자리에는 이름을 써 넣는다. */
final class NamingTarget {

    private static final int CONTEXT_CHARS = 2000;

    private final Project project;
    private final PsiFile file;
    private final Language language;
    private final @Nullable SmartPsiElementPointer<PsiElement> element;
    private final @Nullable RangeMarker range;
    private final @Nullable RecentSuggestions.Place place;
    private final NamingRequest request;

    private NamingTarget(Project project, PsiFile file, @Nullable PsiElement element, @Nullable RangeMarker range,
                         NamingRequest request) {
        this.project = project;
        this.file = file;
        this.language = (element == null ? file : element).getLanguage();
        this.element = element == null ? null
                : SmartPointerManager.getInstance(project).createSmartPsiElementPointer(element);
        this.range = range;
        this.place = element instanceof PsiNamedElement named ? RecentSuggestions.Place.of(named) : null;
        this.request = request;
    }

    /** 커서 위치의 이름 있는 요소. 식별자 일부가 아닌 글을 선택했다면 null이다. */
    static @Nullable PsiElement findElement(Editor editor) {
        int flags = TargetElementUtil.ELEMENT_NAME_ACCEPTED | TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED;
        PsiElement found = TargetElementUtil.findTargetElement(editor, flags);
        if (!(found instanceof PsiNamedElement named) || named.getName() == null) return null;
        String selected = editor.getSelectionModel().getSelectedText();
        return selected == null || selected.strip().equals(named.getName()) ? found : null;
    }

    static NamingTarget of(Project project, Editor editor, PsiFile file, @Nullable PsiElement element, String intent) {
        int start = editor.getSelectionModel().getSelectionStart();
        int end = editor.getSelectionModel().getSelectionEnd();
        RangeMarker range = editor.getDocument().createRangeMarker(start, end);

        return new NamingTarget(project, file, element, range, request(file, element, start, intent));
    }

    /** IDE의 Rename이 이름을 직접 바꾸므로 적용할 자리는 두지 않는다. */
    static NamingTarget ofRename(PsiNamedElement element) {
        PsiFile file = element.getContainingFile();
        return new NamingTarget(element.getProject(), file, element, null, request(file, element, 0, ""));
    }

    /** 참조 위에서 실행해도 선언부의 코드를 근거로 삼는다. */
    static PsiFile contextFile(PsiFile file, @Nullable PsiElement element) {
        return element == null || element.getContainingFile() == null ? file : element.getContainingFile();
    }

    private static NamingRequest request(PsiFile file, @Nullable PsiElement element, int start, String intent) {
        PsiFile contextFile = contextFile(file, element);
        int offset = element == null || element.getContainingFile() == null ? start : element.getTextOffset();
        String text = contextFile.getText();
        // 소스가 없는 선언의 위치는 -1이다
        offset = Math.clamp(offset, 0, text.length());
        String code = text.substring(Math.max(0, offset - CONTEXT_CHARS), Math.min(text.length(), offset + CONTEXT_CHARS));

        return new NamingRequest(
                element == null ? "" : UsageViewUtil.getType(element),
                element == null ? "" : ((PsiNamedElement) element).getName(),
                intent, contextFile.getLanguage().getDisplayName(), contextFile.getName(), code, focus(text, offset, element));
    }

    /** 대상 앞의 세 줄부터 뒤의 다섯 줄까지. 긴 문서 주석이 앞에 있으면 그 주석도 넣는다. */
    private static String focus(String text, int offset, @Nullable PsiElement element) {
        int start = offset, end = offset;
        for (int i = 0; i < 4 && start > 0; i++) start = Math.max(0, text.lastIndexOf('\n', start - 1));
        for (int i = 0; i < 6 && end < text.length(); i++) {
            int next = text.indexOf('\n', end + 1);
            end = next < 0 ? text.length() : next;
        }
        if (element != null && element.getTextRange() != null) {
            start = Math.min(start, Math.max(element.getTextRange().getStartOffset(), offset - CONTEXT_CHARS));
        }
        return text.substring(Math.max(start, offset - CONTEXT_CHARS), Math.min(end, offset + CONTEXT_CHARS));
    }

    NamingRequest request() {
        return request;
    }

    /** 다음 Rename 때 다시 보여 줄 수 있도록 추천을 남긴다. */
    void remember(List<String> names) {
        if (place != null) RecentSuggestions.getInstance(project).remember(place, request.currentName(), names);
    }

    boolean accepts(String name) {
        // Rename 중에는 요소가 무효일 수 있다. 대상이 남아 있는지는 적용할 때 확인한다
        return LanguageNamesValidation.isIdentifier(language, name, project);
    }

    /** EDT에서 호출한다. 대상이 사라졌으면 false를 돌려준다. */
    boolean apply(String name) {
        if (element != null) {
            PsiElement target = element.getElement();
            if (target == null || !target.isValid()) return false;
            if (name.equals(((PsiNamedElement) target).getName())) return true;
            PsiElement substituted = RenamePsiElementProcessor.forElement(target).substituteElementToRename(target, null);
            // 상위 메서드까지 바꿀지 묻는 창에서 취소하면 null이다
            if (substituted != null) new RenameProcessor(project, substituted, name, false, false).run();
            return true;
        }
        if (range == null || !range.isValid()) return false;
        WriteCommandAction.runWriteCommandAction(project, Texts.get("command.insert"), null,
                () -> range.getDocument().replaceString(range.getStartOffset(), range.getEndOffset(), name), file);
        return true;
    }

    /** 이름 변경 창에서 취소했으면 이름이 그대로이다. */
    boolean isNamed(String name) {
        return element == null || element.getElement() instanceof PsiNamedElement named && name.equals(named.getName());
    }
}
