package com.backendlab.apm.ide;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IdeOpenerTest {
    @Test
    void resourcePathFromMyBatisResource() {
        assertEquals("C:\\w\\target\\classes\\mapper\\ItemMapper.xml",
                IdeOpener.resourcePath("file [C:\\w\\target\\classes\\mapper\\ItemMapper.xml]"));
        assertEquals("mapper/ItemMapper.xml", IdeOpener.resourcePath("class path resource [mapper/ItemMapper.xml]"));
        assertEquals("sample/ItemMapper.xml", IdeOpener.resourcePath("sample/ItemMapper.xml"));
        assertEquals("mapper/A.xml", IdeOpener.resourcePath("URL [jar:file:/x/app.jar!/mapper/A.xml]"));
        assertNull(IdeOpener.resourcePath("sample/ItemMapper.java (best guess)"));
        assertNull(IdeOpener.resourcePath(null));
    }

    @Test
    void statementOffsetNeedsNamespaceAndId() {
        String xml = "<?xml version=\"1.0\"?>\n<mapper namespace=\"sample.ItemMapper\">\n"
                + "  <select id=\"findAllX\">a</select>\n"
                + "  <select id=\"findAll\" resultType=\"x\">b</select>\n</mapper>";
        assertEquals(xml.indexOf("<select id=\"findAll\" "), IdeOpener.statementOffset(xml, "sample.ItemMapper", "findAll"));
        assertEquals(-xml.indexOf("<mapper") - 1, IdeOpener.statementOffset(xml, "sample.ItemMapper", "missing"));
        assertEquals(IdeOpener.NOT_FOUND, IdeOpener.statementOffset(xml, "other.Mapper", "findAll"));
    }

    @Test
    void crlfFileOffsetMatchesEditor() {
        String lf = "<mapper namespace=\"a.M\">\n  <sql id=\"x\">1</sql>\n  <select id=\"q\">2</select>\n</mapper>";
        String crlf = lf.replace("\n", "\r\n");
        int expected = lf.indexOf("<select");
        assertEquals(expected, IdeOpener.statementOffset(com.intellij.openapi.util.text.StringUtil.convertLineSeparators(crlf), "a.M", "q"));
        // 원본 그대로 계산하면 앞의 줄 수(2)만큼 뒤로 밀린다
        assertEquals(expected + 2, IdeOpener.statementOffset(crlf, "a.M", "q"));
    }
}
