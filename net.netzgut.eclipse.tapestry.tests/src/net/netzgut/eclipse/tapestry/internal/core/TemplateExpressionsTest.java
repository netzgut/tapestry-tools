package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TemplateExpressionsTest {

    private static final String NAMESPACES =
        "xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" " + "xmlns:p=\"tapestry:parameter\"";

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
        # template                                                       | expressions
        <p>${user.name}</p>                                              | user.name
        <p>${ prop:user.name }</p>                                       | user.name
        ${message:title} ${literal:x} ${custom:y}                        |
        <!-- ${old} --><t:remove>${gone}<p>${gone}</p></t:remove>${kept} | kept
        <t:remove/>${kept}                                               | kept
        <div class="a"<t:remove>${gone}</t:remove>${kept}                | kept
        <![CDATA[ ${raw} ]]><?pi ${pi} ?>${kept}                         | kept
        <p title="${a} and ${b}">${'}'} ${ {'k': v} }</p>                | a, b, '}', {'k': v}
        ${a ${b}                                                         | b
        <t:show test="x" t:id="s" else="prop:y" label="${z}"/>           | x@show/test, y, z
        <div title="x" class="prop:y"/>                                  |
        <t:show t:mixins="m" m.color="x" t:type="show" test="y"/>        | y@show/test
        """)
    void findsExpressionsTapestryEvaluates(String template, String expected) {
        // ACT
        List<TemplateExpressions.Expression> expressions = TemplateExpressions.find(template);

        // ASSERT
        assertEquals(blankIfNull(expected), format(expressions));
    }

    @Test
    void findsParametersInAnyNamespaceAndSkipsDeclarations() {
        // ARRANGE
        String template = "<t:container " + NAMESPACES + "><t:if p:test=\"user.active\"/></t:container>";

        // ACT
        List<TemplateExpressions.Expression> expressions = TemplateExpressions.find(template);

        // ASSERT
        assertEquals("user.active@if/test", format(expressions));
    }

    @Test
    void endsExpansionsAtTheEndOfTheLine() {
        // ARRANGE
        String template = "<p>${user.\nname}</p>";

        // ACT
        List<TemplateExpressions.Expression> expressions = TemplateExpressions.find(template);

        // ASSERT
        assertEquals(List.of(), expressions);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
        # expression                         | chains
        user.name                            | user.name
        user?.address.city                   | user.address.city
        this.user                            | user
        this                                 |
        null                                 |
        TRUE                                 |
        !user.active                         | user.active
        1..10                                |
        1.5                                  |
        items.size()                         | items.size(0)
        items.size( )                        | items.size(0)
        format(user.name, 'a.b(c)', 1.5)     | user.name; format(3)
        `f('a,b', [1, 2], {'k': 1, 'j': 2})` | f(3)
        foo.bar(baz(qux)).x                  | qux; baz(1); foo.bar(1).x
        [a, b.c]                             | a; b.c
        {'k': v.w}                           | v.w
        from..to                             | from; to
        format(x                             |
        """)
    void splitsExpressionsIntoChains(String text, String expected) {
        // ARRANGE
        TemplateExpressions.Expression expression = new TemplateExpressions.Expression(0, text, null, null);

        // ACT
        List<List<TemplateExpressions.Segment>> chains = TemplateExpressions.chains(expression);

        // ASSERT
        List<String> formatted = new ArrayList<>();
        for (List<TemplateExpressions.Segment> chain : chains) {
            List<String> segments = new ArrayList<>();
            for (TemplateExpressions.Segment segment : chain) {
                String call = "";
                if (segment.call()) {
                    call = "(" + segment.arguments() + ")";
                }

                segments.add(segment.name() + call);
            }

            formatted.add(String.join(".", segments));
        }

        assertEquals(blankIfNull(expected), String.join("; ", formatted));
    }

    @Test
    void locatesSegmentsInTheTemplate() {
        // ARRANGE
        String template = "<p>${ prop:user?.nmae }</p>";
        TemplateExpressions.Expression expression = TemplateExpressions.find(template).get(0);

        // ACT
        List<List<TemplateExpressions.Segment>> chains = TemplateExpressions.chains(expression);

        // ASSERT
        TemplateExpressions.Segment name = chains.get(0).get(1);
        assertEquals("nmae", template.substring(name.offset(), name.offset() + name.name().length()));
    }

    private static String format(List<TemplateExpressions.Expression> expressions) {
        List<String> formatted = new ArrayList<>();
        for (TemplateExpressions.Expression expression : expressions) {
            String parameter = "";
            if (expression.parameter() != null) {
                parameter = "@" + expression.component() + "/" + expression.parameter();
            }

            formatted.add(expression.text() + parameter);
        }

        return String.join(", ", formatted);
    }

    private static String blankIfNull(String value) {
        if (value == null) {
            return "";
        }

        return value;
    }
}
