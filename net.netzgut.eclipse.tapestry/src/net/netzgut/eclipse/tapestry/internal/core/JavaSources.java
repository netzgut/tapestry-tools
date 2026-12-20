package net.netzgut.eclipse.tapestry.internal.core;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jdt.core.Flags;
import org.eclipse.jdt.core.IAnnotation;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IImportDeclaration;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMemberValuePair;
import org.eclipse.jdt.core.IType;

/// Resolving names and constants as written in Java source, without a full AST.
final class JavaSources {

    /// Resolves a simple or qualified type name in the context of `context` (imports,
    /// same package).
    static IType resolveType(IJavaProject project, //
                             IType context,
                             String name) throws CoreException {
        if (!context.isBinary()) {
            IType imported = resolveByScope(project, context, name);
            if (imported != null) {
                return imported;
            }

            String[][] resolved = context.resolveType(name);
            if (resolved != null && resolved.length > 0) {
                return project.findType(resolved[0][0], resolved[0][1]);
            }
        }

        IType type = project.findType(name);
        if (type == null) {
            String packageName = context.getPackageFragment().getElementName();
            type = project.findType(packageName, name);
        }

        if (type == null && name.equals("EventConstants")) {
            type = project.findType(EventHandlers.EVENT_CONSTANTS);
        }

        return type;
    }

    /// `name` in the source type `context`, found the way Java scopes type names: member types of
    /// `context` and its enclosing types, single-type imports, the package, on-demand imports and
    /// `java.lang`. A qualified name (`Map.Entry`, `java.util.List`) resolves its first segment so,
    /// or else is taken as fully qualified. `null` if that finds nothing, or a static import may
    /// bring in the name: [IType#resolveType(String)] decides then.
    ///
    /// Much cheaper than [IType#resolveType(String)], which sets up a selection engine for every
    /// name. Unlike it, it doesn't see member types inherited from superclasses, which would take
    /// precedence over an import of the same name; that needs a type hierarchy.
    static IType resolveByScope(IJavaProject project, IType context, String name) throws CoreException {
        int dot = name.indexOf('.');
        String first = name;
        String rest = null;
        if (dot >= 0) {
            first = name.substring(0, dot);
            rest = name.substring(dot + 1);
        }

        IType type = resolveSimpleName(project, context, first);
        if (type == null && rest != null) {
            return project.findType(name); // fully qualified
        }

        if (type == null || rest == null) {
            return type;
        }

        for (String member : rest.split("\\.")) {
            type = type.getType(member);
            if (!type.exists()) {
                return null;
            }
        }

        return type;
    }

    /// The type a simple name refers to in the source type `context`; see
    /// [#resolveByScope(IJavaProject, IType, String)].
    private static IType resolveSimpleName(IJavaProject project, IType context, String simpleName) throws CoreException {
        for (IType current = context; current != null; current = current.getDeclaringType()) {
            IType member = current.getType(simpleName);
            if (member.exists()) {
                return member;
            }
        }

        ICompilationUnit unit = context.getCompilationUnit();
        if (unit == null) {
            return null;
        }

        IImportDeclaration[] imports = unit.getImports();
        String importSuffix = "." + simpleName;
        boolean staticOnDemand = false;
        for (IImportDeclaration declaration : imports) {
            String imported = declaration.getElementName();
            boolean isStatic = Flags.isStatic(declaration.getFlags());
            if (declaration.isOnDemand()) {
                staticOnDemand |= isStatic;
                continue;
            }

            if (!imported.endsWith(importSuffix)) {
                continue;
            }

            if (isStatic) {
                return null; // a static member type, or a method or field of that name: let JDT decide
            }

            IType type = project.findType(imported);
            if (type != null) {
                return type;
            }
        }

        String packageName = context.getPackageFragment().getElementName();
        IType samePackage = project.findType(packageName, simpleName);
        if (samePackage != null) {
            return samePackage;
        }

        if (staticOnDemand) {
            return null; // may import a member type of that name
        }

        for (IImportDeclaration declaration : imports) {
            if (!declaration.isOnDemand()) {
                continue;
            }

            String imported = declaration.getElementName();
            String container = imported.substring(0, imported.length() - 2); // without .*
            IType type = project.findType(container + "." + simpleName);
            if (type != null) {
                return type;
            }
        }

        return project.findType("java.lang", simpleName);
    }

    /// `EventConstants.ACTION` or `PREFIX` (a field of `context`) -> its String value.
    static String stringConstant(IJavaProject project, //
                                 IType context,
                                 String name) throws CoreException {
        int dot = name.lastIndexOf('.');
        String fieldName = name.substring(dot + 1);
        IType owner;
        if (dot < 0) {
            owner = context;
        }
        else {
            String ownerName = name.substring(0, dot);
            owner = resolveType(project, context, ownerName);
        }

        if (owner == null) {
            return null;
        }

        IField field = owner.getField(fieldName);
        if (!field.exists()) {
            return null;
        }

        // Source fields return String constants as written, including quotes; binary fields return
        // the value
        Object constant = field.getConstant();
        if (constant instanceof String text) {
            return Strings.unquote(text);
        }

        return null;
    }

    static IAnnotation annotation(IAnnotation[] annotations, String simpleName) {
        for (IAnnotation annotation : annotations) {
            String name = annotation.getElementName();
            if (name.equals(simpleName) || name.endsWith("." + simpleName)) {
                return annotation;
            }
        }

        return null;
    }

    static String stringValue(IAnnotation annotation, String member) throws CoreException {
        for (IMemberValuePair pair : annotation.getMemberValuePairs()) {
            if (pair.getMemberName().equals(member) && pair.getValue() instanceof String value) {
                return value;
            }
        }

        return null;
    }

    /// A String member value, resolving constants: for `@OnEvent(EventConstants.SUCCESS)` JDT
    /// reports the name `"EventConstants.SUCCESS"`, which we look up as `"success"`.
    static String stringOrConstant(IType context, IAnnotation annotation, String member) throws CoreException {
        for (IMemberValuePair pair : annotation.getMemberValuePairs()) {
            if (pair.getMemberName().equals(member) && pair.getValue() instanceof String value) {
                return switch (pair.getValueKind()) {
                    case //
                        IMemberValuePair.K_QUALIFIED_NAME, //
                        IMemberValuePair.K_SIMPLE_NAME -> stringConstant(context.getJavaProject(), context, value);
                    default -> value;
                };
            }
        }
        return null;
    }

    private JavaSources() {
    }
}
