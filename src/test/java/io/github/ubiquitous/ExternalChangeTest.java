package io.github.ubiquitous;

import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;
import io.github.ubiquitous.replace.ProjectCopy;
import io.github.ubiquitous.replace.TermChange;
import io.github.ubiquitous.settings.GlossarySettings;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Changes on disk that the IDE does not know yet can be reproduced only with real files. */
public class ExternalChangeTest extends HeavyPlatformTestCase {

    public void testDoesNotOverwriteOutsideChanges() throws Exception {
        Path file = createTempDir("glossary").toPath().resolve("glossary.md");
        Files.writeString(file, "| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n");
        GlossarySettings.getInstance(getProject()).getState().path = file.toString();
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.refresh(false);
        assertEquals(1, service.terms().size());

        Files.writeString(file, "| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n| 강의 | Course |\n");
        service.add(List.of(new Term("쿠폰", "Coupon", "")));
        // The IDE writes saved content to disk a few ms later
        PlatformTestUtil.waitWithEventsDispatching("not saved", () -> text(file).contains("Coupon"), 5);
        assertEquals("| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n| 강의 | Course |\n| 쿠폰 | Coupon |\n", text(file));
    }

    public void testReadsTermsChangedOutside() throws Exception {
        Path file = createTempDir("glossary").toPath().resolve("glossary.md");
        Files.writeString(file, "| 한국어 | 영어 |\n|---|---|\n| 회원 | Member |\n");
        GlossarySettings.getInstance(getProject()).getState().path = file.toString();
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.refresh(false);
        assertEquals("Member", service.terms().getFirst().code());

        Files.writeString(file, "| 한국어 | 영어 |\n|---|---|\n| 회원 | Customer |\n");
        service.refresh(false);
        assertEquals("Customer", service.terms().getFirst().code());
    }

    public void testCreatesAMissingPathOutsideTheProject() throws Exception {
        Path file = createTempDir("glossary").toPath().resolve("shared/terms.md");
        GlossarySettings.getInstance(getProject()).getState().path = file.toString();
        GlossaryService service = GlossaryService.getInstance(getProject());
        service.add(List.of(new Term("쿠폰", "Coupon", "")));
        PlatformTestUtil.waitWithEventsDispatching("not saved", () -> Files.exists(file) && text(file).contains("Coupon"), 5);
        assertEquals(1, service.terms().size());
    }

    private static String text(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void testFindsFilesCreatedOutside() throws Exception {
        Path root = createTempDir("code").toPath();
        Files.writeString(root.resolve("VendorService.java"), "class VendorService { Vendor vendor; }");
        VirtualFile dir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root);
        PsiTestUtil.addContentRoot(getModule(), dir);
        assertEquals(1, dir.getChildren().length);

        Files.writeString(root.resolve("Vendor.java"), "class Vendor {}");
        assertEquals(2, ProjectCopy.find(getProject(), new TermChange("Vendor", "Party", "거래처")).size());
    }
}
