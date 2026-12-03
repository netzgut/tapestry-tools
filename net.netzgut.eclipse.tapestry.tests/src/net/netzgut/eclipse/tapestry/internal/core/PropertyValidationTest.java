package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PropertyValidationTest {

    private static final String HEADER = """
        <t:container xmlns:t="http://tapestry.apache.org/schema/tapestry_5_4.xsd" xmlns:p="tapestry:parameter">
        """;

    private static TestProject app;

    @BeforeAll
    static void createProject() throws CoreException {
        app = TestProject.create("properties");
        app.addJre();
        app.file("src/main/java/com/example/app/model/User.java", """
            package com.example.app.model;
            import java.util.List;
            public class User {
                private String name;
                public Address address;
                public String getName() { return name; }
                public boolean isActive() { return true; }
                public List<String> getTags() { return null; }
                public String format(String pattern) { return pattern; }
                public String nick(int length) { return null; }
                public Address nick() { return null; }
                public String pick(String key) { return key; }
                public Address pick(int index) { return null; }
            }
            """);
        app.file("src/main/java/com/example/app/model/Address.java", """
            package com.example.app.model;
            public record Address(String city) {
                public String label() { return city; }
            }
            """);
        app.file("src/main/java/com/example/app/components/Show.java", """
            package com.example.app.components;
            import org.apache.tapestry5.annotations.Parameter;
            public class Show {
                @Parameter private boolean test;
                @Parameter(defaultPrefix = BindingConstants.LITERAL) private String label;
            }
            """);
        app.file("src/main/java/com/example/app/pages/Profile.java", """
            package com.example.app.pages;
            import org.apache.tapestry5.annotations.Property;
            import com.example.app.model.User;
            public class Profile {
                @Property private User user;
                private Object anything;
                private com.example.missing.Gone gone;
                public <T> T getGeneric() { return null; }
            }
            """);
        app.file("src/main/java/com/example/app/pages/Base.java", """
            package com.example.app.pages;
            public class Base {
            }
            """);
        app.file("src/main/java/com/example/app/pages/Child.java", """
            package com.example.app.pages;
            public class Child extends Base {
                public String getOnlyInChild() { return ""; }
            }
            """);
        app.file("src/main/java/com/example/app/pages/Broken.java", """
            package com.example.app.pages;
            public class Broken extends com.example.missing.Parent {
            }
            """);
    }

    @AfterAll
    static void deleteProject() throws CoreException {
        app.close();
    }

    @Test
    void reportsWhatTapestryCannotResolve() throws CoreException {
        // ARRANGE
        String body = """
            ${user.name} ${user.nmae} ${usr.name} ${user.active} ${this.user.name}
            ${user.address.city} ${user.address.city()} ${user.address.label()} ${user.address.label}
            ${user.tags.size()} ${user.tags.size} ${user.class.simpleName} ${user.toString()}
            ${user.format('x')} ${user.fromat('x')} ${user.format(usr)}
            ${user.nick().city} ${user.nick(3).length()} ${user.format()} ${user.pick(1).whatever}
            ${anything.whatever}
            <t:show test="user.actve" label="no.expression" p:test="user.active"/>
            <t:show label="prop:usr"/>
            """;

        // ACT
        List<String> reported = problems("Profile", body);

        // ASSERT
        assertEquals(List.of("nmae", "usr", "label", "size", "fromat", "usr", "format", "whatever", "actve", "usr"),
                     reported);
    }

    @Test
    void staysSilentWhereTypesAreUnknown() throws CoreException {
        // ARRANGE
        String body = """
            ${generic.whatever} ${gone.whatever}
            ${message:title} <!-- ${old} --> <t:remove>${removed}</t:remove>
            """;

        // ACT
        List<String> reported = problems("Profile", body);

        // ASSERT
        assertEquals(List.of(), reported);
    }

    @Test
    void staysSilentForClassesWithSubclassesOrUnresolvedSupertypes() throws CoreException {
        // ACT
        List<String> base = problems("Base", "${onlyInChild}");
        List<String> broken = problems("Broken", "${inherited}");

        // ASSERT
        assertEquals(List.of(), base, "a subclass renders the template with its own properties");
        assertEquals(List.of(), broken);
    }

    @Test
    void namesTypeAndKindOfTheFailure() throws CoreException {
        // ARRANGE
        String body = "${user.nmae} ${user.address.label} ${user.fromat('x')} ${user.format()}";

        // ACT
        List<TemplateValidator.Problem> problems = validate("Profile", body);

        // ASSERT
        List<String> messages = problems.stream().map(TemplateValidator.Problem::message).toList();
        assertEquals(List.of("User has no property 'nmae'; Tapestry fails to load the page",
                             "'label' is a method of Address; Tapestry calls it only as label()",
                             "User has no method 'fromat()'; Tapestry fails to load the page",
                             "User has no method 'format()' with 0 arguments; Tapestry fails to load the page"),
                     messages);
    }

    private static List<String> problems(String page, String body) throws CoreException {
        String content = HEADER + body + "</t:container>";
        List<TemplateValidator.Problem> problems = validate(page, body);
        return problems.stream()
                       .map(problem -> content.substring(problem.offset(), problem.offset() + problem.length()))
                       .toList();
    }

    private static List<TemplateValidator.Problem> validate(String page, String body) throws CoreException {
        String content = HEADER + body + "</t:container>";
        String path = "src/main/resources/com/example/app/pages/" + page + ".tml";
        IFile template = app.file(path);
        if (!template.exists()) {
            template = app.file(path, "");
        }

        Set<TemplateValidator.Check> checks = EnumSet.of(TemplateValidator.Check.UNKNOWN_PROPERTY);
        TemplateValidator validator = new TemplateValidator(app.javaProject, checks, new NullProgressMonitor());
        return validator.validate(template, content);
    }
}
