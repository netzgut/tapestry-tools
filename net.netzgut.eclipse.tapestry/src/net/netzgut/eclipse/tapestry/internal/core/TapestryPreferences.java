package net.netzgut.eclipse.tapestry.internal.core;

import java.util.List;

import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.core.runtime.preferences.DefaultScope;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;

/// Workspace-wide settings, edited on Preferences > Tapestry.
///
/// Eclipse preferences live in layered scopes: values the user changed are stored in the instance
/// scope (`.metadata/.plugins/org.eclipse.core.runtime/.settings/<bundle>.prefs`), and lookups fall
/// back to the default scope, which [Initializer] fills on first access.
public final class TapestryPreferences {

    public static final String QUALIFIER = "net.netzgut.eclipse.tapestry";

    /// Folders containing templates/messages that replace those of a component living elsewhere,
    /// named either `<SimpleName>.tml` or `<fully.qualified.Name>.tml`.
    public static final String OVERRIDE_FOLDERS = "overrideFolders";

    /// Extensions of files named like a class that should not be treated as its resources,
    /// e.g. backups.
    public static final String IGNORED_EXTENSIONS = "ignoredExtensions";

    /// Generate `@OnEvent`, `@SetupRender`… on proposed methods in addition to the
    /// conventional name.
    public static final String ANNOTATE_HANDLERS = "annotateHandlers";

    /// Which kinds of content assist proposals are offered; in Java, the JDT category switches
    /// them all.
    public static final String PROPOSE_EVENT_HANDLERS    = "proposeEventHandlers";
    public static final String PROPOSE_LIFECYCLE_METHODS = "proposeLifecycleMethods";
    public static final String PROPOSE_MESSAGE_KEYS      = "proposeMessageKeys";
    public static final String PROPOSE_TEMPLATE_NAMES    = "proposeTemplateNames";

    /// Javadoc and parameters of components, parameters and properties when hovering them
    /// in templates.
    public static final String TEMPLATE_HOVER = "templateHover";

    /// Severity of each template check: [#ERROR], [#WARNING] or [#IGNORE].
    public static final String VALIDATE_COMPONENTS          = "validation.unknownComponents";
    public static final String VALIDATE_PAGES               = "validation.unknownPages";
    public static final String VALIDATE_PARAMETERS          = "validation.unknownParameters";
    public static final String VALIDATE_REQUIRED_PARAMETERS = "validation.requiredParameters";
    public static final String VALIDATE_MESSAGES            = "validation.missingMessages";
    public static final String VALIDATE_COMPONENT_IDS       = "validation.unusedComponentIds";
    public static final String VALIDATE_DUPLICATE_IDS       = "validation.duplicateIds";
    public static final String VALIDATE_RENDERED_COMMENTS   = "validation.renderedComments";
    public static final String VALIDATE_ROOT_CONTAINER      = "validation.rootContainer";
    public static final String VALIDATE_PROPERTIES          = "validation.unknownProperties";

    public static final String ERROR   = "error";
    public static final String WARNING = "warning";
    public static final String IGNORE  = "ignore";

    public static boolean isEnabled(String booleanKey) {
        return Platform.getPreferencesService().getBoolean(QUALIFIER, booleanKey, true, null);
    }

    /// [#ERROR], [#WARNING] or [#IGNORE].
    public static String severity(String key) {
        return Platform.getPreferencesService().getString(QUALIFIER, key, WARNING, null);
    }

    /// The severity `value` stands for, as stored for `key` in the instance scope:
    /// [#ERROR], [#WARNING] or [#IGNORE], and the default for `null`, which means not set.
    public static String severity(String key, Object value) {
        if (value instanceof String severity) {
            return severity;
        }

        IEclipsePreferences defaults = DefaultScope.INSTANCE.getNode(QUALIFIER);
        return defaults.get(key, WARNING);
    }

    public static boolean annotateHandlers() {
        return Platform.getPreferencesService().getBoolean(QUALIFIER, ANNOTATE_HANDLERS, true, null);
    }

    public static List<String> overrideFolders() {
        String value = get(OVERRIDE_FOLDERS);
        return TapestryConventions.splitList(value);
    }

    public static List<String> ignoredExtensions() {
        String value = get(IGNORED_EXTENSIONS);
        return TapestryConventions.splitList(value);
    }

    private static String get(String key) {
        // null contexts: instance scope, then default scope
        return Platform.getPreferencesService().getString(QUALIFIER, key, "", null);
    }

    /// Registered in plugin.xml; called once, the first time the default scope of our bundle
    /// is read.
    public static class Initializer extends AbstractPreferenceInitializer {

        @Override
        public void initializeDefaultPreferences() {
            IEclipsePreferences defaults = DefaultScope.INSTANCE.getNode(QUALIFIER);
            defaults.put(OVERRIDE_FOLDERS, "overrides");
            defaults.put(IGNORED_EXTENSIONS, "bak, orig");
            defaults.putBoolean(ANNOTATE_HANDLERS, true);
            defaults.putBoolean(PROPOSE_EVENT_HANDLERS, true);
            defaults.putBoolean(PROPOSE_LIFECYCLE_METHODS, true);
            defaults.putBoolean(PROPOSE_MESSAGE_KEYS, true);
            defaults.putBoolean(PROPOSE_TEMPLATE_NAMES, true);
            defaults.putBoolean(TEMPLATE_HOVER, true);
            defaults.put(VALIDATE_COMPONENTS, WARNING);
            defaults.put(VALIDATE_PAGES, WARNING);
            defaults.put(VALIDATE_PARAMETERS, WARNING);
            // Tapestry fails to load the page
            defaults.put(VALIDATE_REQUIRED_PARAMETERS, ERROR);
            defaults.put(VALIDATE_MESSAGES, WARNING);
            // A component id needs neither a field nor a handler
            defaults.put(VALIDATE_COMPONENT_IDS, IGNORE);
            // Tapestry fails to load the page
            defaults.put(VALIDATE_DUPLICATE_IDS, ERROR);
            // Comments are often meant for the client, or harmless there
            defaults.put(VALIDATE_RENDERED_COMMENTS, IGNORE);
            // Any root element works; wrapping it in a container is a house style
            defaults.put(VALIDATE_ROOT_CONTAINER, IGNORE);
            // Checked through the Java model, which may miss generated or non-Java members
            defaults.put(VALIDATE_PROPERTIES, IGNORE);
        }
    }

    private TapestryPreferences() {
    }

}
