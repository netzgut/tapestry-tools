package net.netzgut.eclipse.tapestry.internal.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/// The property expressions Tapestry evaluates in a template, and the dereference chains in them.
///
/// Expressions are expansions (`${user.name}`, `${prop:user.name}`) in text and attribute values,
/// and parameter values of component tags (`value="user.name"`, `value="prop:user.name"`). Without
/// `prop:`, a parameter value is only an expression if the parameter's default binding prefix is
/// `prop`; that needs the component class, so the caller checks it. Any other binding prefix, or an
/// unknown one, makes the value no property expression.
///
/// Comments, CDATA sections and the content of `<t:remove>` are skipped, as Tapestry drops them.
public final class TemplateExpressions {

    /// An expression, the text after any `prop:` and surrounding whitespace.
    ///
    /// @param component the component whose `parameter` takes the expression, if the parameter's
    ///            default binding prefix decides whether it is one; otherwise `null`
    public record Expression(int offset, String text, String component, String parameter) {
    }

    /// A segment of a dereference chain: `name` in `user.name`, `format` in `format(date)`.
    ///
    /// @param call whether it is a method call with parentheses
    /// @param arguments the number of arguments of a call; 0 otherwise
    public record Segment(String name, int offset, boolean call, int arguments) {
    }

    private static final String      PROP           = "prop";
    private static final String      EXPANSION      = "${";
    private static final char        QUOTE          = '\'';
    private static final Set<String> LITERALS       = Set.of("null",                        //
                                                             "true",
                                                             "false");
    private static final String      THIS           = "this";
    /// Tapestry attributes on component tags that aren't parameters.
    private static final Set<String> RESERVED       = Set.of("id",                          //
                                                             "type",
                                                             "mixins");

    /// The expressions in `template`, in document order.
    public static List<Expression> find(String template) {
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(template);
        List<Expression> expressions = new ArrayList<>();
        int removeDepth = 0;
        int textStart = 0;
        int start = template.indexOf('<');
        while (true) {
            int textEnd = template.length();
            if (start >= 0) {
                textEnd = start;
            }

            if (removeDepth == 0) {
                expansions(template, textStart, textEnd, expressions);
            }

            if (start < 0) {
                break;
            }

            String skipTo = null;
            if (template.startsWith("<!--", start)) {
                skipTo = "-->";
            }
            else if (template.startsWith("<![CDATA[", start)) {
                skipTo = "]]>";
            }
            else if (template.startsWith("<?", start)) {
                skipTo = "?>";
            }
            else if (template.startsWith("<!", start)) {
                skipTo = ">"; // <!DOCTYPE …>
            }

            if (skipTo != null) {
                int end = template.indexOf(skipTo, start);
                if (end < 0) {
                    break;
                }

                textStart = end + skipTo.length();
                start = template.indexOf('<', textStart);
                continue;
            }

            TemplateReference.Tag tag = TemplateReference.Tag.parse(template, start);
            if (tag == null) {
                textStart = start;
                start = template.indexOf('<', start + 1);
                continue;
            }

            String prefix = TemplateReference.prefix(tag.name());
            String localName = TemplateReference.localName(tag.name());
            boolean remove = namespaces.isTapestry(prefix) && localName.equalsIgnoreCase("remove");
            if (template.startsWith("</", start)) {
                if (remove && removeDepth > 0) {
                    removeDepth--;
                }
            }
            else {
                if (removeDepth == 0) {
                    attributes(template, tag, namespaces, expressions);
                }

                if (remove && !tag.isSelfClosing(template)) {
                    removeDepth++;
                }
            }

            // An unfinished tag ends at the next tag's <, which must not be skipped
            int tagEnd = tag.end();
            boolean complete = tagEnd < template.length() && template.charAt(tagEnd) == '>';
            if (complete) {
                textStart = tagEnd + 1;
            }
            else {
                textStart = tagEnd;
            }

            start = template.indexOf('<', textStart);
        }

        return expressions;
    }

    /// The dereference chains of `expression`, in order, those in method arguments, lists and maps
    /// too: `a.b(c.d)` has `[a, b()]` and `[c, d]`. Literals are skipped, and `this` at the start of
    /// a chain is left out.
    public static List<List<Segment>> chains(Expression expression) {
        List<List<Segment>> chains = new ArrayList<>();
        String text = expression.text();
        chains(text, 0, text.length(), expression.offset(), chains);
        return chains;
    }

    private static void chains(String text, int from, int to, int base, List<List<Segment>> chains) {
        int i = from;
        while (i < to) {
            char c = text.charAt(i);
            if (c == QUOTE) {
                int close = text.indexOf(QUOTE, i + 1);
                if (close < 0 || close >= to) {
                    return; // unfinished string
                }

                i = close + 1;
            }
            else if (Character.isDigit(c)) {
                i = numberEnd(text, i, to);
            }
            else if (Character.isJavaIdentifierStart(c)) {
                i = chain(text, i, to, base, chains);
                if (i < 0) {
                    return; // unbalanced parentheses
                }
            }
            else {
                i++;
            }
        }
    }

    /// Reads the chain starting at `start`, adds it unless it is a literal, and returns its end; -1
    /// if a parenthesis isn't closed.
    private static int chain(String text, int start, int to, int base, List<List<Segment>> chains) {
        List<Segment> segments = new ArrayList<>();
        int i = start;
        while (true) {
            int nameEnd = i;
            while (nameEnd < to && Character.isJavaIdentifierPart(text.charAt(nameEnd))) {
                nameEnd++;
            }

            String name = text.substring(i, nameEnd);
            int nameOffset = base + i;
            i = nameEnd;
            boolean call = i < to && text.charAt(i) == '(';
            int arguments = 0;
            if (call) {
                int close = closingParenthesis(text, i, to);
                if (close < 0) {
                    return -1;
                }

                arguments = arguments(text, i + 1, close);
                chains(text, i + 1, close, base, chains);
                i = close + 1;
            }

            Segment segment = new Segment(name, nameOffset, call, arguments);
            segments.add(segment);

            int next = i;
            if (next < to && text.charAt(next) == '?') {
                next++;
            }

            boolean dereference =
                next + 1 < to && text.charAt(next) == '.' && Character.isJavaIdentifierStart(text.charAt(next + 1));
            if (!dereference) {
                break;
            }

            i = next + 1;
        }

        Segment first = segments.get(0);
        String firstName = first.name().toLowerCase(Locale.ROOT);
        if (!first.call() && LITERALS.contains(firstName)) {
            return i;
        }

        if (!first.call() && firstName.equals(THIS)) {
            segments.remove(0);
        }

        if (!segments.isEmpty()) {
            chains.add(List.copyOf(segments));
        }

        return i;
    }

    /// The end of the number at `start`: digits, letters (`10L`) and decimal points followed by a
    /// digit, so `1..5` stops before the range operator.
    private static int numberEnd(String text, int start, int to) {
        int i = start;
        while (i < to) {
            char c = text.charAt(i);
            boolean decimalPoint = c == '.' && i + 1 < to && Character.isDigit(text.charAt(i + 1));
            if (!Character.isJavaIdentifierPart(c) && !decimalPoint) {
                break;
            }

            i++;
        }

        return i;
    }

    /// The number of arguments between `from` and `to`: the commas outside of strings, lists, maps
    /// and nested calls, plus one; 0 if there is only whitespace.
    private static int arguments(String text, int from, int to) {
        int contentStart = from;
        while (contentStart < to && Character.isWhitespace(text.charAt(contentStart))) {
            contentStart++;
        }

        if (contentStart == to) {
            return 0;
        }

        int arguments = 1;
        int depth = 0;
        boolean inString = false;
        for (int i = from; i < to; i++) {
            char c = text.charAt(i);
            if (c == QUOTE) {
                inString = !inString;
            }
            else if (inString) {
                continue;
            }
            else if (c == '(' || c == '[' || c == '{') {
                depth++;
            }
            else if (c == ')' || c == ']' || c == '}') {
                depth--;
            }
            else if (c == ',' && depth == 0) {
                arguments++;
            }
        }

        return arguments;
    }

    /// The `)` matching the `(` at `open`, ignoring those in strings; -1 if there is none.
    private static int closingParenthesis(String text, int open, int to) {
        int depth = 0;
        boolean inString = false;
        for (int i = open; i < to; i++) {
            char c = text.charAt(i);
            if (c == QUOTE) {
                inString = !inString;
            }
            else if (!inString && c == '(') {
                depth++;
            }
            else if (!inString && c == ')') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }

        return -1;
    }

    /// Expansions and parameter values in the attributes of a start tag.
    private static void attributes(String template,
                                   TemplateReference.Tag tag,
                                   TemplateReference.Namespaces namespaces,
                                   List<Expression> expressions) {
        String component = ParameterReference.componentOf(tag, namespaces);
        for (TemplateReference.Attribute attribute : tag.attributes()) {
            String prefix = TemplateReference.prefix(attribute.name());
            String name = TemplateReference.localName(attribute.name());
            String lowerCaseName = name.toLowerCase(Locale.ROOT);
            boolean declaration = "xmlns".equals(prefix) || "xmlns".equals(attribute.name());
            boolean reserved = prefix != null && namespaces.isTapestry(prefix) && RESERVED.contains(lowerCaseName);
            if (declaration || reserved) {
                continue;
            }

            int valueStart = attribute.valueOffset();
            int valueEnd = valueStart + attribute.value().length();
            if (attribute.value().contains(EXPANSION)) {
                expansions(template, valueStart, valueEnd, expressions);
            }
            else if (component != null && !name.contains(".")) {
                // A parameter in any namespace (p:test), but not one of a mixin (autocomplete.minChars)
                add(template, valueStart, valueEnd, component, name, expressions);
            }
        }
    }

    /// The expansions between `from` and `to`. Like Tapestry, an expansion ends at the `}` that
    /// balances its braces outside of strings, and neither spans lines nor contains another `${`.
    private static void expansions(String template, int from, int to, List<Expression> expressions) {
        int open = template.indexOf(EXPANSION, from);
        while (open >= 0 && open < to) {
            int contentStart = open + EXPANSION.length();
            int close = expansionEnd(template, contentStart, to);
            if (close < 0) {
                open = template.indexOf(EXPANSION, contentStart);
                continue;
            }

            add(template, contentStart, close, null, null, expressions);
            open = template.indexOf(EXPANSION, close + 1);
        }
    }

    /// The `}` ending the expansion whose content starts at `start`, or -1.
    private static int expansionEnd(String template, int start, int to) {
        int depth = 1;
        boolean inString = false;
        for (int i = start; i < to; i++) {
            char c = template.charAt(i);
            if (c == '\n' || c == '\r' || (!inString && template.startsWith(EXPANSION, i))) {
                return -1;
            }

            if (c == QUOTE) {
                inString = !inString;
            }
            else if (!inString && c == '{') {
                depth++;
            }
            else if (!inString && c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }

        return -1;
    }

    /// Adds the expression between `start` and `end`, after `prop:` if there is one; nothing for
    /// other binding prefixes.
    private static void add(String template,
                            int start,
                            int end,
                            String component,
                            String parameter,
                            List<Expression> expressions) {
        int textStart = start;
        while (textStart < end && Character.isWhitespace(template.charAt(textStart))) {
            textStart++;
        }

        int textEnd = end;
        while (textEnd > textStart && Character.isWhitespace(template.charAt(textEnd - 1))) {
            textEnd--;
        }

        if (textStart == textEnd) {
            return;
        }

        String expressionComponent = component;
        String expressionParameter = parameter;
        int prefixEnd = bindingPrefixEnd(template, textStart, textEnd);
        if (prefixEnd >= 0) {
            int prefixLength = prefixEnd - textStart;
            boolean prop = prefixLength == PROP.length() && template.regionMatches(true, textStart, PROP, 0, prefixLength);
            if (!prop) {
                return;
            }

            textStart = prefixEnd + 1; // after the colon
            expressionComponent = null; // explicitly an expression
            expressionParameter = null;
        }

        String text = template.substring(textStart, textEnd);
        Expression expression = new Expression(textStart, text, expressionComponent, expressionParameter);
        expressions.add(expression);
    }

    /// The colon after a binding prefix (`prop:`, `message:`) at `start`, or -1 if there is none
    /// before `end`. A prefix is an ASCII letter followed by letters, digits, `_` and `-`.
    private static int bindingPrefixEnd(String template, int start, int end) {
        if (start >= end || !isAsciiLetter(template.charAt(start))) {
            return -1;
        }

        int i = start + 1;
        while (i < end && isPrefixChar(template.charAt(i))) {
            i++;
        }

        if (i < end && template.charAt(i) == ':') {
            return i;
        }

        return -1;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isPrefixChar(char c) {
        return isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '_' || c == '-';
    }

    private TemplateExpressions() {
    }
}
