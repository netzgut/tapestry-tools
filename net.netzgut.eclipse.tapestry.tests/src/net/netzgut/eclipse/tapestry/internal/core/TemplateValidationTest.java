package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.EnumSet;
import java.util.Set;

import org.junit.jupiter.api.Test;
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

    @Test
    void keepsValidatingCheckTurnedOnAndThenChanged() {
        // ARRANGE
        TemplateValidator.Check check = TemplateValidator.Check.ROOT_NOT_CONTAINER;
        Set<TemplateValidator.Check> checks = EnumSet.noneOf(TemplateValidator.Check.class);
        Set<TemplateValidator.Check> markers = EnumSet.noneOf(TemplateValidator.Check.class);
        TemplateValidation.schedule(TemplateValidation.SeverityChange.VALIDATE, check, checks, markers);

        // ACT
        TemplateValidation.schedule(TemplateValidation.SeverityChange.SEVERITY, check, checks, markers);

        // ASSERT
        assertEquals(Set.of(check), checks);
        assertEquals(Set.of(), markers);
    }

    @Test
    void stopsValidatingCheckTurnedOnAndThenOff() {
        // ARRANGE
        TemplateValidator.Check check = TemplateValidator.Check.ROOT_NOT_CONTAINER;
        Set<TemplateValidator.Check> checks = EnumSet.noneOf(TemplateValidator.Check.class);
        Set<TemplateValidator.Check> markers = EnumSet.noneOf(TemplateValidator.Check.class);
        TemplateValidation.schedule(TemplateValidation.SeverityChange.VALIDATE, check, checks, markers);

        // ACT
        TemplateValidation.schedule(TemplateValidation.SeverityChange.REMOVE, check, checks, markers);

        // ASSERT
        assertEquals(Set.of(), checks);
        assertEquals(Set.of(check), markers);
    }
}
