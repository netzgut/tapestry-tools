package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RootContainerTest {

    @Test
    void wrapsHtmlRootAndKeepsItsAttributes() {
        // ARRANGE
        String template =
            """
                <div class="row" xmlns:t="http://tapestry.apache.org/schema/tapestry_5_1_0.xsd" xmlns:p="tapestry:parameter" id="row">

                    <form t:type="form">
                    </form>
                </div>
                """;

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("""
            <t:container xmlns:t="http://tapestry.apache.org/schema/tapestry_5_1_0.xsd" xmlns:p="tapestry:parameter">
                <div class="row" id="row">

                    <form t:type="form">
                    </form>
                </div>
            </t:container>
            """, wrapped);
    }

    @Test
    void wrapsHtmlRootThatIsAComponent() {
        // ARRANGE
        String template = """
            <div xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd" t:type="layout"><p/></div>
            """;

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("""
            <t:container xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd">
                <div t:type="layout"><p/></div>
            </t:container>
            """, wrapped);
    }

    @Test
    void turnsTypedRootIntoComponentElement() {
        // ARRANGE
        String template = """
            <div
                xmlns:t="http://tapestry.apache.org/schema/tapestry_5_1_0.xsd"
                xmlns:p="tapestry:parameter"
                t:type="backend/admin2/adminlayout2" class="page">
                <p>x</p>
            </div >
            """;

        // ACT
        TemplateEdit edit = RootContainer.toComponentElement(template);

        // ASSERT
        String converted = edit.applyTo(template);
        assertEquals("""
            <t:backend.admin2.adminlayout2
                xmlns:t="http://tapestry.apache.org/schema/tapestry_5_1_0.xsd"
                xmlns:p="tapestry:parameter" class="page">
                <p>x</p>
            </t:backend.admin2.adminlayout2>
            """, converted);
    }

    @Test
    void turnsSelfClosingTypedRootIntoComponentElement() {
        // ARRANGE
        String template = "<div tap:type=\"layout\" xmlns:tap=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"/>";

        // ACT
        TemplateEdit edit = RootContainer.toComponentElement(template);

        // ASSERT
        String converted = edit.applyTo(template);
        assertEquals("<tap:layout xmlns:tap=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"/>", converted);
    }

    @ParameterizedTest
    @ValueSource(
        strings = { //
                    "<div xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" t:id=\"layout\"/>",
                    "<div xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" class=\"a\"/>",
                    "<div xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" t:type=\"\"/>",
                    "<div xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" t:type=\"${type}\"/>",
                    "<t:layout xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" t:type=\"other\"/>",
                    "<div xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" t:type=\"layout\"><p>unfinished" })
    void turnsOnlyFinishedRootsWithTypeIntoComponentElements(String template) {
        // ACT
        TemplateEdit edit = RootContainer.toComponentElement(template);

        // ASSERT
        assertNull(edit);
    }

    @Test
    void keepsDeclarationsOnTheirOwnLines() {
        // ARRANGE
        String template = """
            <div
              class="container pt-3"
              xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd"
              xmlns:p="tapestry:parameter">
              <p>${title}</p>
            </div>
            """;

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("""
            <t:container
              xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd"
              xmlns:p="tapestry:parameter">
              <div
                class="container pt-3">
                <p>${title}</p>
              </div>
            </t:container>
            """, wrapped);
    }

    @Test
    void keepsPrologAndOtherNamespaces() {
        // ARRANGE
        String template = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- <div> -->
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:tap="https://tapestry.apache.org/schema/tapestry_5_4.xsd"
                  xmlns:lib="tapestry-library:lib" lang="en"><p>x</p><div/></html>
            """;

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("""
            <?xml version="1.0" encoding="UTF-8"?>
            <!-- <div> -->
            <tap:container xmlns:tap="https://tapestry.apache.org/schema/tapestry_5_4.xsd"
                  xmlns:lib="tapestry-library:lib">
                <html xmlns="http://www.w3.org/1999/xhtml" lang="en"><p>x</p><div/></html>
            </tap:container>
            """, wrapped);
    }

    @Test
    void declaresTapestryNamespaceIfMissing() {
        // ARRANGE
        String template = "<div class=\"box\"/>";

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("""
            <t:container xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd">
                <div class="box"/>
            </t:container>""", wrapped);
    }

    @Test
    void keepsTabsAndLineSeparators() {
        // ARRANGE
        String template =
            "<div xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\">\r\n\t<span/>\r\n</div>\r\n";

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("<t:container xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\">\r\n"
                     + "\t<div>\r\n"
                     + "\t\t<span/>\r\n"
                     + "\t</div>\r\n"
                     + "</t:container>\r\n",
                     wrapped);
    }

    @Test
    void ignoresInnerElementsWithTheRootName() {
        // ARRANGE
        String template = """
            <div xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd"><div></div><divider/></div>
            """;

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("""
            <t:container xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd">
                <div><div></div><divider/></div>
            </t:container>
            """, wrapped);
    }

    @Test
    void keepsWhitespaceThatRenders() {
        // ARRANGE
        String template = """
            <div xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd">
              <pre>
            line
              more
            </pre>
              <textarea>a
            b</textarea>
              <p title="a
            b">x</p>
              <![CDATA[
            raw]]>
            </div>
            """;

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("""
            <t:container xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd">
              <div>
                <pre>
            line
              more
            </pre>
                <textarea>a
            b</textarea>
                <p title="a
            b">x</p>
                <![CDATA[
            raw]]>
              </div>
            </t:container>
            """, wrapped);
    }

    @Test
    void ignoresEndTagsInCommentsAfterTheRoot() {
        // ARRANGE
        String template = """
            <div xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd">
                <p/>
            </div>
            <!-- old </div> -->
            """;

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("""
            <t:container xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd">
                <div>
                    <p/>
                </div>
            </t:container>
            <!-- old </div> -->
            """, wrapped);
    }

    @Test
    void takesIndentFromChildElementsNotAttributes() {
        // ARRANGE
        String template = """
            <html xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd"
                  lang="en">
              <body/>
            </html>
            """;

        // ACT
        String wrapped = wrap(template);

        // ASSERT
        assertEquals("""
            <t:container xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd">
              <html
                    lang="en">
                <body/>
              </html>
            </t:container>
            """, wrapped);
    }

    @ParameterizedTest
    @ValueSource(
        strings = { //
                    "<t:container xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"><div/></t:container>",
                    "<tap:container xmlns:tap=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"/>",
                    "<t:extend xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"><t:replace id=\"a\"/></t:extend>",
                    "<t:mylayout xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"><div/></t:mylayout>",
                    "<lib:frame xmlns:lib=\"tapestry-library:lib\"><div/></lib:frame>",
                    "<!-- nothing -->",
                    "<div><p>unfinished",
                    "<div class=\"a\"\n<p>x</p>",
                    "<div><br/\n<p>x</p></div>",
                    "" })
    void leavesContainersComponentsAndUnfinishedTemplatesAlone(String template) {
        // ACT
        TemplateEdit edit = RootContainer.wrap(template);

        // ASSERT
        assertNull(edit);
    }

    private static String wrap(String template) {
        TemplateEdit edit = RootContainer.wrap(template);
        return edit.applyTo(template);
    }
}
