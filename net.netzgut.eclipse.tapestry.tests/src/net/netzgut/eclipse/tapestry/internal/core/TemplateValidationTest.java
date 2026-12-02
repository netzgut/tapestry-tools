package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TemplateValidationTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
        # before | after   | change
        warning  | warning | NONE
        warning  | error   | SEVERITY
        error    | warning | SEVERITY
        warning  | ignore  | REMOVE
        error    | ignore  | REMOVE
        ignore   | warning | VALIDATE
        ignore   | error   | VALIDATE
        """)
    void validatesOnlyForChecksTurnedOn(String before, String after, TemplateValidation.SeverityChange expected) {
        // ACT
        TemplateValidation.SeverityChange change = TemplateValidation.SeverityChange.of(before, after);

        // ASSERT
        assertEquals(expected, change);
    }
}
