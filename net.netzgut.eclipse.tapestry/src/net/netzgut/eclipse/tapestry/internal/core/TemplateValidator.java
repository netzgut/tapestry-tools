package net.netzgut.eclipse.tapestry.internal.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceVisitor;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IJarEntryResource;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.ITypeHierarchy;
import org.eclipse.jdt.core.JavaCore;

/// Finds what Tapestry can't resolve or rejects in a template: unknown component types, mixins and
/// pages, parameters Tapestry would ignore or reject, required parameters without a binding,
/// component and block ids used twice, and message keys in none of the catalogs. Optionally also
/// component ids without a field or event handler, comments rendered to the client and root elements
/// other than `<t:container>`.
///
/// A validator is meant for one run over one or more templates of a project: it remembers what
/// it resolved.
public final class TemplateValidator {

    public enum Check {

        UNKNOWN_COMPONENT(TapestryPreferences.VALIDATE_COMPONENTS),
        UNKNOWN_PAGE(TapestryPreferences.VALIDATE_PAGES),
        UNKNOWN_PARAMETER(TapestryPreferences.VALIDATE_PARAMETERS),
        MISSING_PARAMETER(TapestryPreferences.VALIDATE_REQUIRED_PARAMETERS),
        MISSING_MESSAGE(TapestryPreferences.VALIDATE_MESSAGES),
        UNKNOWN_COMPONENT_ID(TapestryPreferences.VALIDATE_COMPONENT_IDS),
        DUPLICATE_ID(TapestryPreferences.VALIDATE_DUPLICATE_IDS),
        RENDERED_COMMENT(TapestryPreferences.VALIDATE_RENDERED_COMMENTS),
        ROOT_NOT_CONTAINER(TapestryPreferences.VALIDATE_ROOT_CONTAINER),
        UNKNOWN_PROPERTY(TapestryPreferences.VALIDATE_PROPERTIES);

        /// The preference holding this check's severity.
        public final String preference;

        Check(String preference) {
            this.preference = preference;
        }

        /// The check whose severity `key` holds, or `null`.
        public static Check forPreference(String key) {
            for (Check check : values()) {
                if (check.preference.equals(key)) {
                    return check;
                }
            }

            return null;
        }
    }

    /// The quick fix a problem offers.
    public enum Fix {
        REMOVE_ATTRIBUTE,
        WRAP_IN_CONTAINER,
        ADD_MESSAGE,
        WRAP_IN_REMOVE,
        CONVERT_TO_ELEMENT
    }

    /// @param fixes the quick fixes, the first the main one
    public record Problem(Check check, //
                          String message,
                          int offset,
                          int length,
                          List<Fix> fixes) {

        public Problem(Check check, String message, int offset, int length) {
            this(check, message, offset, length, List.of());
        }

        /// @param fix the quick fix, or `null` for none
        public Problem(Check check, String message, int offset, int length, Fix fix) {
            this(check, message, offset, length, listOf(fix));
        }

        /// The main quick fix, or `null` for none.
        public Fix fix() {
            if (this.fixes.isEmpty()) {
                return null;
            }

            return this.fixes.get(0);
        }

        private static List<Fix> listOf(Fix fix) {
            if (fix == null) {
                return List.of();
            }

            return List.of(fix);
        }
    }

    /// Where Tapestry's built-in messages are, merged into every catalog.
    private static final String      CORE_CATALOG_PACKAGE = "org.apache.tapestry5";
    private static final String      CORE_CATALOG         = "core.properties";
    private static final String      WEB_INF              = "WEB-INF";
    private static final Set<String> RESERVED             = Set.of("id",           //
                                                                   "type",
                                                                   "mixins");

    /// What Tapestry needs to know about a component or mixin to bind a template attribute.
    ///
    /// @param required names of the required parameters Tapestry has no default for
    private record Model(Set<String> parameters, //
                         List<String> required,
                         boolean informal,
                         boolean implicitMixins) {
    }

    private final IJavaProject         project;
    private final Set<Check>           checks;
    private final IProgressMonitor     monitor;
    private final ComponentResolver    resolver;
    private final Map<IType, Model>    models             = new HashMap<>();
    private final PropertyChecker      properties;
    /// Whether a component parameter takes a property expression, by `component/parameter`.
    private final Map<String, Boolean> propertyParameters = new HashMap<>();
    private Set<String>                globalKeys;

    public TemplateValidator(IJavaProject project, Set<Check> checks, IProgressMonitor monitor) {
        this.project = project;
        this.checks = checks;
        this.monitor = monitor;
        this.resolver = new ComponentResolver(project, monitor);
        this.properties = new PropertyChecker(monitor);
    }

    /// The problems in `content`, the text of `template`, in document order.
    public List<Problem> validate(IFile template, String content) throws CoreException {
        List<Problem> problems = new ArrayList<>();
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(content);
        List<IType> classes = null;
        List<ParameterReference.Block> parameterBlocks = List.of();
        if (this.checks.contains(Check.MISSING_PARAMETER) || this.checks.contains(Check.UNKNOWN_PARAMETER)) {
            parameterBlocks = ParameterReference.blocks(content, namespaces);
        }

        Map<Integer, Set<String>> blocks = ParameterReference.namesByComponent(parameterBlocks);

        for (int start = TemplateReference.nextTag(content, 0); start >= 0 && !this.monitor.isCanceled(); start =
            TemplateReference.nextTag(content, start + 1)) {
            TemplateReference.Tag tag;
            if (content.startsWith("</", start)) {
                tag = null;
            }
            else {
                tag = TemplateReference.Tag.parse(content, start);
            }

            if (tag != null) {
                boolean needsClasses =
                    this.checks.contains(Check.UNKNOWN_COMPONENT_ID) || this.checks.contains(Check.MISSING_PARAMETER);
                if (needsClasses && classes == null) {
                    classes = TemplateLocator.findClasses(template, this.monitor);
                }
                validateTag(tag, namespaces, classes, blocks, problems);
            }
        }

        if (this.checks.contains(Check.UNKNOWN_PARAMETER)) {
            for (ParameterReference.Block block : parameterBlocks) {
                if (this.monitor.isCanceled()) {
                    break;
                }

                validateBlock(block.parameter(), problems);
            }
        }

        if (this.checks.contains(Check.MISSING_MESSAGE)) {
            validateMessages(template, content, problems);
        }

        if (this.checks.contains(Check.UNKNOWN_PROPERTY)) {
            if (classes == null) {
                classes = TemplateLocator.findClasses(template, this.monitor);
            }

            validateExpressions(content, classes, problems);
        }

        if (this.checks.contains(Check.ROOT_NOT_CONTAINER)) {
            validateRoot(content, problems);
        }

        if (this.checks.contains(Check.DUPLICATE_ID)) {
            validateDuplicateIds(content, namespaces, problems);
        }

        if (this.checks.contains(Check.RENDERED_COMMENT)) {
            validateComments(content, problems);
        }

        problems.sort(Comparator.comparing(Problem::offset));
        return problems;
    }

    private void validateTag(TemplateReference.Tag tag,
                             TemplateReference.Namespaces namespaces,
                             List<IType> classes,
                             Map<Integer, Set<String>> blocks,
                             List<Problem> problems) throws CoreException {
        IType component = null;
        String componentName = null;
        String componentId = null;
        boolean componentResolved = true;
        List<IType> mixins = new ArrayList<>();
        boolean mixinsResolved = true;
        for (TemplateReference reference : TemplateReference.references(tag, namespaces, false)) {
            if (reference.value().isEmpty()) {
                continue;
            }

            switch (reference.kind()) {
                case COMPONENT -> {
                    componentName = reference.value();
                    if (isDynamic(reference.value())) {
                        componentResolved = false;
                        continue;
                    }

                    List<IType> types = this.resolver.resolve(ComponentResolver.Kind.COMPONENT, reference.value());
                    if (types.isEmpty()) {
                        componentResolved = false;
                        report(problems,
                               Check.UNKNOWN_COMPONENT,
                               reference,
                               "Unknown component type '" + reference.value() + "'");
                    }
                    else {
                        component = types.get(0);
                    }
                }

                case MIXIN -> {
                    if (isDynamic(reference.value())) {
                        mixinsResolved = false;
                        continue;
                    }

                    List<IType> types = this.resolver.resolve(ComponentResolver.Kind.MIXIN, reference.value());
                    if (types.isEmpty()) {
                        mixinsResolved = false;
                        report(problems,
                               Check.UNKNOWN_COMPONENT,
                               reference,
                               "Unknown mixin '" + reference.value() + "'");
                    }
                    else {
                        mixins.add(types.get(0));
                    }
                }

                case PAGE -> {
                    if (isDynamic(reference.value())) {
                        continue;
                    }

                    List<IType> types = this.resolver.resolve(ComponentResolver.Kind.PAGE, reference.value());
                    if (types.isEmpty()) {
                        report(problems, Check.UNKNOWN_PAGE, reference, "Unknown page '" + reference.value() + "'");
                    }
                }

                case COMPONENT_ID -> {
                    componentId = reference.value();
                    if (this.checks.contains(Check.UNKNOWN_COMPONENT_ID)
                        && classes != null
                        && !classes.isEmpty()
                        && classes.stream().allMatch(type -> hasNoReferences(type, reference.value()))) {
                        report(problems,
                               Check.UNKNOWN_COMPONENT_ID,
                               reference,
                               "No field or event handler for component id '" + reference.value() + "'");
                    }
                }

                case MESSAGE -> {
                    // NOOP
                }
            }
        }

        if (this.checks.contains(Check.MISSING_PARAMETER) && component != null && componentResolved) {
            validateRequired(tag, componentName, component, componentId, classes, blocks, problems);
        }

        if (!this.checks.contains(Check.UNKNOWN_PARAMETER)) {
            return;
        }

        if (component != null && componentResolved && mixinsResolved) {
            validateAttributes(tag, namespaces, componentName, component, mixins, problems);
        }
    }

    /// Attributes that are no parameter of the component or its mixins, on a component that takes
    /// no informal parameters: Tapestry silently ignores them, so they are most likely typos.
    private void validateAttributes(TemplateReference.Tag tag,
                                    TemplateReference.Namespaces namespaces,
                                    String componentName,
                                    IType component,
                                    List<IType> mixins,
                                    List<Problem> problems) throws CoreException {
        Model model = model(component);
        if (model.informal() || model.implicitMixins()) {
            return;
        }

        Set<String> mixinParameters = new HashSet<>();
        for (IType mixin : mixins) {
            Model mixinModel = model(mixin);
            if (mixinModel.informal()) {
                return; // the mixin takes them
            }

            mixinParameters.addAll(mixinModel.parameters());
        }

        for (TemplateReference.Attribute attribute : tag.attributes()) {
            String prefix = TemplateReference.prefix(attribute.name());
            String name = TemplateReference.localName(attribute.name());
            String lowerCase = name.toLowerCase(Locale.ROOT);
            boolean reserved = prefix != null && RESERVED.contains(lowerCase); // t:id, not id
            if ((prefix != null && !namespaces.isTapestry(prefix))
                || reserved
                || name.contains(".")
                || model.parameters().contains(lowerCase)
                || mixinParameters.contains(lowerCase)) {
                continue; // xmlns:..., xml:lang, mixin parameters (autocomplete.minChars)
            }

            int nameOffset = attribute.nameOffset() + attribute.name().length() - name.length();
            problems.add(new Problem(Check.UNKNOWN_PARAMETER,
                                     "Component '"
                                                              + componentName
                                                              + "' has no parameter '"
                                                              + name
                                                              + "' and doesn't support informal parameters, so Tapestry ignores it",
                                     nameOffset,
                                     name.length(),
                                     Fix.REMOVE_ATTRIBUTE));
        }
    }

    /// Required parameters without a default that the tag binds neither as an attribute, nor as a
    /// `<p:name>` block, nor through `@Component(parameters = …)` on the field of its id: Tapestry
    /// fails to load the page.
    private void validateRequired(TemplateReference.Tag tag,
                                  String componentName,
                                  IType component,
                                  String componentId,
                                  List<IType> classes,
                                  Map<Integer, Set<String>> blocks,
                                  List<Problem> problems) throws CoreException {
        Model model = model(component);
        if (model.required().isEmpty()) {
            return;
        }

        Set<String> tagBlocks = blocks.getOrDefault(tag.nameOffset(), Set.of());
        Set<String> bound = new HashSet<>(tagBlocks);
        // Tapestry binds an attribute by its local name in any namespace (p:test), only xmlns declares
        for (TemplateReference.Attribute attribute : tag.attributes()) {
            String prefix = TemplateReference.prefix(attribute.name());
            boolean declaration = "xmlns".equals(prefix) || "xmlns".equals(attribute.name());
            if (!declaration) {
                String name = TemplateReference.localName(attribute.name());
                String lowerName = name.toLowerCase(Locale.ROOT);
                bound.add(lowerName);
            }
        }

        if (componentId != null && classes != null) {
            for (IType type : classes) {
                Set<String> fromField = ComponentIds.boundParameters(type, componentId);
                bound.addAll(fromField);
            }
        }

        List<String> missing = new ArrayList<>();
        for (String name : model.required()) {
            String lowerName = name.toLowerCase(Locale.ROOT);
            if (!bound.contains(lowerName)) {
                missing.add("'" + name + "'");
            }
        }

        if (missing.isEmpty()) {
            return;
        }

        String noun = "parameter ";
        if (missing.size() > 1) {
            noun = "parameters ";
        }

        String names = String.join(", ", missing);
        problems.add(new Problem(Check.MISSING_PARAMETER,
                                 "Component '" + componentName + "' requires " + noun + names,
                                 tag.nameOffset(),
                                 tag.name().length()));
    }

    /// A `<p:name>` block that is no parameter of the enclosing component: Tapestry fails to load
    /// the page.
    private void validateBlock(ParameterReference reference, List<Problem> problems) throws CoreException {
        if (reference.name().isEmpty() || isDynamic(reference.component())) {
            return;
        }

        List<IType> types = this.resolver.resolve(ComponentResolver.Kind.COMPONENT, reference.component());
        if (types.isEmpty()) {
            return; // reported as an unknown component
        }

        Model model = model(types.get(0));
        String lowerName = reference.name().toLowerCase(Locale.ROOT);
        if (model.informal() || model.implicitMixins() || model.parameters().contains(lowerName)) {
            return;
        }

        problems.add(new Problem(Check.UNKNOWN_PARAMETER,
                                 "Component '"
                                                          + reference.component()
                                                          + "' has no parameter '"
                                                          + reference.name()
                                                          + "'",
                                 reference.offset(),
                                 reference.length()));
    }

    /// Component ids and block ids used more than once, ignoring case: Tapestry fails to load the
    /// page. Ids inside `<t:remove>` don't count, as Tapestry drops its content while parsing.
    private static void validateDuplicateIds(String content,
                                             TemplateReference.Namespaces namespaces,
                                             List<Problem> problems) {
        Map<String, TemplateReference> components = new HashMap<>();
        Map<String, TemplateReference> blocks = new HashMap<>();
        int removeDepth = 0;
        for (int start = TemplateReference.nextTag(content, 0); start >= 0; start =
            TemplateReference.nextTag(content, start + 1)) {
            TemplateReference.Tag tag = TemplateReference.Tag.parse(content, start);
            if (tag == null) {
                continue;
            }

            String prefix = TemplateReference.prefix(tag.name());
            String localName = TemplateReference.localName(tag.name());
            boolean tapestryElement = namespaces.isTapestry(prefix);
            if (tapestryElement && localName.equalsIgnoreCase("remove")) {
                if (content.startsWith("</", start)) {
                    removeDepth = Math.max(0, removeDepth - 1);
                }
                else if (!tag.isSelfClosing(content)) {
                    removeDepth++;
                }

                continue;
            }

            if (removeDepth > 0 || content.startsWith("</", start)) {
                continue;
            }

            if (tapestryElement && localName.equalsIgnoreCase("block")) {
                TemplateReference id = blockId(tag, namespaces);
                reportDuplicate(content, id, blocks, "Block", problems);
                continue;
            }

            for (TemplateReference reference : TemplateReference.references(tag, namespaces, false)) {
                if (reference.kind() == TemplateReference.Kind.COMPONENT_ID) {
                    reportDuplicate(content, reference, components, "Component", problems);
                }
            }
        }
    }

    /// The `id` or `t:id` of a `<t:block>`, or `null`.
    private static TemplateReference blockId(TemplateReference.Tag tag, TemplateReference.Namespaces namespaces) {
        for (TemplateReference.Attribute attribute : tag.attributes()) {
            String prefix = TemplateReference.prefix(attribute.name());
            String name = TemplateReference.localName(attribute.name());
            if (name.equalsIgnoreCase("id") && (prefix == null || namespaces.isTapestry(prefix))) {
                return attribute.reference(TemplateReference.Kind.COMPONENT_ID);
            }
        }

        return null;
    }

    /// Reports `id` if `seen` has it already, ignoring case; otherwise remembers it.
    private static void reportDuplicate(String content,
                                        TemplateReference id,
                                        Map<String, TemplateReference> seen,
                                        String kind,
                                        List<Problem> problems) {
        if (id == null || id.value().isEmpty()) {
            return;
        }

        String lowerId = id.value().toLowerCase(Locale.ROOT);
        TemplateReference first = seen.putIfAbsent(lowerId, id);
        if (first == null) {
            return;
        }

        String beforeFirst = content.substring(0, first.offset());
        long firstLine = Strings.count(beforeFirst, '\n') + 1;
        problems.add(new Problem(Check.DUPLICATE_ID,
                                 kind
                                                     + " id '"
                                                     + id.value()
                                                     + "' is already used on line "
                                                     + firstLine
                                                     + "; Tapestry fails to load the page",
                                 id.offset(),
                                 id.length()));
    }

    /// HTML comments Tapestry sends to the client, marked at their `<!--`: a whole comment can be
    /// too long for a marker attribute. The quick fix needs a comment inside the root element and a
    /// prefix for Tapestry's namespace declared on an enclosing element.
    private static void validateComments(String content, List<Problem> problems) {
        for (RenderedComments.Comment comment : RenderedComments.find(content)) {
            String message;
            Fix fix = null;
            if (comment.insideRoot()) {
                message = "Tapestry sends this comment to the client; inside <t:remove> it stays on the server";
                if (comment.prefix() != null) {
                    fix = Fix.WRAP_IN_REMOVE;
                }
            }
            else {
                message = "Tapestry sends this comment to the client; "
                          + "move it into the root element, inside <t:remove>, to keep it on the server";
            }

            problems.add(new Problem(Check.RENDERED_COMMENT, message, comment.offset(), "<!--".length(), fix));
        }
    }

    /// An HTML root element, if [RootContainer#wrap(String)] can fix it: an unfinished template
    /// gets no marker whose quick fix would do nothing. A root with `t:type` can also become the
    /// component element itself. Only checks that the fixes apply, without building their text.
    private static void validateRoot(String content, List<Problem> problems) {
        RootContainer.Root finished = RootContainer.finishedRoot(content);
        if (finished == null) {
            return;
        }

        TemplateReference.Tag root = finished.tag();
        String name = root.name();
        int nameOffset = root.nameOffset();
        int nameLength = name.length();
        List<Fix> fixes = new ArrayList<>();
        fixes.add(Fix.WRAP_IN_CONTAINER);
        TemplateReference.Attribute type = RootContainer.componentType(content, root);
        if (type != null) {
            fixes.add(Fix.CONVERT_TO_ELEMENT);
        }

        problems.add(new Problem(Check.ROOT_NOT_CONTAINER,
                                 "Root element <" + name + "> is not wrapped in a <t:container>",
                                 nameOffset,
                                 nameLength,
                                 List.copyOf(fixes)));
    }

    private void validateMessages(IFile template, String content, List<Problem> problems) throws CoreException {
        List<TemplateReference> keys = TemplateReference.messageKeys(content);
        if (keys.isEmpty()) {
            return;
        }

        List<IType> classes = TemplateLocator.findClasses(template, this.monitor);
        if (classes.isEmpty()) {
            return; // whose catalogs?
        }

        Fix fix = null;
        if (NewResource.isApplicable(classes.get(0), NewResource.Kind.MESSAGES)) {
            fix = Fix.ADD_MESSAGE; // not to a library's catalog
        }

        Set<String> sharedKeys = globalKeys();
        Set<String> known = new HashSet<>(sharedKeys);
        for (IType type : classes) {
            for (MessageKey key : MessageCatalogs.keys(type)) {
                String lowerKey = key.key().toLowerCase(Locale.ROOT);
                known.add(lowerKey);
            }
        }

        for (TemplateReference key : keys) {
            String lowerKey = key.value().toLowerCase(Locale.ROOT);
            if (!known.contains(lowerKey)) {
                problems.add(new Problem(Check.MISSING_MESSAGE,
                                         "Message '"
                                                                + key.value()
                                                                + "' not found in the catalogs of "
                                                                + classes.get(0).getElementName()
                                                                + " or the application catalog",
                                         key.offset(),
                                         key.length(),
                                         fix));
            }
        }
    }

    /// Keys every page and component has, lower-cased (Tapestry ignores case): Tapestry's own and
    /// those of the application catalog (`WEB-INF/app.properties`, any locale).
    private Set<String> globalKeys() throws CoreException {
        if (this.globalKeys == null) {
            this.globalKeys = new HashSet<>();
            for (IPackageFragmentRoot root : this.project.getPackageFragmentRoots()) {
                IPackageFragment fragment = root.getPackageFragment(CORE_CATALOG_PACKAGE);
                if (!fragment.exists()) {
                    continue;
                }

                for (Object resource : fragment.getNonJavaResources()) {
                    if (resource instanceof IJarEntryResource entry && entry.getName().equals(CORE_CATALOG)) {
                        try (InputStream in = entry.getContents()) {
                            byte[] bytes = in.readAllBytes();
                            String catalog = new String(bytes, StandardCharsets.UTF_8);
                            addKeys(catalog);
                        }
                        catch (IOException _) {
                            // no core keys then
                        }
                    }
                }
            }

            this.project.getProject().accept((IResourceVisitor) resource -> {
                if (resource instanceof IContainer container) {
                    return !container.isDerived() && !container.isTeamPrivateMember();
                }

                if (resource instanceof IFile file
                    && MessageCatalogs.isCatalog(file)
                    && WEB_INF.equals(file.getParent().getName())) {
                    String catalog = TemplateLocator.read(file, StandardCharsets.UTF_8.name());
                    addKeys(catalog);
                }

                return false;
            }, IResource.DEPTH_INFINITE, IResource.NONE);
        }

        return this.globalKeys;
    }

    private void addKeys(String catalog) {
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(catalog));
        }
        catch (IOException | IllegalArgumentException _) {
            // keep what was read
        }

        for (String key : properties.stringPropertyNames()) {
            String lowerKey = key.toLowerCase(Locale.ROOT);
            this.globalKeys.add(lowerKey);
        }
    }

    private Model model(IType type) throws CoreException {
        Model model = this.models.get(type);
        if (model == null) {
            Set<String> parameters = new HashSet<>();
            List<String> required = new ArrayList<>();
            for (ComponentParameters.Parameter parameter : ComponentParameters.of(type, this.monitor)) {
                String lowerName = parameter.name().toLowerCase(Locale.ROOT);
                parameters.add(lowerName);
                if (parameter.required() && !parameter.defaulted()) {
                    required.add(parameter.name());
                }
            }

            boolean informal = false;
            boolean implicitMixins = false;
            ITypeHierarchy hierarchy = type.newSupertypeHierarchy(this.monitor);
            for (IType current = type; current != null; current = hierarchy.getSuperclass(current)) {
                informal |= JavaSources.annotation(current.getAnnotations(), "SupportsInformalParameters") != null;
                for (IField field : current.getFields()) {
                    implicitMixins |= JavaSources.annotation(field.getAnnotations(), "Mixin") != null;
                }
            }

            model = new Model(parameters, required, informal, implicitMixins);
            this.models.put(type, model);
        }

        return model;
    }

    private static boolean hasNoReferences(IType type, String id) {
        try {
            return ComponentIds.references(type, id).isEmpty();
        }
        catch (CoreException _) {
            return false;
        }
    }

    /// Segments of property expressions Tapestry can't resolve: it fails to load the page. Silent
    /// for templates whose class has subclasses, which may render it with their own properties.
    private void validateExpressions(String content, List<IType> classes, List<Problem> problems) throws CoreException {
        if (classes.isEmpty()) {
            return;
        }

        for (TemplateExpressions.Expression expression : TemplateExpressions.find(content)) {
            if (this.monitor.isCanceled()) {
                return;
            }

            if (expression.parameter() != null && !takesExpression(expression)) {
                continue;
            }

            for (List<TemplateExpressions.Segment> chain : TemplateExpressions.chains(expression)) {
                PropertyChecker.Failure failure = failure(classes, chain);
                if (failure != null) {
                    Problem problem = propertyProblem(failure);
                    problems.add(problem);
                }
            }
        }
    }

    /// How `chain` fails from every class of the template, or `null` if it resolves from one of
    /// them, can't be checked, or a class has subclasses.
    private PropertyChecker.Failure failure(List<IType> classes,
                                            List<TemplateExpressions.Segment> chain) throws CoreException {
        PropertyChecker.Failure first = null;
        for (IType root : classes) {
            PropertyChecker.Failure failure = this.properties.check(root, chain);
            if (failure == null) {
                return null;
            }

            if (first == null) {
                first = failure;
            }
        }

        for (IType root : classes) {
            if (this.properties.hasSubclasses(root)) {
                return null;
            }
        }

        return first;
    }

    private static Problem propertyProblem(PropertyChecker.Failure failure) {
        TemplateExpressions.Segment segment = failure.segment();
        String name = segment.name();
        String typeName = failure.type().getTypeQualifiedName('.');
        String message;
        if (failure.method()) {
            message = "'" + name + "' is a method of " + typeName + "; Tapestry calls it only as " + name + "()";
        }
        else if (failure.otherArguments()) {
            String arguments = segment.arguments() + " arguments";
            if (segment.arguments() == 1) {
                arguments = "1 argument";
            }

            message =
                typeName + " has no method '" + name + "()' with " + arguments + "; Tapestry fails to load the page";
        }
        else if (segment.call()) {
            message = typeName + " has no method '" + name + "()'; Tapestry fails to load the page";
        }
        else {
            message = typeName + " has no property '" + name + "'; Tapestry fails to load the page";
        }

        return new Problem(Check.UNKNOWN_PROPERTY, message, segment.offset(), name.length());
    }

    /// Whether the parameter of `expression` binds values without a prefix as property expressions.
    private boolean takesExpression(TemplateExpressions.Expression expression) throws CoreException {
        String component = expression.component();
        String parameterName = expression.parameter();
        String key = component.toLowerCase(Locale.ROOT) + "/" + parameterName.toLowerCase(Locale.ROOT);
        Boolean known = this.propertyParameters.get(key);
        if (known != null) {
            return known;
        }

        boolean result = false;
        if (!isDynamic(component)) {
            List<IType> types = this.resolver.resolve(ComponentResolver.Kind.COMPONENT, component);
            if (!types.isEmpty()) {
                IType type = types.get(0);
                ComponentParameters.Parameter parameter = ComponentParameters.find(type, parameterName, this.monitor);
                result = parameter != null && parameter.defaultPrefix().equalsIgnoreCase("prop");
            }
        }

        this.propertyParameters.put(key, result);
        return result;
    }

    /// Names built at runtime (`t:type="${…}"`) can't be checked.
    private static boolean isDynamic(String name) {
        return name.contains("$") || name.contains(":");
    }

    private void report(List<Problem> problems, Check check, TemplateReference reference, String message) {
        if (this.checks.contains(check)) {
            problems.add(new Problem(check, message, reference.offset(), reference.length()));
        }
    }

    /// Whether `project` uses Tapestry at all; other projects may have `.tml` files of their own.
    public static boolean usesTapestry(IJavaProject project) throws CoreException {
        return project.exists() && project.findType("org.apache.tapestry5.annotations.Parameter") != null;
    }

    /// The Java project of `file`, or `null`.
    public static IJavaProject javaProject(IFile file) {
        IJavaProject project = JavaCore.create(file.getProject());
        if (!project.exists()) {
            return null;
        }

        return project;
    }
}
