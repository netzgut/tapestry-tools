package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ParameterReferenceTest {

    private static final String HEADER =
        "<t:container xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" xmlns:p=\"tapestry:parameter\">";

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        delimiter = '|',
        value = { //
                  "<t:grid><p:empty/></t:grid>                                     | grid.empty",
                  "<div t:type='grid'><div><p:empty>x</p:empty></div></div>        | grid.empty",
                  "<t:grid><t:zone><p:else/></t:zone><p:empty/></t:grid>           | zone.else grid.empty",
                  "<t:grid/><p:empty/>                                             | ''",
                  "<t:grid></t:grid><p:empty/>                                     | ''",
                  "<t:grid><div><span></div><p:empty/></t:grid>                    | grid.empty",
                  "<t:grid></span><p:empty/></t:grid>                              | grid.empty",
                  "<t:grid><p:empty><t:if><p:else/></t:if></p:empty></t:grid>      | grid.empty if.else" })
    void findsBlocksOfTheInnermostEnclosingComponent(String body, String expected) {
        // ARRANGE
        String template = HEADER + body.replace('\'', '"') + "</t:container>";
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(template);
        List<TemplateReference.TagAt> tags = TemplateReference.tags(template);

        // ACT
        List<ParameterReference.Block> blocks = ParameterReference.blocks(template, tags, namespaces);

        // ASSERT
        List<String> found = new ArrayList<>();
        for (ParameterReference.Block block : blocks) {
            ParameterReference parameter = block.parameter();
            found.add(parameter.component() + "." + parameter.name());
        }

        assertEquals(expected, String.join(" ", found));
    }
}
