package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RenderedCommentsTest {

    private static final String NAMESPACE = "http://tapestry.apache.org/schema/tapestry_5_4.xsd";

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        # template                                                                    | rendered
        <div><!-- a --><t:remove><!-- b --><p><!-- c --></p></t:remove><!-- d --></div> | <!-- a -->;<!-- d -->
        <!-- license --><div/>                                                         | <!-- license -->
        <t:extend><!-- e --><t:replace id="x"><!-- f --></t:replace></t:extend>        | <!-- f -->
        <div><!--[if IE]><p/><![endif]--><!--<![endif]--></div>                        | ''
        <div><![CDATA[<!-- g -->]]><p title="<!-- h -->"/></div>                       | ''
        <div><t:remove/><!-- i --></div>                                               | <!-- i -->
        <div><!-- j                                                                    | ''
        """)
    void findsCommentsTapestryRenders(String template, String rendered) {
        // ACT
        List<RenderedComments.Comment> comments = RenderedComments.find(template);

        // ASSERT
        List<String> texts =
            comments.stream().map(comment -> template.substring(comment.offset(), comment.offset() + comment.length()))
                    .toList();
        List<String> expected = List.of();
        if (!rendered.isEmpty()) {
            expected = List.of(rendered.split(";"));
        }

        assertEquals(expected, texts);
    }

    @Test
    void knowsWhichCommentsAreInsideTheRootElement() {
        // ARRANGE
        String template = "<!-- before --><div><!-- in --><br/></div><!-- after -->";

        // ACT
        List<RenderedComments.Comment> comments = RenderedComments.find(template);

        // ASSERT
        List<Boolean> insideRoot = comments.stream().map(RenderedComments.Comment::insideRoot).toList();
        assertEquals(List.of(false, true, false), insideRoot);
    }

    @Test
    void wrapsCommentWithTheDeclaredPrefix() {
        // ARRANGE
        String template = "<div xmlns:tap=\"" + NAMESPACE + "\"><!-- note --></div>";
        int offset = template.indexOf("<!--");

        // ACT
        TemplateEdit edit = RenderedComments.wrap(template, offset);

        // ASSERT
        String wrapped = edit.applyTo(template);
        assertEquals("<div xmlns:tap=\"" + NAMESPACE + "\"><tap:remove><!-- note --></tap:remove></div>", wrapped);
    }

    @Test
    void wrapsCommentOnItsOwnLinesWithTagsOnLinesOfTheirOwn() {
        // ARRANGE
        String template = "<div xmlns:t=\""
                          + NAMESPACE
                          + "\">\r\n"
                          + "\t  <!-- first line\r\n"
                          + "\t       second line -->\t\r\n"
                          + "</div>";
        int offset = template.indexOf("<!--");

        // ACT
        TemplateEdit edit = RenderedComments.wrap(template, offset);

        // ASSERT
        String wrapped = edit.applyTo(template);
        assertEquals("<div xmlns:t=\""
                     + NAMESPACE
                     + "\">\r\n"
                     + "\t  <t:remove>\r\n"
                     + "\t  <!-- first line\r\n"
                     + "\t       second line -->\r\n"
                     + "\t  </t:remove>\t\r\n"
                     + "</div>",
                     wrapped);
    }

    @Test
    void wrapsCommentInlineIfTheLineHoldsMore() {
        // ARRANGE
        String template = "<div xmlns:t=\"" + NAMESPACE + "\">\n  <p/><!-- note -->\n</div>";
        int offset = template.indexOf("<!--");

        // ACT
        TemplateEdit edit = RenderedComments.wrap(template, offset);

        // ASSERT
        String wrapped = edit.applyTo(template);
        assertEquals("<div xmlns:t=\"" + NAMESPACE + "\">\n  <p/><t:remove><!-- note --></t:remove>\n</div>", wrapped);
    }

    @Test
    void leavesChangedUndeclaredAndOutsideCommentsAlone() {
        // ARRANGE
        String declared = "<!-- license --><div xmlns:t=\"" + NAMESPACE + "\"><!-- note --></div>";
        String undeclared = "<div><!-- note --></div>";
        String declaredElsewhere = "<div><section xmlns:t=\"" + NAMESPACE + "\"><t:if/></section><!-- note --></div>";
        int noComment = declared.indexOf("<div");
        int beforeRoot = declared.indexOf("<!-- license");
        int undeclaredOffset = undeclared.indexOf("<!--");
        int outOfScopeOffset = declaredElsewhere.indexOf("<!--");

        // ACT
        TemplateEdit changed = RenderedComments.wrap(declared, noComment);
        TemplateEdit outsideRoot = RenderedComments.wrap(declared, beforeRoot);
        TemplateEdit withoutPrefix = RenderedComments.wrap(undeclared, undeclaredOffset);
        TemplateEdit outOfScope = RenderedComments.wrap(declaredElsewhere, outOfScopeOffset);

        // ASSERT
        assertNull(changed);
        assertNull(outsideRoot, "a <t:remove> before the root element would be a second root element");
        assertNull(withoutPrefix);
        assertNull(outOfScope, "the prefix is declared on a sibling element only");
    }
}
