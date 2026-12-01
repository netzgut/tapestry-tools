package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AttributeRemovalTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        # TEMPLATE                                        | NAME     | EXPECTED
        <t:grid sorce="x" source="y"/>                    | sorce    | <t:grid source="y"/>
        <t:grid source="y" sorce="x"/>                    | sorce    | <t:grid source="y"/>
        <div t:type="grid" class="a b" t:id="g"></div>    | class    | <div t:type="grid" t:id="g"></div>
        <t:grid t:sorce="x">                              | sorce    | <t:grid>
        <t:grid title="a > b" sorce="x">                  | sorce    | <t:grid title="a > b">
        """)
    void removesTheAttributeAndTheWhitespaceBeforeIt(String template, String name, String expected) {
        // ARRANGE
        int offset = template.indexOf(name + "=");

        // ACT
        TemplateEdit edit = AttributeRemoval.remove(template, offset, name);

        // ASSERT
        String result = edit.applyTo(template);
        assertEquals(expected, result);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        # TEMPLATE                   | OFFSET | NAME
        <t:grid sorce="x"/>          | 9      | sorce
        <t:grid class="x"/>          | 8      | sorce
        <t:grid source="x"/>         | 8      | sorce
        <t:grid/> sorce="x"          | 10     | sorce
        <t:grid sorce="x"/>          | 40     | sorce
        """)
    void leavesTemplatesThatChangedAlone(String template, int offset, String name) {
        // ACT
        TemplateEdit edit = AttributeRemoval.remove(template, offset, name);

        // ASSERT
        assertNull(edit);
    }
}
