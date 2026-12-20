package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.JavaCore;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SupertypesTest {

    private static TestProject app;

    @BeforeAll
    static void createProject() throws CoreException {
        app = TestProject.create("supertypes");
        app.addJre();
        // Records and nested enums need a recent source level, whatever the workspace default is
        Map<String, String> options = app.javaProject.getOptions(true);
        JavaCore.setComplianceOptions(JavaCore.VERSION_21, options);
        app.javaProject.setOptions(options);
        app.file("src/main/java/com/example/base/Base.java", """
            package com.example.base;
            public abstract class Base<T> implements Comparable<T>, java.io.Serializable {
                public static class Nested extends Base<String> { public int compareTo(String o) { return 0; } }
            }
            """);
        app.file("src/main/java/com/example/base/Named.java", """
            package com.example.base;
            public interface Named extends java.util.function.Supplier<String> {}
            """);
        app.file("src/main/java/com/example/app/Page.java", """
            package com.example.app;
            import com.example.base.*;
            import java.util.ArrayList;
            public class Page extends Base.Nested implements Named {
                public String get() { return null; }
                public enum Mode implements Named { A; public String get() { return null; } }
                public record Row(String name) implements Named { public String get() { return name; } }
                public @interface Marker {}
                public static class Items extends ArrayList<Page> {}
                public static class Plain {}
            }
            """);
        app.file("src/main/java/com/example/app/Broken.java", """
            package com.example.app;
            public class Broken extends Missing {}
            """);
    }

    @AfterAll
    static void deleteProject() throws CoreException {
        app.close();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "com.example.app.Page",
                             "com.example.app.Page.Mode",
                             "com.example.app.Page.Row",
                             "com.example.app.Page.Marker",
                             "com.example.app.Page.Items",
                             "com.example.app.Page.Plain",
                             "com.example.base.Named",
                             "java.util.ArrayList",
                             "java.lang.Object" })
    void findsTheSupertypesOfAHierarchy(String typeName) throws CoreException {
        // ARRANGE
        IType type = app.type(typeName);
        ITypeHierarchy hierarchy = type.newSupertypeHierarchy(new NullProgressMonitor());
        Set<String> expected = new HashSet<>();
        expected.add(typeName);
        for (IType supertype : hierarchy.getAllSupertypes(type)) {
            expected.add(supertype.getFullyQualifiedName('.'));
        }

        // ACT
        List<IType> all = new Supertypes().all(type);

        // ASSERT
        assertEquals(expected, names(all));
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({ "com.example.app.Page, com.example.app.Page com.example.base.Base.Nested com.example.base.Base java.lang.Object",
                 "com.example.app.Page.Mode, com.example.app.Page.Mode java.lang.Enum java.lang.Object",
                 "com.example.app.Page.Row, com.example.app.Page.Row java.lang.Record java.lang.Object",
                 "com.example.base.Named, com.example.base.Named",
                 "com.example.app.Broken, com.example.app.Broken" })
    void listsTheSuperclassesSubclassFirst(String typeName, String expected) throws CoreException {
        // ARRANGE
        IType type = app.type(typeName);

        // ACT
        List<IType> superclasses = new Supertypes().superclasses(type);

        // ASSERT
        assertEquals(List.of(expected.split(" ")), orderedNames(superclasses));
    }

    @Test
    void knowsNoSupertypesWhenOneDoesNotResolve() throws CoreException {
        // ARRANGE
        IType type = app.type("com.example.app.Broken");

        // ACT
        List<IType> all = new Supertypes().all(type);

        // ASSERT
        assertNull(all);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|',
               value = { "Base|Base", "Base<T>|Base", "java.util.Map<K, List<V>>|java.util.Map", "Outer<T>.Inner<U>|Outer.Inner" })
    void dropsTypeArguments(String name, String expected) {
        // ACT
        String erasure = Supertypes.withoutTypeArguments(name);

        // ASSERT
        assertEquals(expected, erasure);
    }

    private static Set<String> names(List<IType> types) {
        return new HashSet<>(orderedNames(types));
    }

    private static List<String> orderedNames(List<IType> types) {
        List<String> names = new ArrayList<>();
        for (IType type : types) {
            names.add(type.getFullyQualifiedName('.'));
        }

        return names;
    }
}
