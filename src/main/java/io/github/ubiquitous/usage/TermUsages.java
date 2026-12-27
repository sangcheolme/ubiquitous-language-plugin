package io.github.ubiquitous.usage;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiNameIdentifierOwner;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.usageView.UsageInfo;
import com.intellij.usages.Usage;
import com.intellij.usages.UsageInfo2UsageAdapter;
import com.intellij.usages.UsageTarget;
import com.intellij.usages.UsageViewManager;
import com.intellij.usages.UsageViewPresentation;
import io.github.ubiquitous.ProjectFiles;
import io.github.ubiquitous.Texts;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.NameTerms;
import io.github.ubiquitous.glossary.Term;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 용어가 코드의 이름에 쓰인 곳을 찾는다. AI를 쓰지 않는다. */
public final class TermUsages {

    private static final Pattern IDENTIFIER = Pattern.compile("[\\p{L}_][\\p{L}\\p{N}\\p{M}_]*");
    /** 주석에만 나오는 말은 이름에 쓴 것이 아니다. 문자열 안의 //는 주석이 아니므로 문자열을 먼저 읽고 넘어간다. */
    private static final String STRING = "(\"(?:[^\"\\\\\\n]|\\\\.)*+\"|'(?:[^'\\\\\\n]|\\\\.)*+')|", BLOCK = "/\\*(?s:.*?)\\*/|";
    private static final Pattern COMMENT = Pattern.compile(STRING + BLOCK + "//[^\\n]*");
    /** 언어마다 주석을 시작하는 기호가 다르다. Python의 //는 나눗셈이고, PHP의 #[은 속성이다. */
    private static final Map<String, Pattern> COMMENTS = Map.of(
            "py", Pattern.compile(STRING + "#[^\\n]*"),
            "rb", Pattern.compile(STRING + "#[^\\n]*"),
            "sql", Pattern.compile(STRING + BLOCK + "--[^\\n]*"),
            "php", Pattern.compile(STRING + BLOCK + "//[^\\n]*|#(?!\\[)[^\\n]*"));
    /** 코드 이름이 Class나 Package인 용어를 예약어에서 찾지 않는다. */
    private static final Set<String> KEYWORDS = Set.of("abstract", "break", "case", "class", "const", "continue", "default", "do", "else", "enum",
            "extends", "final", "for", "function", "goto", "if", "implements", "import", "in", "interface", "module", "namespace", "new", "object",
            "package", "private", "protected", "public", "record", "return", "static", "struct", "super", "switch", "this", "throw", "try", "type",
            "using", "val", "var", "void", "while");
    private static final Pattern TYPE_BEFORE = Pattern.compile("(?s).*\\b(?:class|record|struct|object|interface|enum|trait)\\s+$");
    private static final Pattern PARAMETERS = Pattern.compile("(?s)\\s*(?:<[^(]*>)?\\s*\\(.*");

    private TermUsages() {
    }

    /** 고른 용어를 이름에 쓴 선언을 IDE의 찾기 창에 보여 준다. */
    public static void show(Project project, List<Term> terms) {
        String title = terms.stream().map(Term::word).limit(3).collect(Collectors.joining(", ")) + (terms.size() > 3 ? " …" : "");
        new Task.Backgroundable(project, Texts.get("usage.searching", title), true) {
            private Usage[] usages;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                List<SmartPsiElementPointer<PsiElement>> found = find(project, terms);
                usages = ReadAction.computeBlocking(() -> found.stream().map(SmartPsiElementPointer::getElement).filter(Objects::nonNull)
                        .map(name -> (Usage) new UsageInfo2UsageAdapter(new UsageInfo(name))).toArray(Usage[]::new));
            }

            @Override
            public void onSuccess() {
                if (usages.length == 0) {
                    NotificationGroupManager.getInstance().getNotificationGroup("Ubiquitous Language")
                            .createNotification(Texts.get("usage.none", title), NotificationType.INFORMATION).notify(project);
                    return;
                }
                UsageViewPresentation view = new UsageViewPresentation();
                view.setTabText(Texts.get("usage.tab", title));
                view.setToolwindowTitle(Texts.get("usage.tab", title));
                view.setCodeUsagesString(Texts.get("usage.tab", title));
                view.setOpenInNewTab(false);
                UsageViewManager.getInstance(project).showUsages(UsageTarget.EMPTY_ARRAY, usages, view);
            }
        }.queue();
    }

    /** 코드 어디에도 나오지 않는 용어를 백그라운드에서 찾아 EDT에서 돌려준다. */
    public static void unused(Project project, Consumer<List<Term>> done, Runnable canceled) {
        new Task.Backgroundable(project, Texts.get("usage.scanning"), true) {
            private List<Term> unused;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                unused = unused(project);
            }

            @Override
            public void onSuccess() {
                done.accept(unused);
            }

            @Override
            public void onCancel() {
                canceled.run();
            }

            @Override
            public void onThrowable(@NotNull Throwable error) {
                canceled.run();
                super.onThrowable(error);
            }
        }.queue();
    }

    static List<Term> unused(Project project) {
        List<Term> terms = GlossaryService.getInstance(project).terms();
        NameTerms names = GlossaryService.getInstance(project).glossary().inNames();
        Set<String> seen = new HashSet<>();
        Set<Term> used = new HashSet<>();
        ProjectFiles.readCode(project, (file, text) -> {
            Matcher matcher = IDENTIFIER.matcher(withoutComments(text, file.getExtension()));
            while (matcher.find()) if (seen.add(matcher.group()) && !KEYWORDS.contains(matcher.group())) used.addAll(names.in(matcher.group()));
        });
        return terms.stream().filter(term -> !used.contains(term)).toList();
    }

    /** 선언의 이름 부분을 돌려준다. 매개변수와 지역 변수는 너무 많아 뺀다. */
    static List<SmartPsiElementPointer<PsiElement>> find(Project project, List<Term> terms) {
        NameTerms names = GlossaryService.getInstance(project).glossary().inNames();
        Map<String, Boolean> known = new HashMap<>();
        Set<Term> wanted = Set.copyOf(terms);
        // 구문 분석은 느리므로 용어가 나오는 파일만 분석한다
        List<VirtualFile> files = new ArrayList<>();
        ProjectFiles.readCode(project, (file, text) -> {
            Matcher matcher = IDENTIFIER.matcher(text);
            while (matcher.find()) {
                if (known.computeIfAbsent(matcher.group(), name -> contains(names, name, wanted))) {
                    files.add(file);
                    return;
                }
            }
        });
        List<SmartPsiElementPointer<PsiElement>> found = new ArrayList<>();
        for (VirtualFile file : files) {
            ProgressManager.checkCanceled();
            ReadAction.runBlocking(() -> {
                PsiFile psi = file.isValid() ? PsiManager.getInstance(project).findFile(file) : null;
                if (psi == null) return;
                for (PsiNameIdentifierOwner owner : SyntaxTraverser.psiTraverser(psi).filter(PsiNameIdentifierOwner.class)) {
                    PsiElement name = owner.getNameIdentifier();
                    // 생성자는 클래스와 이름이 같아 두 번 나온다
                    if (name == null || name.getTextLength() == 0 || !contains(names, name.getText(), wanted)) continue;
                    PsiNameIdentifierOwner parent = PsiTreeUtil.getParentOfType(owner, PsiNameIdentifierOwner.class);
                    if (parent != null && (isFunction(parent) || isFunction(owner) && name.getText().equals(parent.getName()))) continue;
                    found.add(SmartPointerManager.createPointer(name));
                }
            });
        }
        return found;
    }

    private static boolean contains(NameTerms names, String name, Set<Term> wanted) {
        return names.in(name).stream().anyMatch(wanted::contains);
    }

    /** 이름 바로 뒤에 괄호가 있으면 함수다. record와 Kotlin의 class도 괄호가 있지만 그 안의 이름은 필드다. */
    private static boolean isFunction(PsiNameIdentifierOwner owner) {
        PsiElement name = owner.getNameIdentifier();
        if (name == null) return false;
        String text = owner.getText();
        int start = name.getTextRange().getStartOffset() - owner.getTextRange().getStartOffset(), end = start + name.getTextLength();
        if (start < 0 || end > text.length()) return false;
        return PARAMETERS.matcher(text.substring(end)).matches() && !TYPE_BEFORE.matcher(text.substring(0, start)).matches();
    }

    static String withoutComments(String text, String extension) {
        return COMMENTS.getOrDefault(extension.toLowerCase(), COMMENT).matcher(text).replaceAll(match -> match.group(1) == null ? " " : Matcher.quoteReplacement(match.group(1)));
    }
}
