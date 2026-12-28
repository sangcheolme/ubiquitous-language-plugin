package io.github.ubiquitous.ui;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import io.github.ubiquitous.exchange.Sheet;
import io.github.ubiquitous.glossary.GlossaryService;
import io.github.ubiquitous.glossary.Term;

import java.util.List;

public class ImportDialogTest extends BasePlatformTestCase {

    public void testMapsTypeAndAbbreviationColumnsMissingFromTheGlossary() throws Exception {
        var file = myFixture.addFileToProject("glossary.md", "| 명칭 | 영문명 | 설명 |\n|---|---|---|\n| 회원 | Member | 고객 |\n").getVirtualFile();
        GlossaryService glossary = GlossaryService.getInstance(getProject());
        Sheet sheet = new Sheet("용어", List.of(List.of("분류", "명칭", "전체 영문명", "축약어", "설명", "담당"),
                List.of("엔티티", "회원", "Member", "", "고객", ""), List.of("속성", "수량", "Quantity", "qty", "개수", "주문팀")));
        ImportDialog dialog = new ImportDialog(getProject(), List.of(sheet), glossary.terms(), glossary.columns(), glossary::title);
        try {
            glossary.merge(dialog.plan().changes(), dialog.plan().newTerms());
        } finally {
            dialog.close(0);
        }
        Term quantity = glossary.terms().getLast();
        assertEquals("- 수량 = Quantity (abbreviation: qty) [속성] : 개수", quantity.toLine());
        String text = com.intellij.openapi.vfs.VfsUtilCore.loadText(file);
        assertTrue(text, text.contains("분류") && text.contains("축약어") && !text.contains("@"));
    }
}
