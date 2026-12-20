package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/// The root element of a template, and wrapping it in a `<t:container>` or turning it into the
/// element of its component.
///
/// Only an HTML root counts, also one that is a component through `t:type` or `t:id`. Elements in
/// the Tapestry or a library namespace are left alone: `<t:container>`, `<t:extend>` and components.
///
/// The wrap changes nothing a browser renders: the Tapestry namespace declarations move to the new
/// `<t:container>`, and the old root keeps everything else, ignored attributes included, one
/// indentation level deeper. Lines starting in text whose whitespace counts keep their indentation:
/// the content of `pre`, `textarea`, `script` and `style` elements, CDATA sections and
/// attribute values.
public final class RootContainer {

    /// Elements whose content renders with its whitespace.
    private static final Set<String> VERBATIM_ELEMENTS = Set.of("pre", //
                                                                "textarea",
                                                                "script",
                                                                "style");

    private static final String TAPESTRY_DECLARATION = "xmlns:t=\"http://tapestry.apache.org/schema/tapestry_5_4.xsd\"";
    private static final String DEFAULT_PREFIX       = "t";
    private static final String DEFAULT_INDENT       = "    ";
    private static final String XMLNS_PREFIX         = "xmlns:";
    private static final String TYPE_ATTRIBUTE       = "type";
    private static final String COMMENT_START        = "<!--";
    private static final String COMMENT_END          = "-->";
    private static final String CDATA_START          = "<![CDATA[";
    private static final String CDATA_END            = "]]>";
    private static final String INSTRUCTION_START    = "<?";
    private static final String INSTRUCTION_END      = "?>";

    /// A finished HTML root element.
    ///
    /// @param tag its start tag
    /// @param start the `<` of its start tag
    /// @param end the offset after its end tag, or after its start tag if that closes itself
    /// @param endTag the `<` of its end tag, or -1 if the start tag closes itself
    record Root(TemplateReference.Tag tag, int start, int end, int endTag) {
    }

    /// Text removed from the root's start tag: `[start, end)`.
    private record Span(int start, int end) {
    }

    /// Text whose whitespace counts: a line starting after `after` and up to `through` keeps
    /// its indentation.
    private record Verbatim(int after, int through) {

        boolean contains(int lineStart) {
            return lineStart > this.after && lineStart <= this.through;
        }
    }

    /// The start tag of the root element, if it is an HTML element; `null` for elements in the
    /// Tapestry or a library namespace and templates without an element.
    static TemplateReference.Tag uncontainedRoot(String template) {
        int start = rootStart(template);
        if (start < 0) {
            return null;
        }

        TemplateReference.Tag root = TemplateReference.Tag.parse(template, start);
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(template);
        String rootName = root.name();
        String prefix = TemplateReference.prefix(rootName);
        if (namespaces.isTapestry(prefix) || namespaces.library(prefix) != null) {
            return null;
        }

        return root;
    }

    /// The HTML root element if it is finished, as [#wrap(String)] needs it; `null` if there is
    /// none, or it is unfinished.
    static Root finishedRoot(String template) {
        TemplateReference.Tag root = uncontainedRoot(template);
        if (root == null || !isComplete(template, root)) {
            return null;
        }

        int start = root.nameOffset() - 1;
        int startTagEnd = root.end();
        if (isSelfClosing(template, root)) {
            return new Root(root, start, startTagEnd + 1, -1);
        }

        int endTag = matchingEndTag(template, startTagEnd);
        if (endTag < 0) {
            return null;
        }

        TemplateReference.Tag rootEndTag = TemplateReference.Tag.parse(template, endTag);
        int end = rootEndTag.end() + 1;
        return new Root(root, start, end, endTag);
    }

    /// The `t:type` of the root start tag `root` if an element name can carry it, as
    /// [#toComponentElement(String)] needs it; `null` otherwise.
    static TemplateReference.Attribute componentType(String template, TemplateReference.Tag root) {
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(template);
        TemplateReference.Attribute type = null;
        for (TemplateReference.Attribute attribute : root.attributes()) {
            String attributeName = attribute.name();
            String attributePrefix = TemplateReference.prefix(attributeName);
            String localName = TemplateReference.localName(attributeName);
            if (namespaces.isTapestry(attributePrefix) && localName.equalsIgnoreCase(TYPE_ATTRIBUTE)) {
                type = attribute;
            }
        }

        if (type == null || !isComponentType(type.value())) {
            return null;
        }

        return type;
    }

    /// The edit that wraps the root element in a `<t:container>`; `null` if it is one already, or
    /// the element is unfinished.
    public static TemplateEdit wrap(String template) {
        Root finished = finishedRoot(template);
        if (finished == null) {
            return null;
        }

        TemplateReference.Tag root = finished.tag();
        int start = finished.start();
        int startTagEnd = root.end();
        int end = finished.end();

        // Each moved declaration takes the whitespace before it along, so line breaks survive
        StringBuilder declarations = new StringBuilder();
        List<Span> removed = new ArrayList<>();
        String prefix = null;
        for (TemplateReference.Attribute attribute : root.attributes()) {
            String name = attribute.name();
            String uri = attribute.value();
            if (!name.startsWith(XMLNS_PREFIX) || !TemplateReference.isTemplateNamespace(uri)) {
                continue;
            }

            if (prefix == null && TemplateReference.isTapestryNamespace(uri)) {
                int prefixStart = XMLNS_PREFIX.length();
                prefix = name.substring(prefixStart);
            }

            int nameOffset = attribute.nameOffset();
            int declarationStart = Strings.whitespaceStart(template, nameOffset);
            int declarationEnd = attribute.valueOffset() + uri.length() + 1; // closing quote
            declarations.append(template, declarationStart, declarationEnd);
            removed.add(new Span(declarationStart, declarationEnd));
        }

        if (prefix == null) {
            prefix = DEFAULT_PREFIX;
            declarations.insert(0, " " + TAPESTRY_DECLARATION);
        }

        List<Verbatim> verbatim = verbatim(template, start, end);
        String lineSeparator = Strings.lineSeparator(template);
        String baseIndent = baseIndent(template, start);
        String indent = indentUnit(template, startTagEnd, end, baseIndent, verbatim);

        StringBuilder text = new StringBuilder();
        text.append('<').append(prefix).append(":container").append(declarations).append('>');
        text.append(lineSeparator).append(baseIndent).append(indent);
        int copied = start;
        for (Span span : removed) {
            int spanStart = span.start();
            appendIndented(text, template, copied, spanStart, indent, verbatim);
            copied = span.end();
        }

        appendIndented(text, template, copied, end, indent, verbatim);
        text.append(lineSeparator).append(baseIndent).append("</").append(prefix).append(":container>");
        return new TemplateEdit(start, end - start, text.toString());
    }

    /// The edit that turns an HTML root element with `t:type` into the element of its component:
    /// `<div t:type="layout/main" class="a">` becomes `<t:layout.main class="a">`, with Tapestry
    /// rendering the same. `null` if the root has no plain component type, or is unfinished.
    public static TemplateEdit toComponentElement(String template) {
        Root finished = finishedRoot(template);
        if (finished == null) {
            return null;
        }

        TemplateReference.Tag root = finished.tag();
        TemplateReference.Attribute type = componentType(template, root);
        if (type == null) {
            return null;
        }

        String typeName = type.name();
        String prefix = TemplateReference.prefix(typeName);
        String componentType = type.value();
        String elementName = prefix + ":" + componentType.replace('/', '.');

        int start = finished.start();
        String rootName = root.name();
        int nameEnd = root.nameOffset() + rootName.length();
        int startTagEnd = root.end();
        int typeNameOffset = type.nameOffset();
        int typeStart = Strings.whitespaceStart(template, typeNameOffset);
        int typeEnd = type.valueOffset() + componentType.length() + 1; // closing quote

        StringBuilder text = new StringBuilder();
        text.append('<').append(elementName);
        text.append(template, nameEnd, typeStart);
        text.append(template, typeEnd, startTagEnd + 1);
        int endTag = finished.endTag();
        if (endTag >= 0) {
            text.append(template, startTagEnd + 1, endTag);
            text.append("</").append(elementName).append('>');
        }

        int end = finished.end();
        return new TemplateEdit(start, end - start, text.toString());
    }

    /// Whether `type` is a component type an element name can carry: names separated by `/`.
    private static boolean isComponentType(String type) {
        if (type.isEmpty() || type.startsWith("/") || type.endsWith("/") || type.contains("//")) {
            return false;
        }

        for (int i = 0; i < type.length(); i++) {
            char c = type.charAt(i);
            if (c != '/' && !Character.isJavaIdentifierPart(c)) {
                return false;
            }
        }

        return true;
    }

    /// The `<` of the first element, after the prolog and comments, or -1.
    private static int rootStart(String template) {
        for (int start = nextTag(template, 0); start >= 0; start = nextTag(template, start + 1)) {
            if (template.startsWith("</", start)) {
                return -1;
            }

            if (TemplateReference.Tag.parse(template, start) != null) {
                return start;
            }
        }

        return -1;
    }

    /// The `<` of the next start or end tag at or after `from`, skipping comments, CDATA sections
    /// and processing instructions; -1 if there is none.
    private static int nextTag(String template, int from) {
        int start = template.indexOf('<', from);
        while (start >= 0) {
            String skipTo;
            if (template.startsWith(COMMENT_START, start)) {
                skipTo = COMMENT_END;
            }
            else if (template.startsWith(CDATA_START, start)) {
                skipTo = CDATA_END;
            }
            else if (template.startsWith(INSTRUCTION_START, start)) {
                skipTo = INSTRUCTION_END;
            }
            else {
                return start;
            }

            int skipped = template.indexOf(skipTo, start);
            if (skipped < 0) {
                return -1;
            }

            int afterSkipped = skipped + skipTo.length();
            start = template.indexOf('<', afterSkipped);
        }

        return -1;
    }

    /// The `</` of the end tag closing the element whose start tag ends at `startTagEnd`; -1 if
    /// there is none, or a tag on the way is unfinished.
    private static int matchingEndTag(String template, int startTagEnd) {
        int depth = 1;
        for (int tag = nextTag(template, startTagEnd + 1); tag >= 0; tag = nextTag(template, tag + 1)) {
            TemplateReference.Tag parsed = TemplateReference.Tag.parse(template, tag);
            if (parsed == null) {
                continue; // <!DOCTYPE, stray <
            }

            if (!isComplete(template, parsed)) {
                return -1;
            }

            if (template.startsWith("</", tag)) {
                depth--;
                if (depth == 0) {
                    return tag;
                }
            }
            else if (!isSelfClosing(template, parsed)) {
                depth++;
            }
        }

        return -1;
    }

    /// Whether `tag` ends with its own `>`: [TemplateReference.Tag#end()] of an unfinished tag is
    /// the next tag's `<`, or the end of the template.
    private static boolean isComplete(String template, TemplateReference.Tag tag) {
        int end = tag.end();
        return end < template.length() && template.charAt(end) == '>';
    }

    /// Only for complete tags, see [#isComplete(String, TemplateReference.Tag)].
    private static boolean isSelfClosing(String template, TemplateReference.Tag tag) {
        int beforeEnd = tag.end() - 1;
        return template.charAt(beforeEnd) == '/';
    }

    /// The text between `start` and `end` whose whitespace counts.
    private static List<Verbatim> verbatim(String template, int start, int end) {
        List<Verbatim> verbatim = new ArrayList<>();
        int position = start;
        while (true) {
            int tag = template.indexOf('<', position);
            if (tag < 0 || tag >= end) {
                return verbatim;
            }

            if (template.startsWith(COMMENT_START, tag)) {
                int commentEnd = template.indexOf(COMMENT_END, tag);
                if (commentEnd < 0) {
                    return verbatim;
                }

                position = commentEnd + COMMENT_END.length();
                continue;
            }

            if (template.startsWith(CDATA_START, tag)) {
                int cdataEnd = template.indexOf(CDATA_END, tag);
                if (cdataEnd < 0) {
                    return verbatim;
                }

                verbatim.add(new Verbatim(tag, cdataEnd));
                position = cdataEnd + CDATA_END.length();
                continue;
            }

            TemplateReference.Tag parsed = null;
            if (!template.startsWith("</", tag)) {
                parsed = TemplateReference.Tag.parse(template, tag);
            }

            if (parsed == null) {
                position = tag + 1; // end tag, <?, <!DOCTYPE, stray <
                continue;
            }

            for (TemplateReference.Attribute attribute : parsed.attributes()) {
                int valueOffset = attribute.valueOffset();
                String value = attribute.value();
                verbatim.add(new Verbatim(valueOffset - 1, valueOffset + value.length()));
            }

            position = parsed.end() + 1;
            String parsedName = parsed.name();
            String localName = TemplateReference.localName(parsedName).toLowerCase(Locale.ROOT);
            if (VERBATIM_ELEMENTS.contains(localName) && !isSelfClosing(template, parsed)) {
                int endTag = matchingEndTag(template, parsed.end());
                if (endTag < 0) {
                    return verbatim;
                }

                verbatim.add(new Verbatim(parsed.end(), endTag));
                position = endTag + 1;
            }
        }
    }

    private static boolean isVerbatim(List<Verbatim> verbatim, int lineStart) {
        for (Verbatim text : verbatim) {
            if (text.contains(lineStart)) {
                return true;
            }
        }

        return false;
    }

    /// Appends `template` from `from` to `to`, with `indent` at the start of each line that is
    /// neither blank nor verbatim.
    private static void appendIndented(StringBuilder text,
                                       String template,
                                       int from,
                                       int to,
                                       String indent,
                                       List<Verbatim> verbatim) {
        for (int i = from; i < to; i++) {
            char c = template.charAt(i);
            text.append(c);
            if (c != '\n') {
                continue;
            }

            int lineStart = i + 1;
            if (!Strings.isBlankLine(template, lineStart) && !isVerbatim(verbatim, lineStart)) {
                text.append(indent);
            }
        }
    }

    /// The whitespace before `start` on its line; empty if anything else is there.
    private static String baseIndent(String template, int start) {
        int lineStart = template.lastIndexOf('\n', start - 1) + 1;
        String beforeRoot = template.substring(lineStart, start);
        if (beforeRoot.isBlank()) {
            return beforeRoot;
        }

        return "";
    }

    /// The indentation the root's first child element adds to `baseIndent`. Without an indented
    /// child, a tab if `baseIndent` has tabs, otherwise four spaces.
    private static String indentUnit(String template,
                                     int startTagEnd,
                                     int end,
                                     String baseIndent,
                                     List<Verbatim> verbatim) {
        for (int newline = template.indexOf('\n', startTagEnd); newline >= 0 && newline < end; newline =
            template.indexOf('\n', newline + 1)) {
            int lineStart = newline + 1;
            if (isVerbatim(verbatim, lineStart)) {
                continue;
            }

            int contentStart = lineStart;
            while (contentStart < end) {
                char c = template.charAt(contentStart);
                if (c != ' ' && c != '\t') {
                    break;
                }

                contentStart++;
            }

            boolean startsElement =
                contentStart < end && template.charAt(contentStart) == '<' && !template.startsWith("</", contentStart);
            if (!startsElement) {
                continue;
            }

            int leadingLength = contentStart - lineStart;
            if (leadingLength > baseIndent.length()) {
                int unitStart = lineStart + baseIndent.length();
                return template.substring(unitStart, contentStart);
            }

            break; // children aren't indented
        }

        if (baseIndent.contains("\t")) {
            return "\t";
        }

        return DEFAULT_INDENT;
    }

    private RootContainer() {
    }
}
