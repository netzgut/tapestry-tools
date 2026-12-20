# Changelog

## 0.3.0 - 2026-12-20

### Added

*   Template validation shows in the _Progress_ view, with the number of templates and the current project, and can be canceled there.

### Changed

*   Validating templates takes much less memory and time.
    A full validation of a workspace with about 25 Tapestry projects allocated 130 GB before and 19 GB now, and took 35 seconds instead of 2 minutes 15.
    Reading the templates themselves allocates 77% less, 96 MB instead of 414 MB for 1,176 templates.
*   Supertypes and type names are read from the declarations and imports, instead of building type hierarchies and resolving each name with JDT.
*   Library mappings are searched once for the whole workspace, instead of once per project.

## 0.2.2 - 2026-12-04

### Fixed

*   Starting Eclipse no longer validates all templates.
    Only the changes since the last session are validated, and all templates once after an update of the plugin.

## 0.2.1 - 2026-12-03

### Added

*   Quick fix that turns an HTML root element with `t:type` into the component's element.
    `<div t:type="layout/main">` becomes `<t:layout.main>`.

### Fixed

*   The root element check reports HTML elements only, also those with `t:type` or `t:id`.
    A component element in the Tapestry or a library namespace, as `<t:layout>`, is fine as root.
*   A check turned on and then changed to another severity right away now validates all templates.
*   The property check matches a method call by name and number of arguments, like Tapestry.
    It no longer follows the return type of another overload.
    It stays silent for overloads with the same number of parameters.
*   Expressions inside `<t:remove>` right after an unfinished tag are no longer checked.
*   The quick fix for rendered comments uses only a Tapestry prefix declared on an enclosing element.

## 0.2.0 - 2026-12-02

### Added

*   Quick fixes for template problems, on <kbd>Ctrl</kbd>+<kbd>1</kbd> in the WTP XML editor and the Generic Editor and in the _Problems_ view.
    They show the Tapestry logo, and each one can be applied to all matching markers at once.
*   Quick fix that removes a parameter the component doesn't declare.
*   Quick fix that adds a missing `message:` key to the catalog of the page or component.
*   Check for required parameters without a binding or a default, as errors.
    A binding can be an attribute in any namespace (`p:test` too), a `<p:name>` block or the `@Component` field's parameters.
*   Check for component and block ids used twice in a template, as errors.
*   Optional check for comments Tapestry sends to the client, with a quick fix that wraps them in `<t:remove>`.
*   Optional check for a root element other than `<t:container>` or `<t:extend>`, with a quick fix that wraps it in a `<t:container>`.
*   Optional check for properties and methods in property expressions that their type doesn't have.
    It is off by default.
    It stays silent where it can't be sure: type variables, unresolved types, and templates whose class has subclasses.

### Fixed

*   Only `t:id` and `t:mixins` count as a component's id and mixins.
    A plain `id` or `mixins` is a parameter, as in Tapestry.
    Event handler proposals, navigation and the component id check used the wrong id before.
*   Changing a check's severity no longer validates all templates again.
    Warning and error only change the markers, ignore removes them, and a check turned on validates for itself alone.
    Saved templates are validated first.

## 0.1.0 - 2026-10-21

First release.

*   Navigation between page, component and mixin classes and their templates, message catalogs and assets: a switch command, a Quick Switch popup, and Cmd/Ctrl+click in templates and Java.
*   Renaming or moving a class or package also renames or moves its related files, locale variants and overrides included.
*   Content assist in templates for components, mixins, pages, message keys, parameters and property expressions.
*   Content assist in Java for event handlers, page activation, render phase and lifecycle methods, and message keys.
*   Hover in templates with the Javadoc of components, pages, parameters and properties.
*   Template validation for unknown components, mixins, pages, parameters and `message:` keys, and optionally component ids without a field or event handler.
