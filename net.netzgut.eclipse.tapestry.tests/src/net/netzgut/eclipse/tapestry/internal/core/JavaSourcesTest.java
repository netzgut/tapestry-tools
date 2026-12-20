package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.stream.Stream;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class JavaSourcesTest {

    private static TestProject app;

    @BeforeAll
    static void createProject() throws CoreException {
        app = TestProject.create("javasources");
        app.addJre();
        app.file("src/main/java/com/example/app/model/User.java", """
            package com.example.app.model;
            public class User {}
            """);
        app.file("src/main/java/com/example/app/model/Index.java", """
            package com.example.app.model;
            public class Index {}
            """);
        app.file("src/main/java/com/example/app/pages/Index.java", """
            package com.example.app.pages;
            public class Index {}
            """);
        app.file("src/main/java/com/example/app/util/Holder.java", """
            package com.example.app.util;
            public class Holder { public static class Nested {} }
            """);
        app.file("src/main/java/com/example/app/pages/Profile.java", """
            package com.example.app.pages;
            import java.util.List;
            import java.util.Map;
            import com.example.app.model.*;
            import static com.example.app.util.Holder.Nested;
            public class Profile {
                class Row {}
                static class Box { class Inner {} }
            }
            """);
        app.file("src/main/java/com/example/app/pages/Statics.java", """
            package com.example.app.pages;
            import com.example.app.model.*;
            import static com.example.app.util.Holder.*;
            public class Statics {}
            """);
    }

    @AfterAll
    static void deleteProject() throws CoreException {
        app.close();
    }

    /// Context type, name, the type it refers to ("-" when JDT has to decide).
    static Stream<Arguments> names() {
        return Stream.of(Arguments.of("com.example.app.pages.Profile", "List", "java.util.List"),
                         Arguments.of("com.example.app.pages.Profile", "Map.Entry", "java.util.Map.Entry"),
                         Arguments.of("com.example.app.pages.Profile", "java.util.Set", "java.util.Set"),
                         Arguments.of("com.example.app.pages.Profile", "String", "java.lang.String"),
                         Arguments.of("com.example.app.pages.Profile", "User", "com.example.app.model.User"),
                         // the package before on-demand imports
                         Arguments.of("com.example.app.pages.Profile", "Index", "com.example.app.pages.Index"),
                         Arguments.of("com.example.app.pages.Profile", "Profile", "com.example.app.pages.Profile"),
                         Arguments.of("com.example.app.pages.Profile", "Row", "com.example.app.pages.Profile.Row"),
                         Arguments.of("com.example.app.pages.Profile", "Box.Inner", "com.example.app.pages.Profile.Box.Inner"),
                         // a member type of an enclosing type
                         Arguments.of("com.example.app.pages.Profile.Box", "Row", "com.example.app.pages.Profile.Row"),
                         Arguments.of("com.example.app.pages.Profile", "Nested", "-"), // static import
                         Arguments.of("com.example.app.pages.Profile", "Missing", "-"),
                         Arguments.of("com.example.app.pages.Profile", "Map.Missing", "-"),
                         // a static on-demand import may bring in any member type
                         Arguments.of("com.example.app.pages.Statics", "User", "-"),
                         Arguments.of("com.example.app.pages.Statics", "Index", "com.example.app.pages.Index"));
    }

    @ParameterizedTest(name = "{1} in {0}: {2}")
    @MethodSource("names")
    void resolvesNamesByScope(String context, String name, String expected) throws CoreException {
        // ARRANGE
        IType type = app.type(context);

        // ACT
        IType resolved = JavaSources.resolveByScope(app.javaProject, type, name);

        // ASSERT
        assertEquals(expected, qualifiedName(resolved));
    }

    @ParameterizedTest(name = "{1} in {0}")
    @MethodSource("names")
    void resolvesLikeJdtWhereItResolves(String context, String name, String expected) throws CoreException {
        // ARRANGE
        IType type = app.type(context);
        IType resolved = JavaSources.resolveByScope(app.javaProject, type, name);
        String[][] byJdt = type.resolveType(name);
        String expectedByJdt = "-";
        if (resolved != null) {
            expectedByJdt = qualifiedName(app.javaProject.findType(byJdt[0][0], byJdt[0][1]));
        }

        // ACT
        String actual = qualifiedName(resolved);

        // ASSERT
        assertEquals(expectedByJdt, actual);
    }

    private static String qualifiedName(IType type) {
        if (type == null) {
            return "-";
        }

        return type.getFullyQualifiedName('.');
    }
}
