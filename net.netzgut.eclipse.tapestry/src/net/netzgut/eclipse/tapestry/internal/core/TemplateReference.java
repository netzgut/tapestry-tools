package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A reference from a template to Java code, with its position in the template text: component
/// types (`<t:layout>`, `t:type="layout"`), mixins (`t:mixins`), pages (`page="Index"`) and
/// component ids (`t:id`) and message keys (`${message:title}`, `title="message:title"`).
///
/// Templates are often invalid XML while being edited, so this is a lenient lexer over a single tag,
/// not a parser.
///
/// @param value the referenced name as Tapestry sees it (`layout/Header`, `frpc2/Bar`, `loginForm`)
public record TemplateReference(Kind kind, String value, int offset, int length) {

    public enum Kind {
        COMPONENT,
        MIXIN,
        PAGE,
        COMPONENT_ID,
        MESSAGE
    }

    private static final String TAPESTRY_NAMESPACE_HTTP = "http://tapestry.apache.org/schema/tapestry_5";
    private static final String TAPESTRY_NAMESPACE_HTTPS = "https://tapestry.apache.org/schema/tapestry_5";
    private static final String LIBRARY_NAMESPACE_PREFIX = "tapestry-library:";
    private static final String PARAMETER_NAMESPACE = "tapestry:parameter";
    private static final Pattern NAMESPACE = Pattern.compile("xmlns:([\\w.\\-]+)\\s*=\\s*[\"']([^\"']*)[\"']");
    /// Message bindings, in expansions and attribute values alike.
    private static final Pattern MESSAGE = Pattern.compile("(?<![\\w-])message:([\\w.\\-]*)");
    private static final int MESSAGE_SEARCH_RADIUS = 200;
    private static final Pattern ELEMENT_NAME_START = Pattern.compile("<[\\w.\\-]+:$");

    /// Elements in the Tapestry namespace that are template structure, not components.
    private static final Set<String> STRUCTURAL_ELEMENTS = Set.of("body", //
                                                                  "container",
                                                                  "block",
                                                                  "parameter",
                                                                  "content",
                                                                  "remove",
                                                                  "extend",
                                                                  "replace",
                                                                  "extension-point");

    public boolean contains(int position) {
        return position >= this.offset && position <= this.offset + this.length;
    }

    /// The reference at `position` in `template`, or `null`.
    public static TemplateReference at(String template, int position) {
        TemplateReference reference = at(template, position, false);
        if (reference == null) {
            return null;
        }

        if (reference.value().isEmpty()) {
            return null;
        }

        return reference;
    }

    /// Like [#at(String, int)], but also returns references still being typed, with an empty value:
    /// `<t:`, `page=""`, `message:`, `t:mixins="a, "`.
    public static TemplateReference completionAt(String template, int position) {
        return at(template, position, true);
    }

    /// True if this reference is an element name (`<t:layout>`), false if it is in an attribute
    /// or expansion.
    public boolean isElementName(String template) {
        int lookbehindStart = Math.max(0, this.offset - 100);
        String beforeName = template.substring(lookbehindStart, this.offset);
        return ELEMENT_NAME_START.matcher(beforeName).find();
    }

    private static TemplateReference at(String template, int position, boolean incomplete) {
        if (inComment(template, position)) {
            return null;
        }

        TemplateReference message = messageAt(template, position);
        if (message != null) {
            return message;
        }

        int start = tagStart(template, position);
        if (start < 0) {
            return null;
        }

        Tag tag = Tag.parse(template, start);
        if (tag == null || position > tag.end()) {
            return null;
        }

        Namespaces namespaces = Namespaces.of(template);
        List<TemplateReference> references = references(tag, namespaces, incomplete);
        for (TemplateReference reference : references) {
            if (reference.contains(position)) {
                return reference;
            }
        }

        return null;
    }

    /// All component ids declared in `template`, in document order.
    public static List<TemplateReference> componentIds(String template) {
        Namespaces namespaces = Namespaces.of(template);
        List<TemplateReference> ids = new ArrayList<>();
        for (int start = nextTag(template, 0); start >= 0; start = nextTag(template, start + 1)) {
            Tag tag = Tag.parse(template, start);
            if (tag != null) {
                for (TemplateReference reference : references(tag, namespaces, false)) {
                    if (reference.kind() == Kind.COMPONENT_ID) {
                        ids.add(reference);
                    }
                }
            }
        }

        return ids;
    }

    /// All non-empty message keys in `template` outside comments, in document order.
    static List<TemplateReference> messageKeys(String template) {
        List<TemplateReference> keys = new ArrayList<>();
        Matcher message = MESSAGE.matcher(template);
        while (message.find()) {
            String key = message.group(1);
            if (!key.isEmpty() && !inComment(template, message.start())) {
                keys.add(new TemplateReference(Kind.MESSAGE, key, message.start(1), key.length()));
            }
        }

        return keys;
    }

    private static TemplateReference messageAt(String template, int position) {
        Matcher message = MESSAGE.matcher(template);
        int searchStart = Math.max(0, position - MESSAGE_SEARCH_RADIUS);
        int searchEnd = Math.min(template.length(), position + MESSAGE_SEARCH_RADIUS);
        message.region(searchStart, searchEnd);
        while (message.find() && message.start() <= position) {
            if (position >= message.start(1) && position <= message.end(1)) {
                String key = message.group(1);
                return new TemplateReference(Kind.MESSAGE, key, message.start(1), key.length());
            }
        }

        return null;
    }

    /// A start or end tag of a template.
    ///
    /// @param start the offset of its `<`
    record TagAt(int start, Tag tag, boolean endTag) {
    }

    /// The tags [#nextTag(String, int)] walks to that [Tag#parse(String, int)] can parse, in
    /// document order. Checks that walk the template this way share the list, so a validation
    /// parses each tag once.
    static List<TagAt> tags(String template) {
        List<TagAt> tags = new ArrayList<>();
        for (int start = nextTag(template, 0); start >= 0; start = nextTag(template, start + 1)) {
            Tag tag = Tag.parse(template, start);
            if (tag != null) {
                boolean endTag = template.startsWith("</", start);
                tags.add(new TagAt(start, tag, endTag));
            }
        }

        return tags;
    }

    /// The `<` of the next tag at or after `from`, skipping comments, or -1. Walk all tags with
    /// `for (int start = nextTag(template, 0); start >= 0; start = nextTag(template, start + 1))`.
    static int nextTag(String template, int from) {
        int start = template.indexOf('<', from);
        while (start >= 0 && template.startsWith("<!--", start)) {
            int commentEnd = template.indexOf("-->", start);
            if (commentEnd < 0) {
                return -1;
            }

            start = template.indexOf('<', commentEnd);
        }

        return start;
    }

    static boolean inComment(String template, int position) {
        int open = template.lastIndexOf("<!--", position);
        if (open < 0) {
            return false;
        }

        int close = template.indexOf("-->", open);
        return close < 0 || close + 3 > position;
    }

    /// The `<` of the tag containing `position`, or -1 if it is in text content.
    static int tagStart(String template, int position) {
        for (int i = Math.min(position, template.length() - 1); i >= 0; i--) {
            char c = template.charAt(i);
            if (c == '<') {
                if (template.startsWith("<!--", i)) {
                    return -1;
                }

                return i;
            }

            if (c == '>' && i < position) {
                return -1;
            }
        }

        return -1;
    }

    /// The component `tag` declares, the value of the first [Kind#COMPONENT] of [#references]: the
    /// element name of a component element, otherwise the first `t:type`; `null` for plain HTML.
    /// Unlike [#references], it allocates next to nothing.
    static String component(Tag tag, Namespaces namespaces) {
        String tagName = tag.name();
        String prefix = prefix(tagName);
        String localName = localName(tagName);
        String library = namespaces.library(prefix);
        if (isComponentElement(prefix, localName, library, namespaces)) {
            return componentName(localName, library);
        }

        for (Attribute attribute : tag.attributes()) {
            if (isTapestryAttribute(attribute, "type", namespaces)) {
                String value = attribute.value();
                return value.strip();
            }
        }

        return null;
    }

    /// Whether an element is a component: one in the Tapestry namespace that isn't template
    /// structure, or one in a library namespace.
    private static boolean isComponentElement(String prefix, String localName, String library, Namespaces namespaces) {
        if (library != null) {
            return true;
        }

        if (!namespaces.isTapestry(prefix)) {
            return false;
        }

        String lowerLocalName = localName.toLowerCase(Locale.ROOT);
        return !STRUCTURAL_ELEMENTS.contains(lowerLocalName);
    }

    /// `layout/Header` for `<t:layout.header>`, with the library in front for library elements.
    private static String componentName(String localName, String library) {
        String type = localName.replace('.', '/');
        if (library == null) {
            return type;
        }

        return library + "/" + type;
    }

    /// Whether `attribute` is `localName` with a prefix of the Tapestry namespace, ignoring case.
    private static boolean isTapestryAttribute(Attribute attribute, String localName, Namespaces namespaces) {
        String name = attribute.name();
        int colon = name.indexOf(':');
        int localStart = colon + 1;
        boolean sameLength = name.length() - localStart == localName.length();
        if (colon < 0 || !sameLength || !name.regionMatches(true, localStart, localName, 0, localName.length())) {
            return false;
        }

        String attributePrefix = name.substring(0, colon);
        return namespaces.isTapestry(attributePrefix);
    }

    static List<TemplateReference> references(Tag tag, Namespaces namespaces, boolean incomplete) {
        List<TemplateReference> references = new ArrayList<>();
        String prefix = prefix(tag.name());
        String localName = localName(tag.name());
        String library = namespaces.library(prefix);
        boolean componentElement = isComponentElement(prefix, localName, library, namespaces);

        if (componentElement) {
            String componentName = componentName(localName, library);
            int localOffset = tag.nameOffset() + tag.name().length() - localName.length();
            references.add(new TemplateReference(Kind.COMPONENT, componentName, localOffset, localName.length()));
        }

        boolean pageLink = componentElement && localName.equalsIgnoreCase("pagelink");
        for (Attribute attribute : tag.attributes()) {
            String attributePrefix = prefix(attribute.name());
            String name = localName(attribute.name()).toLowerCase(Locale.ROOT);
            // Like Tapestry, only t:id and t:mixins; without the prefix they are parameters, even on
            // component elements (<t:zone t:id="zone" id="clientId">)
            boolean tapestryAttribute = namespaces.isTapestry(attributePrefix);

            switch (name) {
                case "type" -> {
                    if (tapestryAttribute) {
                        TemplateReference component = attribute.reference(Kind.COMPONENT);
                        references.add(component);
                        pageLink |= attribute.value().equalsIgnoreCase("pagelink");
                    }
                }

                case "id" -> {
                    if (tapestryAttribute) {
                        TemplateReference id = attribute.reference(Kind.COMPONENT_ID);
                        references.add(id);
                    }
                }

                case "mixins" -> {
                    if (tapestryAttribute) {
                        List<TemplateReference> mixins = attribute.mixins(incomplete);
                        references.addAll(mixins);
                    }
                }
            }
        }

        // Separate pass: page="…" counts on a PageLink, whose t:type may come after it
        for (Attribute attribute : tag.attributes()) {
            String attributePrefix = prefix(attribute.name());
            String attributeName = localName(attribute.name());
            if (attributeName.equalsIgnoreCase("page")
                && (namespaces.isTapestry(attributePrefix) || (attributePrefix == null && pageLink))) {
                TemplateReference page = attribute.literalReference(Kind.PAGE, incomplete);
                if (page != null) {
                    references.add(page);
                }
            }
        }

        return references;
    }

    static String prefix(String qualifiedName) {
        int colon = qualifiedName.indexOf(':');
        if (colon < 0) {
            return null;
        }
        return qualifiedName.substring(0, colon);
    }

    static String localName(String qualifiedName) {
        return qualifiedName.substring(qualifiedName.indexOf(':') + 1);
    }

    /// The Tapestry 5 template namespace of any schema version,
    /// e.g. `http://tapestry.apache.org/schema/tapestry_5_4.xsd`.
    static boolean isTapestryNamespace(String uri) {
        return uri.startsWith(TAPESTRY_NAMESPACE_HTTP) || uri.startsWith(TAPESTRY_NAMESPACE_HTTPS);
    }

    /// The Tapestry template, parameter or library namespace.
    static boolean isTemplateNamespace(String uri) {
        return isTapestryNamespace(uri) || uri.startsWith(LIBRARY_NAMESPACE_PREFIX) || uri.equals(PARAMETER_NAMESPACE);
    }

    record Namespaces(Set<String> tapestry, Map<String, String> libraries, Set<String> parameters) {

        static Namespaces of(String template) {
            Set<String> tapestry = new HashSet<>();
            Map<String, String> libraries = new HashMap<>();
            Set<String> parameters = new HashSet<>();
            Matcher declaration = NAMESPACE.matcher(template);
            while (declaration.find()) {
                String prefix = declaration.group(1);
                String uri = declaration.group(2);
                if (isTapestryNamespace(uri)) {
                    tapestry.add(prefix);
                }
                else if (uri.startsWith(LIBRARY_NAMESPACE_PREFIX)) {
                    String library = uri.substring(LIBRARY_NAMESPACE_PREFIX.length());
                    libraries.put(prefix, library);
                }
                else if (uri.equals(PARAMETER_NAMESPACE)) {
                    parameters.add(prefix);
                }
            }

            // fragments without declarations
            if (tapestry.isEmpty()) {
                tapestry.add("t");
            }

            if (parameters.isEmpty()) {
                parameters.add("p");
            }

            return new Namespaces(tapestry, libraries, parameters);
        }

        boolean isParameter(String prefix) {
            return prefix != null && this.parameters.contains(prefix);
        }

        boolean isTapestry(String prefix) {
            return prefix != null && this.tapestry.contains(prefix);
        }

        String library(String prefix) {
            if (prefix == null) {
                return null;
            }

            return this.libraries.get(prefix);
        }
    }

    record Tag(String name, int nameOffset, List<Attribute> attributes, int end) {

        /// Whether this complete start tag closes itself with `/>`.
        boolean isSelfClosing(String template) {
            return this.end < template.length()
                   && template.charAt(this.end) == '>'
                   && template.charAt(this.end - 1) == '/';
        }

        /// Parses the start or end tag beginning at `start` (`<`); `null` if there is none.
        ///
        /// Scans by hand instead of with regular expressions: it runs for every tag of every
        /// template, and a `Matcher` costs more than the tag itself. Attributes are what
        /// `name\s*=\s*("value"|'value')` would find: text that doesn't fit is skipped, like
        /// `disabled` or `a=b`.
        static Tag parse(String template, int start) {
            int nameStart = start + 1;
            if (nameStart < template.length() && template.charAt(nameStart) == '/') {
                nameStart++;
            }

            int nameEnd = nameEnd(template, nameStart, template.length());
            if (nameEnd == nameStart) {
                return null; // <!DOCTYPE, <?xml, stray <
            }

            int end = end(template, nameEnd);
            List<Attribute> attributes = new ArrayList<>();
            int position = nameEnd;
            while (position < end) {
                if (!isNameChar(template.charAt(position))) {
                    position++;
                    continue;
                }

                // A name that isn't followed by a quoted value can't be one from any later
                // position inside it either, so the scan goes on after it
                int attributeNameEnd = nameEnd(template, position, end);
                int attributeEnd = attribute(template, position, attributeNameEnd, end, attributes);
                if (attributeEnd < 0) {
                    position = attributeNameEnd;
                }
                else {
                    position = attributeEnd;
                }
            }

            String name = template.substring(nameStart, nameEnd);
            return new Tag(name, nameStart, attributes, end);
        }

        /// Adds the attribute whose name is `[nameStart, nameEnd)` if `=` and a quoted value
        /// follow before `end`; returns the offset after its closing quote, or -1 if there is no
        /// such attribute.
        private static int attribute(String template,
                                     int nameStart,
                                     int nameEnd,
                                     int end,
                                     List<Attribute> attributes) {
            int equals = whitespaceEnd(template, nameEnd, end);
            if (equals >= end || template.charAt(equals) != '=') {
                return -1;
            }

            int openingQuote = whitespaceEnd(template, equals + 1, end);
            if (openingQuote >= end) {
                return -1;
            }

            char quote = template.charAt(openingQuote);
            if (quote != '"' && quote != '\'') {
                return -1;
            }

            int valueStart = openingQuote + 1;
            int closingQuote = template.indexOf(quote, valueStart);
            if (closingQuote < 0 || closingQuote >= end) {
                return -1;
            }

            String name = template.substring(nameStart, nameEnd);
            String value = template.substring(valueStart, closingQuote);
            attributes.add(new Attribute(name, value, valueStart, nameStart));
            return closingQuote + 1;
        }

        /// The end of the run of name characters starting at `from`, at most `to`.
        private static int nameEnd(String template, int from, int to) {
            int i = from;
            while (i < to && isNameChar(template.charAt(i))) {
                i++;
            }

            return i;
        }

        /// The first offset at or after `from` that isn't whitespace, at most `to`.
        private static int whitespaceEnd(String template, int from, int to) {
            int i = from;
            while (i < to && isWhitespace(template.charAt(i))) {
                i++;
            }

            return i;
        }

        /// `[\w:.\-]`: ASCII letters, digits, `_`, `:`, `.` and `-`.
        private static boolean isNameChar(char c) {
            return (c >= 'a' && c <= 'z')
                   || (c >= 'A' && c <= 'Z')
                   || (c >= '0' && c <= '9')
                   || c == '_'
                   || c == ':'
                   || c == '.'
                   || c == '-';
        }

        /// `\s`: space, tab, line feed, vertical tab, form feed and carriage return.
        private static boolean isWhitespace(char c) {
            return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
        }

        /// The closing `>`, ignoring those in quoted values, or the end of the text for
        /// unfinished tags.
        private static int end(String template, int from) {
            char quote = 0;
            for (int i = from; i < template.length(); i++) {
                char c = template.charAt(i);
                if (quote != 0) {
                    if (c == quote) {
                        quote = 0;
                    }
                }
                else if (c == '"' || c == '\'') {
                    quote = c;
                }
                else if (c == '>') {
                    return i;
                }
                else if (c == '<') {
                    return i; // unfinished tag followed by the next one
                }
            }
            return template.length();
        }
    }

    record Attribute(String name, String value, int valueOffset, int nameOffset) {

        TemplateReference reference(Kind kind) {
            String trimmed = this.value.strip();
            int trimmedOffset = this.valueOffset + this.value.indexOf(trimmed);
            return new TemplateReference(kind, trimmed, trimmedOffset, trimmed.length());
        }

        /// `"Index"` and `"literal:Index"` are literals; bindings like `prop:target` are not.
        TemplateReference literalReference(Kind kind, boolean incomplete) {
            String trimmed = this.value.strip();
            int skip = 0;
            if (trimmed.startsWith("literal:")) {
                skip = "literal:".length();
            }
            else if (trimmed.contains(":") || trimmed.contains("${") || (trimmed.isEmpty() && !incomplete)) {
                return null;
            }

            String literal = trimmed.substring(skip);
            int literalOffset = this.valueOffset + this.value.indexOf(trimmed) + skip;
            return new TemplateReference(kind, literal, literalOffset, literal.length());
        }

        /// `"autocomplete, zoneRefresh::before:x"` -> one reference per mixin name; with
        /// `incomplete` also empty ones (`"autocomplete, "`).
        List<TemplateReference> mixins(boolean incomplete) {
            List<TemplateReference> mixins = new ArrayList<>();
            int position = 0;
            for (String entry : this.value.split(",", -1)) {
                String mixin = entry;
                int constraints = mixin.indexOf("::");
                if (constraints >= 0) {
                    mixin = mixin.substring(0, constraints);
                }

                String trimmed = mixin.strip();
                if (!trimmed.isEmpty() || incomplete) {
                    int leading = mixin.length() - mixin.stripLeading().length();
                    mixins.add(new TemplateReference(Kind.MIXIN,
                                                     trimmed,
                                                     this.valueOffset + position + leading,
                                                     trimmed.length()));
                }

                position += entry.length() + 1;
            }

            return mixins;
        }
    }
}
