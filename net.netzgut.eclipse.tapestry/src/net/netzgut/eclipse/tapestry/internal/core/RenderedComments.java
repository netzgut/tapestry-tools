package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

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
    /// @param prefix the prefix for Tapestry's namespace that an enclosing element declares, the
    ///            innermost; `null` if none does
    record Comment(int offset, //
                   int length,
                   boolean insideRoot,
                   String prefix) {
    }

    /// The comments Tapestry renders, in document order.
    static List<Comment> find(String template) {
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(template);
        List<Comment> comments = new ArrayList<>();

        // Per open element, the prefix for Tapestry's namespace it declares, or "" for none
        Deque<String> declared = new ArrayDeque<>();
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
                    String prefix = declaredPrefix(declared);
                    comments.add(new Comment(start, afterComment - start, depth > 0, prefix));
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
                declared.pollFirst();
            }
            else if (!tag.isSelfClosing(template)) {
                depth++;
                String declaration = tapestryDeclaration(tag);
                declared.push(declaration);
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

    /// Wraps the rendered comment starting at `offset` in `<t:remove>`, with the prefix for
    /// Tapestry's namespace in its scope; `null` if no such comment starts there any more, it is
    /// outside the root element, or no enclosing element declares such a prefix. A comment on lines
    /// of its own keeps them and gets the tags on lines of their own, at its indentation; any other
    /// is wrapped inline.
    public static TemplateEdit wrap(String template, int offset) {
        for (Comment comment : find(template)) {
            String prefix = comment.prefix();
            if (comment.offset() == offset && comment.insideRoot() && prefix != null) {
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

    /// The prefix `tag` declares for Tapestry's namespace, the first if several; "" if none.
    private static String tapestryDeclaration(TemplateReference.Tag tag) {
        for (TemplateReference.Attribute attribute : tag.attributes()) {
            String name = attribute.name();
            String prefix = TemplateReference.prefix(name);
            String uri = attribute.value();
            if ("xmlns".equals(prefix) && TemplateReference.isTapestryNamespace(uri)) {
                return TemplateReference.localName(name);
            }
        }

        return "";
    }

    /// The innermost declared prefix of `declared`, or `null`.
    private static String declaredPrefix(Deque<String> declared) {
        for (String prefix : declared) {
            if (!prefix.isEmpty()) {
                return prefix;
            }
        }

        return null;
    }

    private static boolean isConditional(String template, int start) {
        int contentStart = start + COMMENT_START.length();
        return template.startsWith("[if", contentStart) || template.startsWith("<![endif]", contentStart);
    }

    private RenderedComments() {
    }
}
