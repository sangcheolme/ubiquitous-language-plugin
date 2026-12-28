package io.github.ubiquitous;

import junit.framework.TestCase;

public class NoticesTest extends TestCase {

    public void testKeepsAngleBracketsOfCode() {
        assertEquals("List&lt;String&gt; &amp; Set<br>다음 줄", Notices.html("List<String> & Set\n다음 줄"));
    }
}
