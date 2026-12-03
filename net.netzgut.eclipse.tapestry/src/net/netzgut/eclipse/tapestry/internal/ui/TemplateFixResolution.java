package net.netzgut.eclipse.tapestry.internal.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.filebuffers.FileBuffers;
import org.eclipse.core.filebuffers.ITextFileBuffer;
import org.eclipse.core.filebuffers.ITextFileBufferManager;
import org.eclipse.core.filebuffers.LocationKind;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IMarker;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.jdt.core.IType;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.IMarkerResolution;
import org.eclipse.ui.IMarkerResolutionGenerator2;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.views.markers.WorkbenchMarkerResolution;

import net.netzgut.eclipse.tapestry.internal.core.AttributeRemoval;
import net.netzgut.eclipse.tapestry.internal.core.MessageCatalogs;
import net.netzgut.eclipse.tapestry.internal.core.NewResource;
import net.netzgut.eclipse.tapestry.internal.core.RenderedComments;
import net.netzgut.eclipse.tapestry.internal.core.RootContainer;
import net.netzgut.eclipse.tapestry.internal.core.TemplateEdit;
import net.netzgut.eclipse.tapestry.internal.core.TemplateLocator;
import net.netzgut.eclipse.tapestry.internal.core.TemplateValidation;
import net.netzgut.eclipse.tapestry.internal.core.TemplateValidator;

/// A quick fix of a template problem, named by the marker's [TemplateValidation#FIX] attribute:
/// remove an attribute Tapestry ignores, wrap the root element in a `<t:container>` or turn it into
/// the element of its component, add a missing message key to the catalog of the template's class,
/// or wrap a comment in `<t:remove>`.
///
/// Edits go through the file buffer, so an open editor shows them; a file without unsaved changes is
/// saved right away. Several fixes in one template are applied from the end backwards, so the
/// offsets of the others stay valid.
public final class TemplateFixResolution extends WorkbenchMarkerResolution {

    /// Registered in plugin.xml for all template problems; offers a fix where the marker names one.
    public static final class Generator implements IMarkerResolutionGenerator2 {

        @Override
        public boolean hasResolutions(IMarker marker) {
            List<TemplateValidator.Fix> fixes = fixes(marker);
            return !fixes.isEmpty();
        }

        @Override
        public IMarkerResolution[] getResolutions(IMarker marker) {
            List<IMarkerResolution> resolutions = new ArrayList<>();
            for (TemplateValidator.Fix fix : fixes(marker)) {
                resolutions.add(new TemplateFixResolution(marker, fix));
            }

            return resolutions.toArray(IMarkerResolution[]::new);
        }
    }

    private final IMarker               marker;
    private final TemplateValidator.Fix fix;

    private TemplateFixResolution(IMarker marker, TemplateValidator.Fix fix) {
        this.marker = marker;
        this.fix = fix;
    }

    @Override
    public String getLabel() {
        return switch (this.fix) {
            case REMOVE_ATTRIBUTE -> "Remove the attribute Tapestry ignores";
            case WRAP_IN_CONTAINER -> "Wrap root element in <t:container>";
            case ADD_MESSAGE -> "Add the missing key to the catalog";
            case WRAP_IN_REMOVE -> "Wrap comment in <t:remove>";
            case CONVERT_TO_ELEMENT -> "Turn root element into the component's element";
        };
    }

    @Override
    public String getDescription() {
        return switch (this.fix) {
            case REMOVE_ATTRIBUTE -> "Removes the attribute and the whitespace before it. The component has no such "
                                     + "parameter and takes no informal parameters, so the attribute has no effect.";
            case WRAP_IN_CONTAINER -> "Moves the Tapestry namespace declarations to a new <t:container> around the root "
                                      + "element and indents the root element one level.";
            case ADD_MESSAGE -> "Appends the key with an empty value to the catalog of the page or component, "
                                + "creating the catalog if needed, and opens the catalog to fill in the text.";
            case WRAP_IN_REMOVE -> "Tapestry drops the content of <t:remove> while parsing the template, so the "
                                   + "comment no longer reaches the client.";
            case CONVERT_TO_ELEMENT -> "Replaces the HTML element and its t:type with an element named after the "
                                       + "component type, e.g. <div t:type=\"layout/main\"> with <t:layout.main>. "
                                       + "Tapestry renders the same.";
        };
    }

    /// The Tapestry logo, to tell these fixes apart from those of the editor.
    @Override
    public Image getImage() {
        return TapestryImages.logo();
    }

    @Override
    public IMarker[] findOtherMarkers(IMarker[] markers) {
        List<IMarker> others = new ArrayList<>();
        for (IMarker other : markers) {
            List<TemplateValidator.Fix> otherFixes = fixes(other);
            if (!other.equals(this.marker) && otherFixes.contains(this.fix)) {
                others.add(other);
            }
        }

        return others.toArray(IMarker[]::new);
    }

    @Override
    public void run(IMarker problem) {
        IMarker[] problems = { problem };
        run(problems, new NullProgressMonitor());
    }

    @Override
    public void run(IMarker[] problems, IProgressMonitor monitor) {
        Map<IFile, List<IMarker>> byTemplate = new LinkedHashMap<>();
        for (IMarker problem : problems) {
            if (problem.getResource() instanceof IFile file) {
                byTemplate.computeIfAbsent(file, _ -> new ArrayList<>()) //
                          .add(problem);
            }
        }

        if (this.fix == TemplateValidator.Fix.ADD_MESSAGE) {
            addMessages(byTemplate, monitor);
            return;
        }

        for (Map.Entry<IFile, List<IMarker>> entry : byTemplate.entrySet()) {
            IFile template = entry.getKey();
            List<IMarker> templateProblems = entry.getValue();
            fix(template, templateProblems, monitor);
        }
    }

    private void fix(IFile template, List<IMarker> problems, IProgressMonitor monitor) {
        Comparator<IMarker> byStart = Comparator.comparingInt(problem -> problem.getAttribute(IMarker.CHAR_START, -1));
        Comparator<IMarker> lastToFirst = byStart.reversed();
        List<IMarker> lastFirst = new ArrayList<>(problems);
        lastFirst.sort(lastToFirst);
        try {
            Edited<List<IMarker>> edited = editBuffer(template, monitor, document -> {
                List<IMarker> fixed = new ArrayList<>();
                for (IMarker problem : lastFirst) {
                    String content = document.get();
                    TemplateEdit edit = edit(content, problem);
                    if (edit != null) {
                        document.replace(edit.offset(), edit.length(), edit.text());
                        fixed.add(problem);
                    }
                }

                if (fixed.isEmpty()) {
                    return null;
                }

                return fixed;
            });

            // Unsaved fixes keep their markers until the save revalidates; a revert brings the problems back
            if (edited != null && edited.saved()) {
                for (IMarker problem : edited.result()) {
                    problem.delete();
                }
            }
        }
        catch (CoreException | BadLocationException e) {
            ILog.of(TemplateFixResolution.class).error("Fixing " + template.getFullPath() + " failed", e);
        }
    }

    /// Adds the keys of all markers to the catalogs of their templates' classes and opens the first
    /// changed catalog, where the new values are still empty. The markers go when the changed
    /// catalog revalidates the templates.
    private static void addMessages(Map<IFile, List<IMarker>> byTemplate, IProgressMonitor monitor) {
        Map<IFile, Set<String>> keysByCatalog = new LinkedHashMap<>();
        Map<IFile, IType> owners = new LinkedHashMap<>();
        for (Map.Entry<IFile, List<IMarker>> entry : byTemplate.entrySet()) {
            IFile template = entry.getKey();
            try {
                List<IType> classes = TemplateLocator.findClasses(template, monitor);
                if (classes.isEmpty()) {
                    continue;
                }

                IType owner = classes.get(0);
                IFile catalog = MessageCatalogs.baseCatalog(owner);
                owners.putIfAbsent(catalog, owner);
                Set<String> keys = keysByCatalog.computeIfAbsent(catalog, _ -> new LinkedHashSet<>());
                for (IMarker problem : entry.getValue()) {
                    String key = problem.getAttribute(TemplateValidation.MARKED_TEXT, "");
                    if (!key.isEmpty()) {
                        keys.add(key);
                    }
                }
            }
            catch (CoreException e) {
                String message = "Finding the catalog of " + template.getFullPath() + " failed";
                ILog.of(TemplateFixResolution.class).error(message, e);
            }
        }

        FileLocation added = null;
        for (Map.Entry<IFile, Set<String>> entry : keysByCatalog.entrySet()) {
            IFile catalog = entry.getKey();
            List<String> keys = List.copyOf(entry.getValue());
            try {
                if (!catalog.exists()) {
                    IType owner = owners.get(catalog);
                    NewResource.create(owner, NewResource.Kind.MESSAGES, monitor);
                }

                Edited<MessageCatalogs.KeyAddition> edited = editBuffer(catalog, monitor, document -> {
                    String content = document.get();
                    MessageCatalogs.KeyAddition addition = MessageCatalogs.addKeys(content, keys);
                    if (addition != null) {
                        TemplateEdit edit = addition.edit();
                        document.replace(edit.offset(), edit.length(), edit.text());
                    }

                    return addition;
                });

                if (edited != null && added == null) {
                    int valueOffset = edited.result().valueOffset();
                    added = new FileLocation(catalog, valueOffset, 0, -1);
                }
            }
            catch (CoreException | BadLocationException e) {
                ILog.of(TemplateFixResolution.class).error("Adding keys to " + catalog.getFullPath() + " failed", e);
            }
        }

        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (added != null && window != null && window.getActivePage() != null) {
            IWorkbenchPage page = window.getActivePage();
            HandlerSupport.open(page, added);
        }
    }

    private interface DocumentEdit<T> {

        /// @return what was changed, or `null` if nothing was
        T apply(IDocument document) throws BadLocationException;
    }

    /// @param result what [DocumentEdit] returned
    /// @param saved whether the buffer was saved
    private record Edited<T>(T result, //
                             boolean saved) {
    }

    /// Edits `file` through its buffer, so an open editor shows the change. A file without unsaved
    /// changes before is saved.
    ///
    /// @return `null` if the edit changed nothing
    private static <T> Edited<T> editBuffer(IFile file,
                                            IProgressMonitor monitor,
                                            DocumentEdit<T> edit) throws CoreException, BadLocationException {
        ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
        IPath path = file.getFullPath();
        manager.connect(path, LocationKind.IFILE, monitor);
        try {
            ITextFileBuffer buffer = manager.getTextFileBuffer(path, LocationKind.IFILE);
            boolean unsaved = buffer.isDirty();
            IDocument document = buffer.getDocument();
            T result = edit.apply(document);
            if (result == null) {
                return null;
            }

            if (!unsaved) {
                buffer.commit(monitor, false);
            }

            return new Edited<>(result, !unsaved);
        }
        finally {
            manager.disconnect(path, LocationKind.IFILE, monitor);
        }
    }

    /// The edit fixing `problem`; `null` if the template no longer matches the marker.
    private TemplateEdit edit(String content, IMarker problem) {
        return switch (this.fix) {
            case REMOVE_ATTRIBUTE -> {
                int start = problem.getAttribute(IMarker.CHAR_START, -1);
                String name = problem.getAttribute(TemplateValidation.MARKED_TEXT, "");
                yield AttributeRemoval.remove(content, start, name);
            }
            case WRAP_IN_CONTAINER -> RootContainer.wrap(content);
            case ADD_MESSAGE -> null; // edits the catalog, see addMessages
            case WRAP_IN_REMOVE -> {
                int start = problem.getAttribute(IMarker.CHAR_START, -1);
                yield RenderedComments.wrap(content, start);
            }
            case CONVERT_TO_ELEMENT -> RootContainer.toComponentElement(content);
        };
    }

    /// The fixes `marker` names; empty for other markers.
    private static List<TemplateValidator.Fix> fixes(IMarker marker) {
        List<TemplateValidator.Fix> fixes = new ArrayList<>();
        try {
            if (!TemplateValidation.MARKER.equals(marker.getType())) {
                return fixes;
            }
        }
        catch (CoreException _) {
            return fixes;
        }

        String names = marker.getAttribute(TemplateValidation.FIX, "");
        for (String name : names.split(TemplateValidation.FIX_SEPARATOR)) {
            for (TemplateValidator.Fix fix : TemplateValidator.Fix.values()) {
                if (fix.name().equals(name)) {
                    fixes.add(fix);
                }
            }
        }

        return fixes;
    }
}
