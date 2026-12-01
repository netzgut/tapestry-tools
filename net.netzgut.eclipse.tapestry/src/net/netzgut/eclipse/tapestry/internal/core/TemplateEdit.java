package net.netzgut.eclipse.tapestry.internal.core;

/// A quick fix's change to a template: replace `length` characters at `offset` with `text`.
public record TemplateEdit(int offset, int length, String text) {

    public String applyTo(String template) {
        String before = template.substring(0, this.offset);
        String after = template.substring(this.offset + this.length);
        return before + this.text + after;
    }
}
