package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IJavaElement;
import org.eclipse.jdt.core.IJavaModel;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeRoot;
import org.eclipse.jdt.core.search.IJavaSearchConstants;
import org.eclipse.jdt.core.search.IJavaSearchScope;
import org.eclipse.jdt.core.search.SearchEngine;
import org.eclipse.jdt.core.search.SearchMatch;
import org.eclipse.jdt.core.search.SearchParticipant;
import org.eclipse.jdt.core.search.SearchPattern;
import org.eclipse.jdt.core.search.SearchRequestor;

/// Library prefixes (`frpc2/Bar`) and their root packages, read from `new LibraryMapping(...)`
/// calls in the sources visible to a project. Without the registry we can only read what is written
/// literally:
///
/// - `new LibraryMapping("frpc2", "com.example.commons")`
/// - `new LibraryMapping("frpc2", CommonsModule.class.getPackage().getName())` or `getPackageName()`
/// - String constants for either argument
///
/// Anything else (local variables, method calls) is skipped; [ComponentResolver] falls back
/// to conventions.
public final class LibraryMappings {

    static final String LIBRARY_MAPPING = "org.apache.tapestry5.services.LibraryMapping";

    private static final String  STRING        = "\"(?:[^\"\\\\]|\\\\.)*\"";
    private static final Pattern CALL          =
        Pattern.compile("(?:new\\s+)?(?:[\\w.]+\\.)?LibraryMapping\\s*\\(\\s*("
                        + STRING
                        + "|[\\w.]+)\\s*,\\s*("
                        + STRING
                        + "|[\\w.]+\\.class\\s*\\.\\s*getPackage(?:Name)?\\s*\\(\\s*\\)|[\\w.]+)");
    private static final Pattern CLASS_PACKAGE =
        Pattern.compile("([\\w.]+)\\.class\\s*\\.\\s*getPackage(?:Name)?.*", Pattern.DOTALL);

    /// Mappings rarely change; re-read them at least this often in case one was added.
    private static final long MAX_AGE_MILLIS = 5 * 60 * 1000;

    /// A refresh of mappings read less long ago is skipped: a mapping that led nowhere right after
    /// reading won't lead anywhere after reading again, and each read is a full reference search.
    static final long MIN_REFRESH_AGE_MILLIS = 30 * 1000;

    private record Cached(Map<String, List<String>> mappings, //
                          long readAt) {

        Cached {
            mappings = Map.copyOf(mappings);
        }

        Cached(Map<String, List<String>> mappings) {
            this(mappings, System.currentTimeMillis());
        }
    }

    private static final Map<String, Cached> CACHE = new ConcurrentHashMap<>();

    /// A `LibraryMapping` constructor call found in the workspace, in the package fragment root at
    /// `rootPath`.
    private record Reference(IJavaElement element, int offset, IPath rootPath) {
    }

    /// @param projects the names of the projects searched
    private record References(List<Reference> references, Set<String> projects, long readAt) {
    }

    /// The constructor calls of all projects, from one search: the projects share most of their
    /// libraries, and a search per project resolved the same matches in each of them.
    private static volatile References references;

    /// Like [#find], but cached per project for a few minutes. Pass `refresh` when a cached mapping
    /// led nowhere, e.g. because the library package was renamed; mappings read in the last
    /// [#MIN_REFRESH_AGE_MILLIS] are kept even then.
    public static Map<String, List<String>> cached(IJavaProject project,
                                                   boolean refresh,
                                                   IProgressMonitor monitor) throws CoreException {
        String key = project.getElementName();
        Cached cached = CACHE.get(key);
        long now = System.currentTimeMillis();
        long readAt = -1;
        if (cached != null) {
            readAt = cached.readAt();
        }

        if (needsReading(readAt, refresh, now)) {
            List<Reference> found = references(project, refresh, now, monitor);
            Map<String, List<String>> mappings = read(project, found);
            cached = new Cached(mappings);
            CACHE.put(key, cached);
        }
        return cached.mappings();
    }

    /// Whether mappings read at `readAt` (-1 if never) have to be read again at `now`.
    static boolean needsReading(long readAt, boolean refresh, long now) {
        if (readAt < 0) {
            return true;
        }

        long age = now - readAt;
        if (refresh) {
            return age >= MIN_REFRESH_AGE_MILLIS;
        }

        return age > MAX_AGE_MILLIS;
    }

    /// Prefix -> root packages, including Tapestry's own `core` library.
    public static Map<String, List<String>> find(IJavaProject project, //
                                                 IProgressMonitor monitor) throws CoreException {
        List<Reference> found = search(project, monitor);
        return read(project, found);
    }

    /// The constructor calls of the workspace, searched again under the same rules as the mappings
    /// of a project; see [#needsReading(long, boolean, long)].
    private static List<Reference> references(IJavaProject project,
                                              boolean refresh,
                                              long now,
                                              IProgressMonitor monitor) throws CoreException {
        if (project.findType(LIBRARY_MAPPING) == null) {
            return List.of(); // not a Tapestry project: its empty search would be kept for all
        }

        References current = references;
        long readAt = -1;
        if (current != null && current.projects().contains(project.getElementName())) {
            readAt = current.readAt(); // a project created since wasn't searched
        }

        if (needsReading(readAt, refresh, now)) {
            Set<String> projects = new HashSet<>();
            IJavaModel model = project.getJavaModel();
            for (IJavaProject searched : model.getJavaProjects()) {
                projects.add(searched.getElementName());
            }

            List<Reference> found = search(project, monitor);
            current = new References(found, Set.copyOf(projects), now);
            references = current;
        }

        return current.references();
    }

    /// The mappings of the calls that `project` sees: in its sources, its required projects and
    /// its libraries. Their arguments are resolved in `project`.
    private static Map<String, List<String>> read(IJavaProject project, List<Reference> found) throws CoreException {
        Map<String, List<String>> mappings = new LinkedHashMap<>();
        mappings.put("core", new ArrayList<>(List.of("org.apache.tapestry5.corelib")));

        Set<IPath> visibleRoots = new HashSet<>();
        for (IPackageFragmentRoot root : project.getAllPackageFragmentRoots()) {
            visibleRoots.add(root.getPath());
        }

        for (Reference reference : found) {
            if (visibleRoots.contains(reference.rootPath())) {
                read(project, reference.element(), reference.offset(), mappings);
            }
        }

        return mappings;
    }

    /// The `LibraryMapping` constructor calls in all projects of the workspace and their libraries,
    /// or none if `project` doesn't see `LibraryMapping`.
    private static List<Reference> search(IJavaProject project, IProgressMonitor monitor) throws CoreException {
        IType libraryMapping = project.findType(LIBRARY_MAPPING);
        if (libraryMapping == null) {
            return List.of();
        }

        SearchPattern pattern = null;
        for (IMethod method : libraryMapping.getMethods()) {
            if (method.isConstructor()) {
                SearchPattern references = SearchPattern.createPattern(method, IJavaSearchConstants.REFERENCES);
                if (pattern == null) {
                    pattern = references;
                }
                else {
                    pattern = SearchPattern.createOrPattern(pattern, references);
                }
            }
        }
        if (pattern == null) {
            return List.of();
        }

        List<Reference> found = new ArrayList<>();
        SearchParticipant defaultParticipant = SearchEngine.getDefaultSearchParticipant();
        SearchParticipant[] participants = new SearchParticipant[] { defaultParticipant };
        IJavaSearchScope scope = SearchEngine.createWorkspaceScope();
        SearchRequestor requestor = new SearchRequestor() {

            @Override
            public void acceptSearchMatch(SearchMatch match) {
                if (match.getElement() instanceof IJavaElement element) {
                    IJavaElement root = element.getAncestor(IJavaElement.PACKAGE_FRAGMENT_ROOT);
                    if (root != null) {
                        found.add(new Reference(element, match.getOffset(), root.getPath()));
                    }
                }
            }
        };
        new SearchEngine().search(pattern, participants, scope, requestor, monitor);
        return List.copyOf(found);
    }

    private static void read(IJavaProject project,
                             IJavaElement element,
                             int offset,
                             Map<String, List<String>> mappings) throws CoreException {
        ITypeRoot root = (ITypeRoot) element.getAncestor(IJavaElement.COMPILATION_UNIT);
        if (root == null) {
            root = (ITypeRoot) element.getAncestor(IJavaElement.CLASS_FILE); // attached sources
        }

        IType context = (IType) element.getAncestor(IJavaElement.TYPE);
        String source = null;
        if (root != null) {
            source = root.getSource();
        }

        if (source == null || context == null || offset < 0 || offset >= source.length()) {
            return;
        }

        Matcher call = CALL.matcher(source);
        int regionEnd = Math.min(source.length(), offset + 500);
        call.region(offset, regionEnd);
        if (!call.lookingAt()) {
            return;
        }

        String prefix = value(project, context, call.group(1));
        String packageName = value(project, context, call.group(2));
        if (prefix != null && packageName != null) {
            List<String> packages = mappings.computeIfAbsent(prefix, _ -> new ArrayList<>());
            if (!packages.contains(packageName)) {
                packages.add(packageName);
            }
        }
    }

    private static String value(IJavaProject project, IType context, String expression) throws CoreException {
        if (expression.startsWith("\"")) {
            return Strings.unquote(expression);
        }

        Matcher classPackage = CLASS_PACKAGE.matcher(expression);
        if (classPackage.matches()) {
            IType type = JavaSources.resolveType(project, context, classPackage.group(1));
            if (type == null) {
                return null;
            }
            return type.getPackageFragment().getElementName();
        }

        return JavaSources.stringConstant(project, context, expression);
    }

    private LibraryMappings() {
    }
}
