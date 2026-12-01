package net.netzgut.eclipse.tapestry.internal.core;

/// Removing an attribute Tapestry ignores from a template, with the whitespace before it, so
/// `<t:grid sorce="x" source="y">` becomes `<t:grid source="y">`.
public final class AttributeRemoval {

    /// The edit removing the attribute whose local name `localName` starts at `offset`; `null` if
    /// there is no such attribute there, e.g. because the template changed since it was validated.
    public static TemplateEdit remove(String template, int offset, String localName) {
        if (offset < 0 || localName.isEmpty()) {
            return null;
        }

        TemplateReference.Tag tag = tagAt(template, offset);
        if (tag == null) {
            return null;
        }

        for (TemplateReference.Attribute attribute : tag.attributes()) {
            String name = attribute.name();
            String attributeLocalName = TemplateReference.localName(name);
            int nameEnd = attribute.nameOffset() + name.length();
            int localNameOffset = nameEnd - attributeLocalName.length();
            if (localNameOffset != offset || !attributeLocalName.equals(localName)) {
                continue;
            }

            int nameOffset = attribute.nameOffset();
            int start = Strings.whitespaceStart(template, nameOffset);
            String value = attribute.value();
            int end = attribute.valueOffset() + value.length() + 1; // closing quote
            return new TemplateEdit(start, end - start, "");
        }

        return null;
    }

    /// The start tag containing `offset`, or `null`. Scans forward, because a `>` in a quoted value
    /// would stop a backward search.
    private static TemplateReference.Tag tagAt(String template, int offset) {
        for (int start = TemplateReference.nextTag(template, 0);
             start >= 0 && start < offset;
             start = TemplateReference.nextTag(template, start + 1)) {
            if (template.startsWith("</", start)) {
                continue;
            }

            TemplateReference.Tag tag = TemplateReference.Tag.parse(template, start);
            if (tag != null && tag.end() >= offset) {
                return tag;
            }
        }

        return null;
    }

    private AttributeRemoval() {
    }
}
