package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

/// HTML comments that Tapestry sends to the client. Tapestry renders every comment of a template,
/// before and after the root element too, except those inside `<t:remove>` and those directly inside
/// `<t:extend>`. Conditional comments (`<!--[if IE]>`) are meant for the browser and don't count.
public final class RenderedComments {

    private static final String COMMENT_START = "<!--";
    private static final String COMMENT_END   = "-->";
    private static final String CDATA_START   = "<![CDATA[";
    private static final String CDATA_END     = "]]>";
    private static final String PI_START      = "<?";
    private static final String PI_END        = "?>";

    /// A comment from `<!--` up to and including `-->`.
    ///
    /// @param insideRoot whether it is inside the root element; only there can it be wrapped, as XML
    ///            allows a single root element
    record Comment(int offset, //
                   int length,
                   boolean insideRoot) {
    }

    /// The comments Tapestry renders, in document order.
    static List<Comment> find(String template) {
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(template);
        List<Comment> comments = new ArrayList<>();

        int depth = 0;
        int removeDepth = 0;
        int extendDepth = -1;
        int start = template.indexOf('<');

        while (start >= 0) {
            if (template.startsWith(COMMENT_START, start)) {
                int end = template.indexOf(COMMENT_END, start + COMMENT_START.length());
                if (end < 0) {
                    break; // unfinished
                }

                int afterComment = end + COMMENT_END.length();
                boolean directlyInExtend = extendDepth >= 0 && depth == extendDepth;
                if (removeDepth == 0 && !directlyInExtend && !isConditional(template, start)) {
                    comments.add(new Comment(start, afterComment - start, depth > 0));
                }

                start = template.indexOf('<', afterComment);
                continue;
            }

            String skipTo = null;
            if (template.startsWith(CDATA_START, start)) {
                skipTo = CDATA_END;
            }
            else if (template.startsWith(PI_START, start)) {
                skipTo = PI_END;
            }
            else if (template.startsWith("<!", start)) {
                skipTo = ">"; // <!DOCTYPE …>, <![endif]-->
            }

            if (skipTo != null) {
                int end = template.indexOf(skipTo, start);
                if (end < 0) {
                    break;
                }

                start = template.indexOf('<', end + skipTo.length());
                continue;
            }

            TemplateReference.Tag tag = TemplateReference.Tag.parse(template, start);
            if (tag == null) {
                start = template.indexOf('<', start + 1);
                continue;
            }

            String prefix = TemplateReference.prefix(tag.name());
            String localName = TemplateReference.localName(tag.name());
            boolean tapestry = namespaces.isTapestry(prefix);
            boolean remove = tapestry && localName.equalsIgnoreCase("remove");
            boolean extend = tapestry && localName.equalsIgnoreCase("extend");

            if (template.startsWith("</", start)) {
                if (remove && removeDepth > 0) {
                    removeDepth--;
                }

                if (extend && depth == extendDepth) {
                    extendDepth = -1;
                }

                depth--;
            }
            else if (!tag.isSelfClosing(template)) {
                depth++;
                if (remove) {
                    removeDepth++;
                }

                if (extend) {
                    extendDepth = depth;
                }
            }

            start = template.indexOf('<', tag.end());
        }

        return comments;
    }

    /// Wraps the rendered comment starting at `offset` in `<t:remove>`, with the template's prefix
    /// for Tapestry's namespace; `null` if no such comment starts there any more, it is outside the
    /// root element, or the template declares no such prefix. A comment on lines of its own keeps
    /// them and gets the tags on lines of their own, at its indentation; any other is
    /// wrapped inline.
    public static TemplateEdit wrap(String template, int offset) {
        String prefix = tapestryPrefix(template);
        if (prefix == null) {
            return null;
        }

        for (Comment comment : find(template)) {
            if (comment.offset() == offset && comment.insideRoot()) {
                int end = offset + comment.length();
                String text = template.substring(offset, end);
                String open = "<" + prefix + ":remove>";
                String close = "</" + prefix + ":remove>";
                int lineStart = template.lastIndexOf('\n', offset - 1) + 1;
                String indent = template.substring(lineStart, offset);
                boolean ownLines = indent.isBlank() && Strings.isBlankLine(template, end);
                String wrapped;

                if (ownLines) {
                    String separator = Strings.lineSeparator(template);
                    wrapped = open + separator + indent + text + separator + indent + close;
                }
                else {
                    wrapped = open + text + close;
                }

                return new TemplateEdit(offset, comment.length(), wrapped);
            }
        }

        return null;
    }

    /// The prefix the template declares for Tapestry's namespace, the first by name if several;
    /// `null` if it declares none.
    static String tapestryPrefix(String template) {
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(template);
        TreeSet<String> prefixes = new TreeSet<>(namespaces.tapestry());
        for (String prefix : prefixes) {
            Pattern declaration = Pattern.compile("xmlns:" + Pattern.quote(prefix) + "\\s*=");
            if (declaration.matcher(template).find()) {
                return prefix;
            }
        }

        return null; // Namespaces assumes t for fragments without declarations
    }

    private static boolean isConditional(String template, int start) {
        int contentStart = start + COMMENT_START.length();
        return template.startsWith("[if", contentStart) || template.startsWith("<![endif]", contentStart);
    }

    private RenderedComments() {
    }
}
