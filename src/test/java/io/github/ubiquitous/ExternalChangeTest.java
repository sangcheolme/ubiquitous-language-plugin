package io.github.ubiquitous;

import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PsiTestUtil;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.replace.ProjectCopy;
import io.github.ubiquitous.replace.TermChange;
import io.github.ubiquitous.settings.GlossarySettings;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** IDE가 아직 모르는 디스크의 변경은 실제 파일로만 재현할 수 있다. */
public class ExternalChangeTest extends HeavyPlatformTestCase {

    public void test밖에서_바뀐_내용을_덮어쓰지_않는다() throws Exception {
        Path file = createTempDir("glossary").toPath().resolve("용어사전.md");
        Files.writeString(file, "| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n");
        GlossarySettings.getInstance(getProject()).getState().path = file.toString();
        GlossaryService service = GlossaryService.getInstance(getProject());
        assertEquals(1, service.terms().size());

        Files.writeString(file, "| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n| 강의 | Course |\n");
        service.add(List.of(new Term("쿠폰", "Coupon", "")));
        assertEquals("| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n| 강의 | Course |\n| 쿠폰 | Coupon |\n", Files.readString(file));
    }

    public void test밖에서_생긴_파일도_찾는다() throws Exception {
        Path root = createTempDir("code").toPath();
        Files.writeString(root.resolve("VendorService.java"), "class VendorService { Vendor vendor; }");
        VirtualFile dir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root);
        PsiTestUtil.addContentRoot(getModule(), dir);
        assertEquals(1, dir.getChildren().length);

        Files.writeString(root.resolve("Vendor.java"), "class Vendor {}");
        assertEquals(2, ProjectCopy.find(getProject(), new TermChange("Vendor", "Party", "거래처")).size());
    }
}
