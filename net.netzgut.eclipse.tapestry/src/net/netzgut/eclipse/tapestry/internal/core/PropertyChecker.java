package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IMethod;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.Signature;

/// Follows the dereference chains of property expressions through Java types, like Tapestry's
/// `PropertyConduitSource`, to find a segment Tapestry can't resolve. A segment without parentheses
/// is a JavaBeans property or a public field; one with parentheses is a public method of the type or
/// of `Object`. Names are case-insensitive.
///
/// It errs on the side of silence: any field counts, whatever its visibility (`@Property` and Lombok
/// generate getters the Java model may not see), as does any getter or method. A chain stops without
/// a finding where a type can't be determined: type variables, primitives, arrays, unresolved types,
/// and types with a supertype that can't be resolved.
///
/// Results are cached per instance, so an instance serves one validation run.
final class PropertyChecker {

    /// A segment Tapestry can't resolve on `type`.
    ///
    /// @param method true if it is a method without parentheses, which Tapestry doesn't call
    record Failure(TemplateExpressions.Segment segment, IType type, boolean method) {
    }

    /// The members of a type and its supertypes that expressions can use, by lower-cased name,
    /// subclasses first.
    private record Members(Map<String, IMember> properties, Map<String, IMember> methods) {
    }

    /// A type name as written in `declaring`.
    private record TypeName(IType declaring, String name) {
    }

    private static final String OBJECT = "java.lang.Object";

    private final IProgressMonitor     monitor;
    /// `null` for types whose members aren't fully known.
    private final Map<IType, Members>  members    = new HashMap<>();
    private final Map<IType, Boolean>  subclassed = new HashMap<>();
    /// `null` for names that don't resolve.
    private final Map<TypeName, IType> types      = new HashMap<>();

    PropertyChecker(IProgressMonitor monitor) {
        this.monitor = monitor;
    }

    /// The first segment of `chain` Tapestry can't resolve, starting at `root`; `null` if all of
    /// them resolve or a type along the chain can't be determined.
    Failure check(IType root, List<TemplateExpressions.Segment> chain) throws CoreException {
        IType type = root;
        for (TemplateExpressions.Segment segment : chain) {
            Members typeMembers = members(type);
            if (typeMembers == null) {
                return null;
            }

            String key = segment.name().toLowerCase(Locale.ROOT);
            IMember member;
            if (segment.call()) {
                member = typeMembers.methods().get(key);
            }
            else {
                member = typeMembers.properties().get(key);
            }

            if (member == null) {
                boolean method = !segment.call() && typeMembers.methods().containsKey(key);
                return new Failure(segment, type, method);
            }

            type = typeOf(member);
            if (type == null) {
                return null;
            }
        }

        return null;
    }

    /// Whether the project has subclasses of `type`. A template of such a class may be rendered for
    /// them, with their properties.
    boolean hasSubclasses(IType type) throws CoreException {
        Boolean known = this.subclassed.get(type);
        if (known != null) {
            return known;
        }

        IJavaProject project = type.getJavaProject();
        ITypeHierarchy hierarchy = type.newTypeHierarchy(project, this.monitor);
        IType[] subtypes = hierarchy.getAllSubtypes(type);
        boolean result = subtypes.length > 0;
        this.subclassed.put(type, result);
        return result;
    }

    /// The class type of `member`, or `null`. Resolving a name in a source type is expensive, and
    /// the same names recur in every template, so each name is resolved once per declaring type.
    private IType typeOf(IMember member) throws CoreException {
        String name = PropertyPaths.typeName(member);
        if (name == null) {
            return null;
        }

        IType declaring = member.getDeclaringType();
        TypeName key = new TypeName(declaring, name);
        if (this.types.containsKey(key)) {
            return this.types.get(key);
        }

        IType result = PropertyPaths.resolve(declaring, name);
        this.types.put(key, result);
        return result;
    }

    private Members members(IType type) throws CoreException {
        if (this.members.containsKey(type)) {
            return this.members.get(type);
        }

        Members result = collect(type);
        this.members.put(type, result);
        return result;
    }

    /// The members of `type`, its supertypes and `Object`; `null` if a supertype can't be resolved.
    private Members collect(IType type) throws CoreException {
        ITypeHierarchy hierarchy = type.newSupertypeHierarchy(this.monitor);
        List<IType> types = new ArrayList<>();
        types.add(type);
        IType[] supertypes = hierarchy.getAllSupertypes(type);
        List<IType> supertypeList = List.of(supertypes);
        types.addAll(supertypeList);
        for (IType current : types) {
            if (!isComplete(current, hierarchy)) {
                return null;
            }
        }

        boolean hasObject = types.stream().anyMatch(current -> current.getFullyQualifiedName().equals(OBJECT));
        if (!hasObject) {
            IJavaProject project = type.getJavaProject();
            IType object = project.findType(OBJECT);
            if (object == null) {
                return null;
            }

            types.add(object);
        }

        Map<String, IMember> properties = new HashMap<>();
        Map<String, IMember> methods = new HashMap<>();
        for (IType current : types) {
            for (IMethod method : current.getMethods()) {
                if (method.isConstructor()) {
                    continue;
                }

                String name = method.getElementName();
                String lowerCaseName = name.toLowerCase(Locale.ROOT);
                methods.putIfAbsent(lowerCaseName, method);
                String property = propertyName(method);
                if (property != null) {
                    String key = property.toLowerCase(Locale.ROOT);
                    properties.putIfAbsent(key, method);
                }
            }

            for (IField field : current.getFields()) {
                String key = field.getElementName().toLowerCase(Locale.ROOT);
                properties.putIfAbsent(key, field);
            }

            // Tapestry reads an accessor with a field of its name, like a record component's. The
            // Java model has no methods for implicit accessors in sources, so the component stands in.
            if (current.isRecord()) {
                for (IField component : current.getRecordComponents()) {
                    String key = component.getElementName().toLowerCase(Locale.ROOT);
                    properties.putIfAbsent(key, component);
                    methods.putIfAbsent(key, component);
                }
            }
        }

        return new Members(properties, methods);
    }

    /// Whether the hierarchy has all direct supertypes of `type`.
    private static boolean isComplete(IType type, ITypeHierarchy hierarchy) throws CoreException {
        if (!type.isInterface() && type.getSuperclassName() != null && hierarchy.getSuperclass(type) == null) {
            return false;
        }

        IType[] interfaces = hierarchy.getSuperInterfaces(type);
        String[] interfaceNames = type.getSuperInterfaceNames();
        return interfaces.length >= interfaceNames.length;
    }

    /// The property a getter stands for, more leniently than JavaBeans: `getx()` and `isX()`
    /// returning `Boolean` count too. `null` for other methods.
    private static String propertyName(IMethod method) throws CoreException {
        if (method.getNumberOfParameters() > 0 || Signature.SIG_VOID.equals(method.getReturnType())) {
            return null;
        }

        String name = method.getElementName();
        int prefix = 0;
        if (name.startsWith("get")) {
            prefix = 3;
        }
        else if (name.startsWith("is")) {
            prefix = 2;
        }

        if (prefix == 0 || name.length() == prefix) {
            return null;
        }

        return name.substring(prefix);
    }
}
