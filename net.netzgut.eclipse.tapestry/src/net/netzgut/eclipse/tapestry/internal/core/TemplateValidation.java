package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceChangeEvent;
import org.eclipse.core.resources.IResourceChangeListener;
import org.eclipse.core.resources.IResourceDelta;
import org.eclipse.core.resources.IResourceVisitor;
import org.eclipse.core.resources.ISaveContext;
import org.eclipse.core.resources.ISaveParticipant;
import org.eclipse.core.resources.ISavedState;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.JavaCore;
import org.osgi.framework.Bundle;
import org.osgi.framework.FrameworkUtil;
import org.osgi.service.prefs.BackingStoreException;

/// Keeps the problem markers of templates up to date, in a background job: a template when it is
/// saved, all templates of a project when its Java code or message catalogs change (a component may
/// have been added or renamed). A severity change only touches the markers of its check, and only a
/// check turned on validates all templates again. Saved templates go first, also in the middle of
/// validating all of them.
///
/// Markers persist across sessions. On start, only the changes since the last session are validated,
/// as a save participant receives them. All templates are validated on the first start and after the
/// bundle changed, as the checks may have changed with it.
///
/// Only templates in source folders of Java projects using Tapestry are validated, so copies in
/// output folders (`target/classes`) get no markers.
public final class TemplateValidation
    implements
        IResourceChangeListener,
        IEclipsePreferences.IPreferenceChangeListener {

    public static final String MARKER = "net.netzgut.eclipse.tapestry.templateProblem";

    /// Marker attribute naming the [TemplateValidator.Check].
    public static final String CHECK = "check";

    /// Marker attribute naming the [TemplateValidator.Fix]es of the problem, separated by
    /// [#FIX_SEPARATOR], if it has any.
    public static final String FIX = "fix";

    public static final String FIX_SEPARATOR = ",";

    /// Marker attribute holding the marked text as validated, so a quick fix can tell whether the
    /// template still has it at the marker's position.
    public static final String MARKED_TEXT = "markedText";

    public static final TemplateValidation INSTANCE = new TemplateValidation();

    /// Waits for further changes, e.g. while a refactoring touches many files.
    private static final long DELAY_MS = 500;

    /// Instance preference holding the bundle version all templates were last validated with.
    private static final String VALIDATED_VERSION = "validation.validatedVersion";

    /// Asks the workspace to keep the changes of a session for the next start.
    private static final ISaveParticipant SAVE_PARTICIPANT = new ISaveParticipant() {

        @Override
        public void saving(ISaveContext context) {
            context.needDelta();
        }

        @Override
        public void prepareToSave(ISaveContext context) {
            // nothing to prepare
        }

        @Override
        public void doneSaving(ISaveContext context) {
            // nothing to clean up
        }

        @Override
        public void rollback(ISaveContext context) {
            // nothing to undo
        }
    };

    /// What a severity change does to the markers of its check.
    enum SeverityChange {

        NONE,
        /// Warning and error: the markers stay, with the new severity.
        SEVERITY,
        /// Turned off: the markers go.
        REMOVE,
        /// Turned on: all templates are validated for the check.
        VALIDATE;

        static SeverityChange of(String before, String after) {
            if (before.equals(after)) {
                return NONE;
            }

            if (TapestryPreferences.IGNORE.equals(after)) {
                return REMOVE;
            }

            if (TapestryPreferences.IGNORE.equals(before)) {
                return VALIDATE;
            }

            return SEVERITY;
        }
    }

    private final Set<IFile>                   pendingFiles    = new LinkedHashSet<>();
    private final Set<IProject>                pendingProjects = new LinkedHashSet<>();
    /// Checks turned on: every template is validated for them alone.
    private final Set<TemplateValidator.Check> pendingChecks   = EnumSet.noneOf(TemplateValidator.Check.class);
    /// Checks whose severity changed or that were turned off: their markers are updated or removed.
    private final Set<TemplateValidator.Check> pendingMarkers  = EnumSet.noneOf(TemplateValidator.Check.class);
    private final Job                          job             = Job.create("Validating Tapestry templates", this::run);
    /// The bundle version to remember once all templates are validated; `null` if that isn't due.
    private String                             fullVersion;

    private TemplateValidation() {
        // Shown in the Progress view, so a full validation can be followed and canceled
        this.job.setPriority(Job.DECORATE);
    }

    public void start() {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        workspace.addResourceChangeListener(this, IResourceChangeEvent.POST_CHANGE);
        IEclipsePreferences preferences = InstanceScope.INSTANCE.getNode(TapestryPreferences.QUALIFIER);
        preferences.addPreferenceChangeListener(this);

        ISavedState savedState = null;
        try {
            savedState = workspace.addSaveParticipant(TapestryPreferences.QUALIFIER, SAVE_PARTICIPANT);
        }
        catch (CoreException e) {
            ILog.of(TemplateValidation.class).error("Registering for the changes between sessions failed", e);
        }

        Bundle bundle = FrameworkUtil.getBundle(TemplateValidation.class);
        String bundleVersion = bundle.getVersion().toString();
        String validatedVersion = preferences.get(VALIDATED_VERSION, null);
        if (needsFullValidation(savedState != null, validatedVersion, bundleVersion)) {
            validateAll(bundleVersion);
        }
        else {
            savedState.processResourceChangeEvents(this);
        }
    }

    public void stop() {
        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        workspace.removeResourceChangeListener(this);
        workspace.removeSaveParticipant(TapestryPreferences.QUALIFIER);
        InstanceScope.INSTANCE.getNode(TapestryPreferences.QUALIFIER).removePreferenceChangeListener(this);
        this.job.cancel();
    }

    /// Whether to validate all templates on start: without the changes since the last session, or
    /// if they were last validated with another version of the bundle, or never.
    static boolean needsFullValidation(boolean hasSavedState, String validatedVersion, String bundleVersion) {
        return !hasSavedState || !bundleVersion.equals(validatedVersion);
    }

    /// Remembers that all templates are validated with `version`.
    private static void rememberFullValidation(String version) {
        IEclipsePreferences preferences = InstanceScope.INSTANCE.getNode(TapestryPreferences.QUALIFIER);
        preferences.put(VALIDATED_VERSION, version);
        try {
            preferences.flush();
        }
        catch (BackingStoreException e) {
            ILog.of(TemplateValidation.class).error("Saving the validated version failed", e);
        }
    }

    /// Revalidates the templates of all open projects.
    public void validateAll() {
        validateAll(null);
    }

    /// Revalidates the templates of all open projects, and remembers `version` once done unless it
    /// is `null`.
    private void validateAll(String version) {
        synchronized (this) {
            if (version != null) {
                this.fullVersion = version;
            }

            for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
                if (project.isOpen()) {
                    this.pendingProjects.add(project);
                }
            }
        }

        this.job.schedule(DELAY_MS);
    }

    @Override
    public void preferenceChange(IEclipsePreferences.PreferenceChangeEvent event) {
        String key = event.getKey();
        TemplateValidator.Check check = TemplateValidator.Check.forPreference(key);
        if (check == null) {
            return;
        }

        String before = TapestryPreferences.severity(key, event.getOldValue());
        String after = TapestryPreferences.severity(key, event.getNewValue());
        SeverityChange change = SeverityChange.of(before, after);
        if (change == SeverityChange.NONE) {
            return;
        }

        synchronized (this) {
            schedule(change, check, this.pendingChecks, this.pendingMarkers);
        }

        this.job.schedule(DELAY_MS);
    }

    /// Records `change` of `check` in the pending `checks` and `markers`. A check waiting to be
    /// validated stays so on a new severity, as validation applies the severity of its run.
    static void schedule(SeverityChange change,
                         TemplateValidator.Check check,
                         Set<TemplateValidator.Check> checks,
                         Set<TemplateValidator.Check> markers) {
        switch (change) {
            case NONE -> {
                // nothing to do
            }
            case SEVERITY -> {
                if (!checks.contains(check)) {
                    markers.add(check);
                }
            }
            case REMOVE -> {
                markers.add(check);
                checks.remove(check);
            }
            case VALIDATE -> {
                checks.add(check);
                markers.remove(check);
            }
        }
    }

    @Override
    public void resourceChanged(IResourceChangeEvent event) {
        IResourceDelta delta = event.getDelta();
        if (delta == null) {
            return;
        }

        Set<IFile> files = new LinkedHashSet<>();
        Set<IProject> projects = new LinkedHashSet<>();
        try {
            delta.accept(child -> {
                IResource resource = child.getResource();
                if (resource instanceof IProject project) {
                    // Opened, or a new project: all of it
                    if ((child.getFlags() & IResourceDelta.OPEN) != 0 || child.getKind() == IResourceDelta.ADDED) {
                        if (project.isOpen()) {
                            projects.add(project);
                        }

                        return false;
                    }

                    return true;
                }

                if (!(resource instanceof IFile file)) {
                    return true;
                }

                boolean changed = child.getKind() == IResourceDelta.ADDED
                                  || child.getKind() == IResourceDelta.REMOVED
                                  || (child.getFlags() & (IResourceDelta.CONTENT | IResourceDelta.REPLACED)) != 0;
                if (!changed) {
                    return false; // only markers changed, e.g. ours
                }

                if (RelatedFiles.isTemplate(file)) {
                    if (child.getKind() != IResourceDelta.REMOVED) {
                        files.add(file);
                    }
                }
                else if (isJavaOrCatalog(file)) {
                    projects.add(file.getProject());
                }

                return false;
            });
        }
        catch (CoreException e) {
            ILog.of(TemplateValidation.class).error("Collecting changed templates failed", e);
        }

        if (files.isEmpty() && projects.isEmpty()) {
            return;
        }

        synchronized (this) {
            this.pendingFiles.addAll(files);
            this.pendingProjects.addAll(projects);
        }

        this.job.schedule(DELAY_MS);
    }

    private static boolean isJavaOrCatalog(IFile file) {
        String extension = file.getFileExtension();
        return "java".equals(extension)
               || "class".equals(extension)
               || "jar".equals(extension)
               || MessageCatalogs.isCatalog(file)
               || ".classpath".equals(file.getName());
    }

    private IStatus run(IProgressMonitor monitor) {
        List<IProject> projects;
        Set<TemplateValidator.Check> addedChecks;
        Set<TemplateValidator.Check> changedChecks;
        String completedVersion;

        synchronized (this) {
            completedVersion = this.fullVersion;
            this.fullVersion = null;
            projects = new ArrayList<>(this.pendingProjects);
            this.pendingProjects.clear();
            addedChecks = EnumSet.copyOf(this.pendingChecks);
            this.pendingChecks.clear();
            changedChecks = EnumSet.copyOf(this.pendingMarkers);
            this.pendingMarkers.clear();
        }

        Map<TemplateValidator.Check, Integer> severities = severities();
        Set<TemplateValidator.Check> allChecks = EnumSet.allOf(TemplateValidator.Check.class);
        Map<IProject, List<IFile>> fully = new LinkedHashMap<>();
        for (IProject project : projects) {
            fully.put(project, templatesOf(project));
        }

        addedChecks.retainAll(severities.keySet());
        Map<IProject, List<IFile>> forAddedChecks = new LinkedHashMap<>();
        if (!addedChecks.isEmpty()) {
            for (IProject project : ResourcesPlugin.getWorkspace().getRoot().getProjects()) {
                if (!projects.contains(project)) {
                    forAddedChecks.put(project, templatesOf(project));
                }
            }
        }

        // One unit per template of whole projects; saved templates are too few to count
        int total = count(fully) + count(forAddedChecks);
        monitor.beginTask(this.job.getName(), total);
        // Facts about types, shared by the validators of all projects in this run
        TypeCache types = new TypeCache(cancellation(monitor));
        try {
            updateMarkers(changedChecks, severities);
            validatePendingFiles(severities, types, monitor);
            for (var entry : fully.entrySet()) {
                validate(entry.getKey(), entry.getValue(), severities, allChecks, types, monitor, true);
            }

            for (var entry : forAddedChecks.entrySet()) {
                validate(entry.getKey(), entry.getValue(), severities, addedChecks, types, monitor, true);
            }
        }
        catch (OperationCanceledException e) {
            return Status.CANCEL_STATUS;
        }

        finally {
            monitor.done();
        }

        if (completedVersion != null) {
            rememberFullValidation(completedVersion);
        }

        return Status.OK_STATUS;
    }

    private static int count(Map<IProject, List<IFile>> templates) {
        int count = 0;
        for (List<IFile> files : templates.values()) {
            count += files.size();
        }

        return count;
    }

    /// A monitor that only passes on cancellation, for the JDT calls below the job: they start
    /// tasks of their own on the monitor they get, which would reset the job's progress.
    private static IProgressMonitor cancellation(IProgressMonitor monitor) {
        return new NullProgressMonitor() {

            @Override
            public boolean isCanceled() {
                return monitor.isCanceled();
            }
        };
    }

    /// Validates the templates saved since the last call for all checks.
    private void validatePendingFiles(Map<TemplateValidator.Check, Integer> severities,
                                      TypeCache types,
                                      IProgressMonitor monitor) {
        List<IFile> files;
        synchronized (this) {
            files = new ArrayList<>(this.pendingFiles);
            this.pendingFiles.clear();
        }

        Map<IProject, List<IFile>> byProject = new LinkedHashMap<>();
        for (IFile file : files) {
            byProject.computeIfAbsent(file.getProject(), _ -> new ArrayList<>()) //
                     .add(file);
        }

        Set<TemplateValidator.Check> allChecks = EnumSet.allOf(TemplateValidator.Check.class);
        for (Map.Entry<IProject, List<IFile>> entry : byProject.entrySet()) {
            IProject project = entry.getKey();
            List<IFile> templates = entry.getValue();
            validate(project, templates, severities, allChecks, types, monitor, false);
        }
    }

    /// Sets the severity of the markers of `checks`, or removes them for checks turned off.
    private static void updateMarkers(Set<TemplateValidator.Check> checks,
                                      Map<TemplateValidator.Check, Integer> severities) {
        if (checks.isEmpty()) {
            return;
        }

        IWorkspace workspace = ResourcesPlugin.getWorkspace();
        try {
            workspace.run(_ -> {
                IMarker[] markers = workspace.getRoot().findMarkers(MARKER, false, IResource.DEPTH_INFINITE);
                for (IMarker marker : markers) {
                    TemplateValidator.Check check = checkOf(marker);
                    if (check == null || !checks.contains(check)) {
                        continue;
                    }

                    Integer severity = severities.get(check);
                    if (severity == null) {
                        marker.delete();
                    }
                    else {
                        marker.setAttribute(IMarker.SEVERITY, severity);
                    }
                }
            }, null, IWorkspace.AVOID_UPDATE, null);
        }
        catch (CoreException e) {
            ILog.of(TemplateValidation.class).error("Updating template markers failed", e);
        }
    }

    private static TemplateValidator.Check checkOf(IMarker marker) {
        String name = marker.getAttribute(CHECK, "");
        for (TemplateValidator.Check check : TemplateValidator.Check.values()) {
            if (check.name().equals(name)) {
                return check;
            }
        }

        return null;
    }

    /// Validates `templates` for those of `scope` that are enabled, and replaces their markers of
    /// `scope`. With `yieldToSaves`, templates saved meanwhile are validated first.
    ///
    /// @param types shared by all projects validated in the same run
    /// @throws OperationCanceledException if the job is canceled
    private void validate(IProject project,
                          Collection<IFile> templates,
                          Map<TemplateValidator.Check, Integer> severities,
                          Set<TemplateValidator.Check> scope,
                          TypeCache types,
                          IProgressMonitor monitor,
                          boolean yieldToSaves) {
        try {
            if (!project.isOpen()) {
                return;
            }

            Set<TemplateValidator.Check> checks = EnumSet.noneOf(TemplateValidator.Check.class);
            checks.addAll(severities.keySet());
            checks.retainAll(scope);
            IJavaProject javaProject = JavaCore.create(project);
            boolean active = !checks.isEmpty() && TemplateValidator.usesTapestry(javaProject);
            TemplateValidator validator;
            if (active) {
                IProgressMonitor cancellation = cancellation(monitor);
                validator = new TemplateValidator(javaProject, checks, types, cancellation);
            }
            else {
                validator = null;
            }

            Set<IContainer> sourceFolders;
            if (javaProject.exists()) {
                List<IContainer> folders = RelatedFiles.sourceFolders(javaProject);
                sourceFolders = new LinkedHashSet<>(folders);
            }
            else {
                sourceFolders = Set.of();
            }

            if (yieldToSaves) {
                monitor.subTask(project.getName());
            }

            for (IFile template : templates) {
                if (monitor.isCanceled()) {
                    throw new OperationCanceledException();
                }

                if (yieldToSaves) {
                    validatePendingFiles(severities, types, monitor);
                    monitor.subTask(project.getName()); // again, after saved templates of other projects
                    monitor.worked(1);
                }

                if (template.exists()) {
                    boolean inSource =
                        sourceFolders.stream()
                                     .anyMatch(folder -> folder.getFullPath().isPrefixOf(template.getFullPath()));
                    List<TemplateValidator.Problem> problems;
                    if (validator != null && inSource) {
                        String content = TemplateLocator.read(template);
                        problems = validator.validate(template, content);
                    }
                    else {
                        problems = List.of();
                    }

                    update(template, problems, severities, scope);
                }
            }
        }
        catch (CoreException e) {
            if (project.isOpen()) {
                ILog.of(TemplateValidation.class).error("Validating templates of " + project.getName() + " failed", e);
            }
        }
    }

    /// Replaces the template's markers of the checks in `scope`, unless they are the same already.
    private static void update(IFile template,
                               List<TemplateValidator.Problem> problems,
                               Map<TemplateValidator.Check, Integer> severities,
                               Set<TemplateValidator.Check> scope) throws CoreException {
        IMarker[] markers = template.findMarkers(MARKER, false, IResource.DEPTH_ZERO);
        List<IMarker> inScope = new ArrayList<>();
        for (IMarker marker : markers) {
            TemplateValidator.Check check = checkOf(marker);
            if (check == null || scope.contains(check)) {
                inScope.add(marker);
            }
        }

        IMarker[] existing = inScope.toArray(IMarker[]::new);
        if (existing.length == 0 && problems.isEmpty()) {
            return;
        }

        String content;
        if (problems.isEmpty()) {
            content = "";
        }
        else {
            content = TemplateLocator.read(template);
        }

        if (same(existing, problems, severities, content)) {
            return;
        }

        IWorkspace workspace = template.getWorkspace();
        ISchedulingRule markerRule = workspace.getRuleFactory().markerRule(template);
        workspace.run(_ -> {
            for (IMarker marker : existing) {
                marker.delete();
            }

            for (TemplateValidator.Problem problem : problems) {
                Integer severity = severities.get(problem.check());
                int lineNumber = line(content, problem.offset());
                int start = problem.offset();
                int end = start + problem.length();
                String check = problem.check().name();
                String message = problem.message();
                String markedText = markedText(content, problem);
                Map<String, Object> attributes = new HashMap<>();
                attributes.put(IMarker.MESSAGE, message);
                attributes.put(IMarker.SEVERITY, severity);
                attributes.put(IMarker.CHAR_START, start);
                attributes.put(IMarker.CHAR_END, end);
                attributes.put(IMarker.LINE_NUMBER, lineNumber);
                attributes.put(CHECK, check);
                attributes.put(MARKED_TEXT, markedText);
                if (!problem.fixes().isEmpty()) {
                    String fixNames = fixNames(problem);
                    attributes.put(FIX, fixNames);
                }

                template.createMarker(MARKER, attributes);
            }
        }, markerRule, IWorkspace.AVOID_UPDATE, null);
    }

    /// The value of [#FIX] for `problem`; empty if it has no fixes.
    private static String fixNames(TemplateValidator.Problem problem) {
        List<String> names = new ArrayList<>();
        for (TemplateValidator.Fix fix : problem.fixes()) {
            names.add(fix.name());
        }

        return String.join(FIX_SEPARATOR, names);
    }

    private static boolean same(IMarker[] markers,
                                List<TemplateValidator.Problem> problems,
                                Map<TemplateValidator.Check, Integer> severities,
                                String content) throws CoreException {
        if (markers.length != problems.size()) {
            return false;
        }

        Set<List<Object>> expected = new HashSet<>();
        for (TemplateValidator.Problem problem : problems) {
            String fix = fixNames(problem);
            String message = problem.message();
            Integer severity = severities.get(problem.check());
            int offset = problem.offset();
            String markedText = markedText(content, problem);
            List<Object> marker = List.of(message, severity, offset, fix, markedText);
            expected.add(marker);
        }

        for (IMarker marker : markers) {
            String message = String.valueOf(marker.getAttribute(IMarker.MESSAGE));
            List<Object> actual = List.of(message,
                                          marker.getAttribute(IMarker.SEVERITY, -1),
                                          marker.getAttribute(IMarker.CHAR_START, -1),
                                          marker.getAttribute(FIX, ""),
                                          marker.getAttribute(MARKED_TEXT, ""));
            if (!expected.contains(actual)) {
                return false;
            }
        }

        return true;
    }

    private static String markedText(String content, TemplateValidator.Problem problem) {
        int start = problem.offset();
        int problemEnd = start + problem.length();
        int end = Math.min(problemEnd, content.length());
        if (start < 0 || start > end) {
            return "";
        }

        return content.substring(start, end);
    }

    private static int line(String content, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < content.length(); i++) {
            if (content.charAt(i) == '\n') {
                line++;
            }
        }

        return line;
    }

    /// The enabled checks and their marker severities.
    private static Map<TemplateValidator.Check, Integer> severities() {
        Map<TemplateValidator.Check, Integer> severities = new EnumMap<>(TemplateValidator.Check.class);
        for (TemplateValidator.Check check : EnumSet.allOf(TemplateValidator.Check.class)) {
            switch (TapestryPreferences.severity(check.preference)) {
                case TapestryPreferences.ERROR -> severities.put(check, IMarker.SEVERITY_ERROR);
                case TapestryPreferences.WARNING -> severities.put(check, IMarker.SEVERITY_WARNING);
            }
        }

        return severities;
    }

    private static List<IFile> templatesOf(IProject project) {
        List<IFile> templates = new ArrayList<>();
        try {
            if (!project.isOpen()) {
                return templates;
            }

            project.accept((IResourceVisitor) resource -> {
                if (resource instanceof IFile file) {
                    if (RelatedFiles.isTemplate(file)) {
                        templates.add(file);
                    }

                    return false;
                }

                return !resource.isDerived() && !resource.isTeamPrivateMember();
            }, IResource.DEPTH_INFINITE, IResource.NONE);
        }
        catch (CoreException e) {
            ILog.of(TemplateValidation.class).error("Listing templates of " + project.getName() + " failed", e);
        }

        return templates;
    }
}
