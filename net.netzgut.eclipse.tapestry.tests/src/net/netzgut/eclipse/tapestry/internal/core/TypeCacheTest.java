package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class TypeCacheTest {

    private static TestProject app;

    @BeforeAll
    static void createProject() throws CoreException {
        app = TestProject.create("typecache");
        app.file("src/main/java/com/example/app/base/AbstractList.java", """
            package com.example.app.base;
            import org.apache.tapestry5.annotations.Parameter;
            public abstract class AbstractList {
                @Parameter(required = true) private Iterable<?> source;
            }
            """);
        app.file("src/main/java/com/example/app/components/List.java", """
            package com.example.app.components;
            import org.apache.tapestry5.annotations.Parameter;
            public class List extends com.example.app.base.AbstractList {
                @Parameter private String empty;
            }
            """);
    }

    @AfterAll
    static void deleteProject() throws CoreException {
        app.close();
    }

    @Test
    void listsTheTypeAndItsSuperclassesSubclassFirst() throws CoreException {
        // ARRANGE
        IType list = app.type("com.example.app.components.List");
        TypeCache types = new TypeCache(new NullProgressMonitor());

        // ACT
        List<IType> superclasses = types.superclasses(list);

        // ASSERT
        List<String> names = new ArrayList<>();
        for (IType type : superclasses) {
            names.add(type.getElementName());
        }

        assertEquals(List.of("List", "AbstractList"), names);
    }

    @Test
    void readsTheParametersLikeComponentParametersOnce() throws CoreException {
        // ARRANGE
        IType list = app.type("com.example.app.components.List");
        TypeCache types = new TypeCache(new NullProgressMonitor());
        List<ComponentParameters.Parameter> expected = ComponentParameters.of(list, new NullProgressMonitor());

        // ACT
        List<ComponentParameters.Parameter> first = types.parameters(list);
        List<ComponentParameters.Parameter> second = types.parameters(list);

        // ASSERT
        assertEquals(expected, first);
        assertSame(first, second);
    }
}
