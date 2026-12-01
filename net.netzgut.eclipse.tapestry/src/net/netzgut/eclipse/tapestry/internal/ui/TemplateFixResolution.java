package net.netzgut.eclipse.tapestry.internal.ui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.swt.graphics.Image;
import org.eclipse.ui.IMarkerResolution;
import org.eclipse.ui.IMarkerResolutionGenerator2;
import org.eclipse.ui.views.markers.WorkbenchMarkerResolution;

import net.netzgut.eclipse.tapestry.internal.core.AttributeRemoval;
import net.netzgut.eclipse.tapestry.internal.core.RootContainer;
import net.netzgut.eclipse.tapestry.internal.core.TemplateEdit;
import net.netzgut.eclipse.tapestry.internal.core.TemplateValidation;
import net.netzgut.eclipse.tapestry.internal.core.TemplateValidator;

/// The quick fix of a template problem, named by the marker's [TemplateValidation#FIX] attribute:
/// remove an attribute Tapestry ignores, or wrap the root element in a `<t:container>`.
///
/// Edits go through the file buffer, so an open editor shows them; a template without unsaved
/// changes is saved right away. Several fixes in one template are applied from the end backwards,
/// so the offsets of the others stay valid.
public final class TemplateFixResolution extends WorkbenchMarkerResolution {

    /// Registered in plugin.xml for all template problems; offers a fix where the marker names one.
    public static final class Generator implements IMarkerResolutionGenerator2 {

        @Override
        public boolean hasResolutions(IMarker marker) {
            return fix(marker) != null;
        }

        @Override
        public IMarkerResolution[] getResolutions(IMarker marker) {
            TemplateValidator.Fix fix = fix(marker);
            if (fix == null) {
                return new IMarkerResolution[0];
            }

            return new IMarkerResolution[] { new TemplateFixResolution(marker, fix) };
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
        };
    }

    @Override
    public String getDescription() {
        return switch (this.fix) {
            case REMOVE_ATTRIBUTE -> "Removes the attribute and the whitespace before it. The component has no such "
                                     + "parameter and takes no informal parameters, so the attribute has no effect.";
            case WRAP_IN_CONTAINER -> "Moves the Tapestry namespace declarations to a new <t:container> around the root "
                                      + "element and indents the root element one level.";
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
            if (!other.equals(this.marker) && fix(other) == this.fix) {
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

        for (Map.Entry<IFile, List<IMarker>> entry : byTemplate.entrySet()) {
            IFile template = entry.getKey();
            List<IMarker> templateProblems = entry.getValue();
            fix(template, templateProblems, monitor);
        }
    }

    private void fix(IFile template, List<IMarker> problems, IProgressMonitor monitor) {
        ITextFileBufferManager manager = FileBuffers.getTextFileBufferManager();
        IPath path = template.getFullPath();
        Comparator<IMarker> byStart = Comparator.comparingInt(problem -> problem.getAttribute(IMarker.CHAR_START, -1));
        Comparator<IMarker> lastToFirst = byStart.reversed();
        List<IMarker> lastFirst = new ArrayList<>(problems);
        lastFirst.sort(lastToFirst);
        try {
            manager.connect(path, LocationKind.IFILE, monitor);
            try {
                ITextFileBuffer buffer = manager.getTextFileBuffer(path, LocationKind.IFILE);
                boolean unsaved = buffer.isDirty();
                IDocument document = buffer.getDocument();
                List<IMarker> fixed = new ArrayList<>();
                for (IMarker problem : lastFirst) {
                    String content = document.get();
                    TemplateEdit edit = edit(content, problem);
                    if (edit != null) {
                        document.replace(edit.offset(), edit.length(), edit.text());
                        fixed.add(problem);
                    }
                }

                // Unsaved fixes keep their markers until the save revalidates; a revert brings the problems back
                if (!fixed.isEmpty() && !unsaved) {
                    buffer.commit(monitor, false);
                    for (IMarker problem : fixed) {
                        problem.delete();
                    }
                }
            }
            finally {
                manager.disconnect(path, LocationKind.IFILE, monitor);
            }
        }
        catch (CoreException | BadLocationException e) {
            ILog.of(TemplateFixResolution.class).error("Fixing " + path + " failed", e);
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
        };
    }

    private static TemplateValidator.Fix fix(IMarker marker) {
        try {
            if (!TemplateValidation.MARKER.equals(marker.getType())) {
                return null;
            }

            String name = marker.getAttribute(TemplateValidation.FIX, "");
            for (TemplateValidator.Fix fix : TemplateValidator.Fix.values()) {
                if (fix.name().equals(name)) {
                    return fix;
                }
            }

            return null;
        }
        catch (CoreException _) {
            return null;
        }
    }
}
