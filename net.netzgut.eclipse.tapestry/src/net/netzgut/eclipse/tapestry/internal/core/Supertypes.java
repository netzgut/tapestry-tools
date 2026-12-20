package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IType;

/// The supertypes of types, read from their declarations: the names after `extends` and
/// `implements` in sources, resolved like [JavaSources#resolveType(IJavaProject, IType, String)],
/// and the qualified names in class files. Much cheaper than a supertype hierarchy, which resolves
/// every type of the declaring compilation units along the way.
///
/// Names are resolved in the scope of the type itself, so a member type that shadows the name of
/// its own supertype resolves to the member type. Java doesn't allow that, so it only matters for
/// code that doesn't compile.
///
/// An instance never notices changed sources; see [TypeCache].
final class Supertypes {

    private static final String OBJECT     = "java.lang.Object";
    private static final String ENUM       = "java.lang.Enum";
    private static final String RECORD     = "java.lang.Record";
    private static final String ANNOTATION = "java.lang.annotation.Annotation";

    /// The direct supertypes of a type, superclass first; empty if one of them doesn't resolve.
    private final Map<IType, Optional<List<IType>>> direct = new HashMap<>();

    /// `type`'s superclass; `null` for `Object`, interfaces, and superclasses that don't resolve.
    IType superclass(IType type) throws CoreException {
        if (type.isInterface()) {
            return null;
        }

        String name = superclassName(type);
        if (name == null) {
            return null;
        }

        return resolve(type, name);
    }

    /// `type` and its superclasses, subclass first, up to the first one that doesn't resolve.
    List<IType> superclasses(IType type) throws CoreException {
        List<IType> chain = new ArrayList<>();
        Set<IType> seen = new LinkedHashSet<>();
        for (IType current = type; current != null && seen.add(current); current = superclass(current)) {
            chain.add(current);
        }

        return List.copyOf(chain);
    }

    /// `type`, its superclasses, then its interfaces and theirs, each once; `null` if one of them
    /// doesn't resolve, as the members of the type aren't fully known then.
    List<IType> all(IType type) throws CoreException {
        Set<IType> result = new LinkedHashSet<>();
        Deque<IType> interfaces = new ArrayDeque<>();
        for (IType current = type; current != null; ) {
            if (!result.add(current)) {
                break; // a cycle, in code that doesn't compile
            }

            List<IType> supertypes = direct(current);
            if (supertypes == null) {
                return null;
            }

            IType superclass = null;
            for (IType supertype : supertypes) {
                if (supertype.isInterface()) {
                    interfaces.add(supertype);
                }
                else {
                    superclass = supertype;
                }
            }

            current = superclass;
        }

        while (!interfaces.isEmpty()) {
            IType current = interfaces.poll();
            if (!result.add(current)) {
                continue;
            }

            List<IType> supertypes = direct(current);
            if (supertypes == null) {
                return null;
            }

            interfaces.addAll(supertypes);
        }

        return List.copyOf(result);
    }

    /// The direct supertypes of `type`, or `null` if one of them doesn't resolve.
    private List<IType> direct(IType type) throws CoreException {
        Optional<List<IType>> known = this.direct.get(type);
        if (known == null) {
            known = Optional.ofNullable(read(type));
            this.direct.put(type, known);
        }

        return known.orElse(null);
    }

    private List<IType> read(IType type) throws CoreException {
        List<IType> supertypes = new ArrayList<>();
        if (!type.isInterface()) {
            String name = superclassName(type);
            if (name != null) {
                IType superclass = resolve(type, name);
                if (superclass == null) {
                    return null;
                }

                supertypes.add(superclass);
            }
        }

        List<String> interfaceNames = new ArrayList<>(List.of(type.getSuperInterfaceNames()));
        if (type.isAnnotation() && !type.isBinary()) {
            interfaceNames.add(ANNOTATION);
        }

        for (String name : interfaceNames) {
            IType superinterface = resolve(type, name);
            if (superinterface == null) {
                return null;
            }

            supertypes.add(superinterface);
        }

        return supertypes;
    }

    /// The superclass of a class as declared, or the implicit one; `null` for `Object`.
    private static String superclassName(IType type) throws CoreException {
        String name = type.getSuperclassName();
        if (name != null) {
            return name;
        }

        if (type.isBinary() || type.getFullyQualifiedName().equals(OBJECT)) {
            return null; // class files name their superclass, only Object has none
        }

        if (type.isEnum()) {
            return ENUM;
        }

        if (type.isRecord()) {
            return RECORD;
        }

        return OBJECT;
    }

    /// The type `name` refers to in the declaration of `type`, without type arguments.
    private static IType resolve(IType type, String name) throws CoreException {
        String erasure = withoutTypeArguments(name);
        IJavaProject project = type.getJavaProject();
        if (type.isBinary()) {
            IType found = project.findType(erasure);
            if (found == null && erasure.indexOf('$') >= 0) {
                String dotted = erasure.replace('$', '.'); // member types, as class files name them
                found = project.findType(dotted);
            }
            return found;
        }

        return JavaSources.resolveType(project, type, erasure);
    }

    /// `Map<K, V>` -> `Map`, `Outer<T>.Inner` -> `Outer.Inner`.
    static String withoutTypeArguments(String name) {
        if (name.indexOf('<') < 0) {
            return name.strip();
        }

        StringBuilder result = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '<') {
                depth++;
            }
            else if (c == '>') {
                depth--;
            }
            else if (depth == 0 && !Character.isWhitespace(c)) {
                result.append(c);
            }
        }

        return result.toString();
    }
}
