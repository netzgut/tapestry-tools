package net.netzgut.eclipse.tapestry.internal.ui;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.Position;
import org.eclipse.jface.text.contentassist.ICompletionProposal;
import org.eclipse.jface.text.contentassist.IContextInformation;
import org.eclipse.jface.text.quickassist.IQuickAssistInvocationContext;
import org.eclipse.jface.text.quickassist.IQuickAssistProcessor;
import org.eclipse.jface.text.source.Annotation;
import org.eclipse.jface.text.source.IAnnotationModel;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.ui.IMarkerResolution;
import org.eclipse.ui.IMarkerResolution2;
import org.eclipse.ui.ide.IDE;
import org.eclipse.ui.texteditor.MarkerAnnotation;

import net.netzgut.eclipse.tapestry.internal.core.TemplateValidation;

/// Offers the quick fixes of template problems on Ctrl+1 in WTP's XML editor. That editor asks only
/// its own processors and ignores marker resolutions, so without this the fixes appear in the
/// Problems view alone. The Generic Editor offers marker resolutions by itself.
public final class TemplateQuickAssistProcessor implements IQuickAssistProcessor {

    @Override
    public String getErrorMessage() {
        return null;
    }

    @Override
    public boolean canFix(Annotation annotation) {
        return fixableMarker(annotation) != null;
    }

    @Override
    public boolean canAssist(IQuickAssistInvocationContext context) {
        return false;
    }

    @Override
    public ICompletionProposal[] computeQuickAssistProposals(IQuickAssistInvocationContext context) {
        ISourceViewer viewer = context.getSourceViewer();
        if (viewer == null) {
            return null;
        }

        IAnnotationModel model = viewer.getAnnotationModel();
        if (model == null) {
            return null;
        }

        int offset = context.getOffset();
        if (offset < 0) {
            Point selection = viewer.getSelectedRange();
            offset = selection.x;
        }

        List<ICompletionProposal> proposals = new ArrayList<>();
        Iterator<Annotation> annotations = model.getAnnotationIterator();
        while (annotations.hasNext()) {
            Annotation annotation = annotations.next();
            IMarker marker = fixableMarker(annotation);
            Position position = model.getPosition(annotation);
            if (marker == null || position == null || position.isDeleted() || !covers(position, offset)) {
                continue;
            }

            IMarkerResolution[] resolutions = IDE.getMarkerHelpRegistry().getResolutions(marker);
            for (IMarkerResolution resolution : resolutions) {
                proposals.add(new ResolutionProposal(resolution, marker));
            }
        }

        if (proposals.isEmpty()) {
            return null;
        }

        return proposals.toArray(ICompletionProposal[]::new);
    }

    /// The template problem behind `annotation`, if it has a quick fix.
    private static IMarker fixableMarker(Annotation annotation) {
        if (!(annotation instanceof MarkerAnnotation markerAnnotation) || annotation.isMarkedDeleted()) {
            return null;
        }

        IMarker marker = markerAnnotation.getMarker();
        try {
            if (!marker.exists() || !TemplateValidation.MARKER.equals(marker.getType())) {
                return null;
            }
        }
        catch (CoreException e) {
            return null;
        }

        if (marker.getAttribute(TemplateValidation.FIX, null) == null) {
            return null;
        }

        return marker;
    }

    /// Whether the caret at `offset` touches the annotation, at either end too.
    private static boolean covers(Position position, int offset) {
        int start = position.getOffset();
        int end = start + position.getLength();
        return offset >= start && offset <= end;
    }

    /// Runs a marker resolution as a quick assist proposal. The resolution edits the file buffer,
    /// which is the editor's document.
    private record ResolutionProposal(IMarkerResolution resolution,
                                      IMarker marker)
        implements
            ICompletionProposal {

        @Override
        public void apply(IDocument document) {
            this.resolution.run(this.marker);
        }

        @Override
        public Point getSelection(IDocument document) {
            return null;
        }

        @Override
        public String getAdditionalProposalInfo() {
            if (this.resolution instanceof IMarkerResolution2 described) {
                return described.getDescription();
            }

            return null;
        }

        @Override
        public String getDisplayString() {
            return this.resolution.getLabel();
        }

        @Override
        public Image getImage() {
            if (this.resolution instanceof IMarkerResolution2 described) {
                return described.getImage();
            }

            return null;
        }

        @Override
        public IContextInformation getContextInformation() {
            return null;
        }
    }
}
