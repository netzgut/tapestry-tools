package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import net.netzgut.eclipse.tapestry.internal.core.TemplateReference.Kind;

class TemplateReferenceTest {

    private static final String TEMPLATE = """
        <html xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd"
              xmlns:p="tapestry:parameter" xmlns:fr="tapestry-library:frpc2">
          <t:layout.header title="x"/>
          <t:form t:id="loginForm"><t:submit id="go"/></t:form>
          <input t:type="textfield" t:id="city" t:mixins="autocomplete, zoneUpdater::before:x"/>
          <t:pagelink page="admin/Index">Admin</t:pagelink>
          <a t:type="pagelink" page="prop:target">dynamic</a>
          <fr:bar/>
          <h1>${message:page-title}</h1><t:label title="message:form.label"/> <span>errormessage:nope</span>
          <p:body>text with t:id="notAnId"</p:body>
          <!-- <t:commented t:id="hidden"/> -->
        </html>
        """;

    @Test
    void findsComponentTypes() {
        // ACT & ASSERT
        assertReference(Kind.COMPONENT, "layout/header", "layout.header");
        assertReference(Kind.COMPONENT, "form", "form t:id");
        assertReference(Kind.COMPONENT, "textfield", "textfield");
        assertReference(Kind.COMPONENT, "frpc2/bar", "bar/>");

        // ARRANGE
        // closing tag
        int closingTagPosition = TEMPLATE.indexOf("form>") + 1;

        // ACT
        TemplateReference closingTag = TemplateReference.at(TEMPLATE, closingTagPosition);

        // ASSERT
        assertEquals("form", closingTag.value());
    }

    @Test
    void findsMixinsIdsAndPages() {
        // ACT & ASSERT
        assertReference(Kind.MIXIN, "autocomplete", "autocomplete");
        assertReference(Kind.MIXIN, "zoneUpdater", "zoneUpdater");
        assertReference(Kind.COMPONENT_ID, "loginForm", "loginForm");
        assertReference(Kind.PAGE, "admin/Index", "admin/Index");
    }

    @Test
    void findsMessageKeysInExpansionsAndAttributes() {
        // ACT & ASSERT
        assertReference(Kind.MESSAGE, "page-title", "page-title");
        assertReference(Kind.MESSAGE, "form.label", "form.label");
        assertNull(at("nope"));
    }

    @ParameterizedTest
    @ValueSource(
        strings = { "target", //
                    "go\"",
                    "notAnId",
                    "body>",
                    "commented",
                    "Admin<" })
    void ignoresBindingsTextStructureAndComments(String textAtCursor) {
        // ACT
        TemplateReference result = at(textAtCursor);

        // ASSERT
        assertNull(result);
    }

    @Test
    void reportsPreciseRegions() {
        // ACT
        TemplateReference mixin = at("zoneUpdater");

        // ASSERT
        String region = TEMPLATE.substring(mixin.offset(), mixin.offset() + mixin.length());
        assertEquals("zoneUpdater", region);
    }

    @Test
    void listsComponentIds() {
        // ACT
        List<String> ids = TemplateReference.componentIds(TEMPLATE).stream().map(TemplateReference::value).toList();

        // ASSERT
        assertEquals(List.of("loginForm", "city"), ids, "a plain id is a parameter, as in Tapestry");
    }

    @Test
    void toleratesUnfinishedTags() {
        // ARRANGE
        String editing =
            "<html xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"><t:grid t:id=\"items\" sou";
        int position = editing.indexOf("grid");

        // ACT
        TemplateReference reference = TemplateReference.at(editing, position);

        // ASSERT
        assertEquals("grid", reference.value());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        # NAMESPACE URI                                       | IS TAPESTRY NAMESPACE
        http://tapestry.apache.org/schema/tapestry_5_4.xsd    | true
        https://tapestry.apache.org/schema/tapestry_5_0_0.xsd | true
        http://tapestry.apache.org/schema/tapestry_4.xsd      | false
        tapestry:parameter                                    | false
        ''                                                    | false
        """)
    void recognizesTapestryNamespacesOfAnySchemaVersion(String uri, boolean isTapestryNamespace) {
        // ACT
        boolean result = TemplateReference.isTapestryNamespace(uri);

        // ASSERT
        assertEquals(isTapestryNamespace, result);
    }

    @Test
    void walksTagsSkippingComments() {
        // ARRANGE
        String template = "<a><!-- <b> --><c/>text<!-- unclosed <d>";
        List<Integer> starts = new ArrayList<>();

        // ACT
        for (int start = TemplateReference.nextTag(template, 0); start >= 0; start =
            TemplateReference.nextTag(template, start + 1)) {
            starts.add(start);
        }

        // ASSERT
        assertEquals(List.of(0, 15), starts);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        quoteCharacter = '`',
        value = { //
                  "<a b='x' c = \"y\" d>       | b=x@6 c=y@14",
                  "`<a\tb\n='x'/>` | b=x@7",
                  "<a b=\"x>y\" c='z'>         | b=x>y@6 c=z@14",
                  "<a b=c d='e'>               | d=e@10",
                  "<a:b.c-d e:f.g='1'>         | e:f.g=1@16",
                  "<a ä='x' b='y'>             | b=y@12",
                  "<a b=\"x\"c='y'>            | b=x@6 c=y@11",
                  "<a b=\"x'y\" c='x\"y'>      | b=x'y@6 c=x\"y@14",
                  "<a b==\"x\">                | ``",
                  "<a b\u00A0='x'>             | ``",
                  "<a b=\"x                    | ``",
                  "</a b='x'>                  | b=x@7" })
    void parsesQuotedAttributesAndSkipsTheRest(String text, String expected) {
        // ACT
        TemplateReference.Tag tag = TemplateReference.Tag.parse(text, 0);

        // ASSERT
        List<String> attributes = new ArrayList<>();
        for (TemplateReference.Attribute attribute : tag.attributes()) {
            attributes.add(attribute.name() + "=" + attribute.value() + "@" + attribute.valueOffset());
        }

        assertEquals(expected, String.join(" ", attributes));
    }

    @ParameterizedTest
    @ValueSource(strings = { "<!-- x -->", "<?xml a='b'?>", "<!DOCTYPE html>", "< a>", "<ä>", "<", "</" })
    void parsesNoTagWithoutAName(String text) {
        // ACT
        TemplateReference.Tag tag = TemplateReference.Tag.parse(text, 0);

        // ASSERT
        assertNull(tag);
    }

    @Test
    void listsParsableTagsOutsideCommentsWithTheirStart() {
        // ARRANGE
        String template = "<a><!-- <b> --><c/>x < y<!DOCTYPE><d title='<e>'></d></a>";

        // ACT
        List<TemplateReference.TagAt> tags = TemplateReference.tags(template);

        // ASSERT
        List<String> found = new ArrayList<>();
        for (TemplateReference.TagAt tagAt : tags) {
            String slash = "";
            if (tagAt.endTag()) {
                slash = "/";
            }

            found.add(tagAt.start() + slash + tagAt.tag().name());
        }

        // <e> inside the value is listed, as nextTag walks to every <
        assertEquals(List.of("0a", "15c", "34d", "44e", "49/d", "53/a"), found);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        quoteCharacter = '`',
        value = { //
                  "<t:layout.header title='x'>                  | layout/header",
                  "<fr:bar/>                                    | frpc2/bar",
                  "<div t:type=' grid ' t:id='g'>               | grid",
                  "<div t:TYPE='grid'>                          | grid",
                  "<t:grid t:type='other'>                      | grid",
                  "<div t:type=''>                              | ``",
                  "<div type='grid' p:type='x' t:x:type='y'>    | ",
                  "<t:block t:type='grid'>                      | grid",
                  "<t:container>                                | ",
                  "<p:body>                                     | ",
                  "<div>                                        | " })
    void findsTheComponentLikeTheFirstComponentReference(String text, String expected) {
        // ARRANGE
        String tagText = text.replace('\'', '"');
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(TEMPLATE);
        TemplateReference.Tag tag = TemplateReference.Tag.parse(tagText, 0);

        // ACT
        String component = TemplateReference.component(tag, namespaces);

        // ASSERT
        String firstComponent = null;
        for (TemplateReference reference : TemplateReference.references(tag, namespaces, false)) {
            if (reference.kind() == Kind.COMPONENT && firstComponent == null) {
                firstComponent = reference.value();
            }
        }

        assertEquals(expected, component);
        assertEquals(firstComponent, component);
    }

    private static void assertReference(Kind kind, String value, String textAtCursor) {
        TemplateReference reference = at(textAtCursor);
        Kind actualKind = null;
        if (reference != null) {
            actualKind = reference.kind();
        }

        assertEquals(kind, actualKind, textAtCursor);
        assertEquals(value, reference.value());
    }

    private static TemplateReference at(String textAtCursor) {
        int position = TEMPLATE.indexOf(textAtCursor);
        if (position < 0) {
            throw new IllegalArgumentException(textAtCursor);
        }
        return TemplateReference.at(TEMPLATE, position + 1);
    }
}
