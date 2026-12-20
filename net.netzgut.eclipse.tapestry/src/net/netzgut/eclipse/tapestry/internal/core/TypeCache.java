package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;

/// Facts about types that a validation looks up again and again: superclass chains, component
/// parameters, and the members property expressions use. Supertype hierarchies and type name
/// resolution are among the most expensive calls of the Java model.
///
/// The facts depend on the type alone, not on the project asking, so the validators of all
/// projects in one validation run share an instance. A type from a source folder is the same
/// handle in every project that sees it, so it is read once, however many projects use it.
///
/// An instance never notices changed sources: it serves one run, and a change starts another.
final class TypeCache {

    private final IProgressMonitor                                monitor;
    private final PropertyChecker                                 properties;
    private final Map<IType, List<IType>>                         superclasses = new HashMap<>();
    private final Map<IType, List<ComponentParameters.Parameter>> parameters   = new HashMap<>();

    TypeCache(IProgressMonitor monitor) {
        this.monitor = monitor;
        this.properties = new PropertyChecker(monitor);
    }

    /// The members property expressions use, see [PropertyChecker].
    PropertyChecker properties() {
        return this.properties;
    }

    /// `type` and its superclasses, subclass first, from one supertype hierarchy per type.
    List<IType> superclasses(IType type) throws CoreException {
        List<IType> chain = this.superclasses.get(type);
        if (chain == null) {
            ITypeHierarchy hierarchy = type.newSupertypeHierarchy(this.monitor);
            chain = new ArrayList<>();
            for (IType current = type; current != null; current = hierarchy.getSuperclass(current)) {
                chain.add(current);
            }

            chain = List.copyOf(chain);
            this.superclasses.put(type, chain);
        }

        return chain;
    }

    /// The parameters of a component or mixin, see [ComponentParameters#of(IType, IProgressMonitor)].
    List<ComponentParameters.Parameter> parameters(IType type) throws CoreException {
        List<ComponentParameters.Parameter> known = this.parameters.get(type);
        if (known == null) {
            List<IType> chain = superclasses(type);
            List<ComponentParameters.Parameter> read = ComponentParameters.of(chain);
            known = List.copyOf(read);
            this.parameters.put(type, known);
        }

        return known;
    }
}
