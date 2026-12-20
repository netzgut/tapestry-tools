package net.netzgut.eclipse.tapestry.internal.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/// One search finds the `LibraryMapping` calls of all projects; each project keeps those it sees.
class LibraryMappingsAcrossProjectsTest {

    private static TestProject library;
    private static TestProject app;
    private static TestProject other;

    @BeforeAll
    static void createProjects() throws CoreException {
        library = TestProject.create("mappings-library");
        library.file("src/main/java/org/apache/tapestry5/services/LibraryMapping.java", """
            package org.apache.tapestry5.services;
            public class LibraryMapping { public LibraryMapping(String prefix, String rootPackage) {} }
            """);
        library.file("src/main/java/com/example/library/LibraryModule.java", """
            package com.example.library;
            import org.apache.tapestry5.services.LibraryMapping;
            public class LibraryModule {
                void contribute(java.util.List<LibraryMapping> configuration) {
                    configuration.add(new LibraryMapping("lib", "com.example.library"));
                }
            }
            """);

        app = TestProject.create("mappings-app");
        app.requires(library);
        app.file("src/main/java/com/example/app/AppModule.java", """
            package com.example.app;
            import org.apache.tapestry5.services.LibraryMapping;
            public class AppModule {
                static final String PREFIX = "app";
                void contribute(java.util.List<LibraryMapping> configuration) {
                    configuration.add(new LibraryMapping(PREFIX, AppModule.class.getPackageName()));
                }
            }
            """);

        other = TestProject.create("mappings-other");
        other.requires(library);
        other.file("src/main/java/com/example/other/OtherModule.java", """
            package com.example.other;
            import org.apache.tapestry5.services.LibraryMapping;
            public class OtherModule {
                void contribute(java.util.List<LibraryMapping> configuration) {
                    configuration.add(new LibraryMapping("other", "com.example.other"));
                }
            }
            """);
    }

    @AfterAll
    static void deleteProjects() throws CoreException {
        other.close();
        app.close();
        library.close();
    }

    @Test
    void keepsTheMappingsOfTheProjectAndTheProjectsItRequires() throws CoreException {
        // ACT
        Map<String, List<String>> mappings = LibraryMappings.find(app.javaProject, new NullProgressMonitor());

        // ASSERT
        assertEquals(Map.of("core", List.of("org.apache.tapestry5.corelib"),
                            "lib", List.of("com.example.library"),
                            "app", List.of("com.example.app")),
                     mappings);
    }

    @Test
    void leavesOutTheMappingsOfProjectsItDoesNotRequire() throws CoreException {
        // ACT
        Map<String, List<String>> mappings = LibraryMappings.find(library.javaProject, new NullProgressMonitor());

        // ASSERT
        assertEquals(Set.of("core", "lib"), mappings.keySet());
    }

    @Test
    void sharesOneSearchBetweenProjects() throws CoreException {
        // ARRANGE
        NullProgressMonitor monitor = new NullProgressMonitor();
        LibraryMappings.cached(other.javaProject, false, monitor);

        // ACT
        Map<String, List<String>> mappings = LibraryMappings.cached(app.javaProject, false, monitor);

        // ASSERT
        assertEquals(Set.of("core", "lib", "app"), mappings.keySet());
    }
}
