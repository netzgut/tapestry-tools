package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class TemplateValidatorTest {

    private static final String HEADER = """
        <html xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd" xmlns:p="tapestry:parameter">
        """;

    private static TestProject app;
    private static IFile       template;

    @BeforeAll
    static void createProject() throws CoreException {
        app = TestProject.create("validation");
        app.file("src/main/java/com/example/app/components/Table.java", """
            package com.example.app.components;
            import org.apache.tapestry5.annotations.Parameter;
            public class Table {
                @Parameter private String empty;
                @Parameter(required = true) private Iterable<?> source;
            }
            """);
        app.file("src/main/java/com/example/app/components/Box.java", """
            package com.example.app.components;
            import org.apache.tapestry5.annotations.Parameter;
            import org.apache.tapestry5.annotations.SupportsInformalParameters;
            @SupportsInformalParameters
            public class Box {
                @Parameter private String title;
            }
            """);
        app.file("src/main/java/com/example/app/components/PageLink.java", """
            package com.example.app.components;
            import org.apache.tapestry5.annotations.Parameter;
            public class PageLink {
                @Parameter(required = true, defaultPrefix = "literal") private String page;
            }
            """);
        app.file("src/main/java/com/example/app/components/Field.java", """
            package com.example.app.components;
            import org.apache.tapestry5.annotations.Parameter;
            public class Field {
                @Parameter(required = true, autoconnect = true) private Object value;
                @Parameter(required = true, value = "literal:Name") private String label;
                @Parameter(required = true) private Object translate;
                Object defaultTRANSLATE() { return null; }
            }
            """);
        app.file("src/main/java/com/example/app/base/AbstractLink.java", """
            package com.example.app.base;
            import org.apache.tapestry5.annotations.Parameter;
            public abstract class AbstractLink {
                @Parameter(required = true) private String page;
            }
            """);
        app.file("src/main/java/com/example/app/components/Link.java", """
            package com.example.app.components;
            import org.apache.tapestry5.annotations.Parameter;
            public class Link extends com.example.app.base.AbstractLink {
                @Parameter(required = true, name = "for") private String target;
                String defaultPage() { return "index"; }
            }
            """);
        app.file("src/main/java/com/example/app/mixins/Highlight.java", """
            package com.example.app.mixins;
            import org.apache.tapestry5.annotations.Parameter;
            public class Highlight {
                @Parameter private String color;
            }
            """);
        app.file("src/main/java/com/example/app/pages/Index.java", """
            package com.example.app.pages;
            import org.apache.tapestry5.annotations.Component;
            public class Index {
                @Component private Object grid;
                @Component(parameters = { "class=striped", "source=rows" }) private Object bound;
                void onActionFromLink() {}
            }
            """);
        app.file("src/main/resources/com/example/app/pages/Index.properties", "title=Welcome\n");
        app.file("src/main/webapp/WEB-INF/app.properties", "footer=Bye\n");
        template = app.file("src/main/resources/com/example/app/pages/Index.tml", "");
    }

    @AfterAll
    static void deleteProject() throws CoreException {
        app.close();
    }

    @Test
    void reportsUnknownComponentsMixinsAndPages() throws CoreException {
        // ACT
        List<String> reported = problems("""
            <t:tabel/>
            <div t:type="tabel"/>
            <t:table source="x" t:mixins="highlight, glow"/>
            <t:pagelink page="about"/> <t:pagelink page="index"/>
            <t:container><t:block id="b"/><t:body/></t:container>
            <!-- <t:commented/> -->
            <t:table t:type="${dynamic}"/>
            """);

        // ASSERT
        assertEquals(List.of("UNKNOWN_COMPONENT tabel",
                             "UNKNOWN_COMPONENT tabel",
                             "UNKNOWN_COMPONENT glow",
                             "UNKNOWN_PAGE about"),
                     reported);
    }

    @Test
    void reportsParametersTapestryIgnores() throws CoreException {
        // ACT
        List<String> reported = problems("""
            <t:table sorce="x" source="y" t:empty="e" t:id="list" xml:lang="en" highlight.color="red"/>
            <div t:type="table" class="striped"/>
            <t:table t:mixins="highlight" color="red"/>
            <t:box anything="goes"/>
            <t:table source="x" id="client"/>
            <t:box id="client"/>
            <t:table><p:empty/><p:head/></t:table>
            <t:box><p:anything/></t:box>
            """);

        // ASSERT
        assertEquals(List.of("UNKNOWN_PARAMETER sorce",
                             "UNKNOWN_PARAMETER class",
                             "UNKNOWN_PARAMETER id",
                             "UNKNOWN_PARAMETER head"),
                     reported);
    }

    @Test
    void offersFixesForIgnoredAttributesRootsAndMissingMessagesOnly() throws CoreException {
        // ARRANGE
        String content = HEADER + """
            <t:table sorce="x"><p:head/></t:table>
            ${message:missing}
            </html>
            """;
        Set<TemplateValidator.Check> checks = EnumSet.of(TemplateValidator.Check.UNKNOWN_PARAMETER,
                                                         TemplateValidator.Check.MISSING_MESSAGE,
                                                         TemplateValidator.Check.ROOT_NOT_CONTAINER);
        TemplateValidator validator = new TemplateValidator(app.javaProject, checks, new NullProgressMonitor());

        // ACT
        List<TemplateValidator.Problem> problems = validator.validate(template, content);

        // ASSERT
        List<TemplateValidator.Fix> fixes = problems.stream().map(TemplateValidator.Problem::fix).toList();
        List<TemplateValidator.Fix> expected = Arrays.asList(TemplateValidator.Fix.WRAP_IN_CONTAINER,
                                                             TemplateValidator.Fix.REMOVE_ATTRIBUTE,
                                                             null,
                                                             TemplateValidator.Fix.ADD_MESSAGE);
        assertEquals(expected, fixes);
    }

    @Test
    void reportsRequiredParametersWithoutBinding() throws CoreException {
        // ARRANGE
        String body = """
            <t:table/>
            <t:table source="x"/>
            <div t:type="table" t:source="x"/>
            <t:table><p:SOURCE>x</p:SOURCE></t:table>
            <t:table p:source="x"/>
            <t:table t:id="bound"/>
            <t:field/>
            <t:link/>
            """;
        Set<TemplateValidator.Check> checks = EnumSet.of(TemplateValidator.Check.MISSING_PARAMETER);

        // ACT
        List<String> reported = problems(body, checks);

        // ASSERT
        assertEquals(List.of("MISSING_PARAMETER t:table", "MISSING_PARAMETER t:link"), reported);
    }

    @Test
    void namesAllMissingRequiredParameters() throws CoreException {
        // ARRANGE
        String content = HEADER + "<t:link/>";
        Set<TemplateValidator.Check> checks = EnumSet.of(TemplateValidator.Check.MISSING_PARAMETER);
        TemplateValidator validator = new TemplateValidator(app.javaProject, checks, new NullProgressMonitor());

        // ACT
        List<TemplateValidator.Problem> problems = validator.validate(template, content);

        // ASSERT
        List<String> messages = problems.stream().map(TemplateValidator.Problem::message).toList();
        assertEquals(List.of("Component 'link' requires parameters 'for', 'page'"), messages);
    }

    @Test
    void reportsComponentAndBlockIdsUsedTwice() throws CoreException {
        // ARRANGE
        String body = """
            <t:table t:id="grid"/>
            <div t:id="Grid"/>
            <t:block id="grid"/>
            <t:block t:id="GRID"/>
            <t:remove><t:table t:id="grid"/></t:remove>
            <t:remove/>
            <t:table t:id="other" id="grid"/>
            <t:table t:id="third" id="third"/>
            <!-- <t:table t:id="grid"/> -->
            <p id="grid"/>
            """;
        Set<TemplateValidator.Check> checks = EnumSet.of(TemplateValidator.Check.DUPLICATE_ID);

        // ACT
        List<String> reported = problems(body, checks);

        // ASSERT
        assertEquals(List.of("DUPLICATE_ID Grid", "DUPLICATE_ID GRID"), reported);
    }

    @Test
    void namesTheLineOfTheFirstId() throws CoreException {
        // ARRANGE
        String content = HEADER + "<t:table t:id=\"grid\"/>\n<div t:id=\"grid\"/>";
        Set<TemplateValidator.Check> checks = EnumSet.of(TemplateValidator.Check.DUPLICATE_ID);
        TemplateValidator validator = new TemplateValidator(app.javaProject, checks, new NullProgressMonitor());

        // ACT
        List<TemplateValidator.Problem> problems = validator.validate(template, content);

        // ASSERT
        List<String> messages = problems.stream().map(TemplateValidator.Problem::message).toList();
        assertEquals(List.of("Component id 'grid' is already used on line 2; Tapestry fails to load the page"),
                     messages);
    }

    @Test
    void reportsRenderedCommentsWithFixInsideTheRootIfThePrefixIsDeclared() throws CoreException {
        // ARRANGE
        String declared = "<!-- license -->\n" + HEADER + "<!-- note --><t:remove><!-- kept --></t:remove></html>";
        String undeclared = "<div><!-- note --></div>";
        Set<TemplateValidator.Check> checks = EnumSet.of(TemplateValidator.Check.RENDERED_COMMENT);
        TemplateValidator validator = new TemplateValidator(app.javaProject, checks, new NullProgressMonitor());

        // ACT
        List<TemplateValidator.Problem> declaredProblems = validator.validate(template, declared);
        List<TemplateValidator.Problem> undeclaredProblems = validator.validate(template, undeclared);

        // ASSERT
        List<String> declaredTexts =
            declaredProblems.stream()
                            .map(problem -> declared.substring(problem.offset(), problem.offset() + problem.length()))
                            .toList();
        List<TemplateValidator.Fix> declaredFixes =
            declaredProblems.stream().map(TemplateValidator.Problem::fix).toList();
        assertEquals(List.of("<!--", "<!--"), declaredTexts, "the opener only: a comment can be too long for a marker");
        assertEquals(Arrays.asList(null, TemplateValidator.Fix.WRAP_IN_REMOVE), declaredFixes);
        assertEquals(null, undeclaredProblems.get(0).fix());
    }

    @Test
    void reportsMissingMessages() throws CoreException {
        // ACT
        List<String> reported = problems("""
            <h1>${message:title}</h1>
            <p title="message:subtitle">${message:FOOTER}</p>
            <!-- ${message:old} -->
            """);

        // ASSERT
        assertEquals(List.of("MISSING_MESSAGE subtitle"), reported);
    }

    @Test
    void reportsComponentIdsOnlyWhenAsked() throws CoreException {
        // ARRANGE
        String body = "<t:table t:id=\"grid\"/><t:actionlink t:id=\"link\"/><t:table t:id=\"other\"/>";
        Set<TemplateValidator.Check> withoutIdCheck = EnumSet.of(TemplateValidator.Check.UNKNOWN_PAGE);
        Set<TemplateValidator.Check> withIdCheck = EnumSet.of(TemplateValidator.Check.UNKNOWN_COMPONENT_ID);

        // ACT
        List<String> reportedWithoutIdCheck = problems(body, withoutIdCheck);
        List<String> reportedWithIdCheck = problems(body, withIdCheck);

        // ASSERT
        assertEquals(List.of(), reportedWithoutIdCheck);
        assertEquals(List.of("UNKNOWN_COMPONENT_ID other"), reportedWithIdCheck);
    }

    @Test
    void reportsHtmlRootsOnlyWhenAsked() throws CoreException {
        // ARRANGE
        String div = "<div xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" class=\"table\"/>";
        String component = "<t:layout xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"><div/></t:layout>";
        String typedElement = "<div xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" t:type=\"table\"/>";
        String idElement = "<div xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\" t:id=\"table\"/>";
        String container = "<t:container xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"/>";
        String unfinished = "<div><p>unfinished";
        String unfinishedRoot = "<div class=\"a\"\n<p>x</p>";
        Set<TemplateValidator.Check> withoutRootCheck = EnumSet.of(TemplateValidator.Check.UNKNOWN_COMPONENT);
        Set<TemplateValidator.Check> withRootCheck = EnumSet.of(TemplateValidator.Check.ROOT_NOT_CONTAINER);

        // ACT
        List<String> reportedWithoutRootCheck = templateProblems(div, withoutRootCheck);
        List<String> reportedWithRootCheck = templateProblems(div, withRootCheck);
        List<String> reportedForComponent = templateProblems(component, withRootCheck);
        List<String> reportedForTypedElement = templateProblems(typedElement, withRootCheck);
        List<String> reportedForIdElement = templateProblems(idElement, withRootCheck);
        List<String> reportedForContainer = templateProblems(container, withRootCheck);
        List<String> reportedForUnfinished = templateProblems(unfinished, withRootCheck);
        List<String> reportedForUnfinishedRoot = templateProblems(unfinishedRoot, withRootCheck);

        // ASSERT
        assertEquals(List.of(), reportedWithoutRootCheck);
        assertEquals(List.of("ROOT_NOT_CONTAINER div"), reportedWithRootCheck);
        assertEquals(List.of(), reportedForComponent);
        assertEquals(List.of("ROOT_NOT_CONTAINER div"), reportedForTypedElement);
        assertEquals(List.of("ROOT_NOT_CONTAINER div"), reportedForIdElement);
        List<TemplateValidator.Problem> typedProblems = validateTemplate(typedElement, withRootCheck);
        List<TemplateValidator.Problem> idProblems = validateTemplate(idElement, withRootCheck);
        assertEquals(List.of(TemplateValidator.Fix.WRAP_IN_CONTAINER, TemplateValidator.Fix.CONVERT_TO_ELEMENT),
                     typedProblems.get(0).fixes());
        assertEquals(List.of(TemplateValidator.Fix.WRAP_IN_CONTAINER), idProblems.get(0).fixes());
        assertEquals(List.of(), reportedForContainer);
        assertEquals(List.of(), reportedForUnfinished);
        assertEquals(List.of(), reportedForUnfinishedRoot);
    }

    private static List<String> problems(String body) throws CoreException {
        EnumSet<TemplateValidator.Check> testedAlone = EnumSet.of(TemplateValidator.Check.UNKNOWN_COMPONENT_ID,
                                                                  TemplateValidator.Check.MISSING_PARAMETER,
                                                                  TemplateValidator.Check.DUPLICATE_ID,
                                                                  TemplateValidator.Check.RENDERED_COMMENT,
                                                                  TemplateValidator.Check.ROOT_NOT_CONTAINER,
                                                                  TemplateValidator.Check.UNKNOWN_PROPERTY);
        EnumSet<TemplateValidator.Check> checks = EnumSet.complementOf(testedAlone);
        return problems(body, checks);
    }

    private static List<String> problems(String body, Set<TemplateValidator.Check> checks) throws CoreException {
        return templateProblems(HEADER + body, checks);
    }

    private static List<TemplateValidator.Problem> validateTemplate(String content,
                                                                    Set<TemplateValidator.Check> checks) throws CoreException {
        TemplateValidator validator = new TemplateValidator(app.javaProject, checks, new NullProgressMonitor());
        return validator.validate(template, content);
    }

    private static List<String> templateProblems(String content,
                                                 Set<TemplateValidator.Check> checks) throws CoreException {
        return new TemplateValidator(app.javaProject,
                                     checks,
                                     new NullProgressMonitor()).validate(template, content).stream()
                                                               .map(problem -> problem.check()
                                                                               + " "
                                                                               + content.substring(problem.offset(),
                                                                                                   problem.offset()
                                                                                                                     + problem.length()))
                                                               .toList();
    }
}
