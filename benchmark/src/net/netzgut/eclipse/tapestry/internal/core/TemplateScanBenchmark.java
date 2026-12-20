package net.netzgut.eclipse.tapestry.internal.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;

/// Measures heap allocation and time of the template scanners on real templates, outside Eclipse.
///
/// Runs each scanner over all `.tml` files below the given folders: warm-up rounds first, then
/// measured rounds. Allocation is counted per thread by the JVM, so it includes garbage that never
/// survives a collection.
///
/// `validator` repeats the text work [TemplateValidator#validate] does per template with the
/// default checks; it has to be kept in step with that method by hand.
///
/// Usage: `just bench [folder…]`, or the `java` call in the justfile recipe.
public final class TemplateScanBenchmark {

    private static final Set<String> SKIPPED_FOLDERS = Set.of("bin", "build", "target", "node_modules", ".git");
    private static final int         WARMUP_ROUNDS   = Integer.getInteger("bench.warmup", 5);
    private static final int         ROUNDS          = Integer.getInteger("bench.rounds", 10);
    private static final int         TOP             = Integer.getInteger("bench.top", 10);

    private static final com.sun.management.ThreadMXBean THREADS =
        (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    /// A template and its text.
    private record Template(Path path, String content) {
    }

    /// Allocated bytes and nanoseconds of one or more runs.
    private record Cost(long bytes, long nanos) {
    }

    /// The result of a scanner is summed up and printed, so the JIT can't drop the work.
    private static long sink;

    private TemplateScanBenchmark() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length == 0) {
            System.err.println("Usage: TemplateScanBenchmark <folder>...");
            System.exit(2);
        }

        List<Template> templates = templates(args);
        long totalChars = 0;
        for (Template template : templates) {
            totalChars += template.content().length();
        }

        System.out.printf("%d templates, %.1f MB of text; %d warm-up and %d measured rounds%n%n",
                          templates.size(),
                          megabytes(totalChars),
                          WARMUP_ROUNDS,
                          ROUNDS);

        Map<String, ToIntFunction<String>> scanners = scanners();
        System.out.printf("%-12s %12s %12s %10s%n", "scanner", "MB/round", "bytes/char", "ms/round");
        for (Map.Entry<String, ToIntFunction<String>> scanner : scanners.entrySet()) {
            Cost cost = measure(templates, scanner.getValue());
            double bytesPerChar = (double) cost.bytes() / totalChars;
            System.out.printf("%-12s %12.1f %12.1f %10.1f%n",
                              scanner.getKey(),
                              megabytes(cost.bytes()),
                              bytesPerChar,
                              cost.nanos() / 1e6);
        }

        ToIntFunction<String> validator = scanners.get("validator");
        printTop(templates, validator);
        System.out.println();
        System.out.println("(checksum " + sink + ")");
    }

    /// The scanners by name, each returning a number that depends on its whole result.
    private static Map<String, ToIntFunction<String>> scanners() {
        Map<String, ToIntFunction<String>> scanners = new LinkedHashMap<>();
        scanners.put("namespaces", content -> {
            TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(content);
            return namespaces.tapestry().size();
        });
        scanners.put("tags", TemplateScanBenchmark::tags);
        scanners.put("references", TemplateScanBenchmark::references);
        scanners.put("blocks", content -> {
            TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(content);
            List<TemplateReference.TagAt> tags = TemplateReference.tags(content);
            return ParameterReference.blocks(content, tags, namespaces).size();
        });
        scanners.put("messageKeys", content -> TemplateReference.messageKeys(content).size());
        scanners.put("expressions", TemplateScanBenchmark::expressions);
        scanners.put("root", TemplateScanBenchmark::root);
        scanners.put("comments", content -> RenderedComments.find(content).size());
        scanners.put("stax", content -> TemplateParser.parse(content).size());
        scanners.put("validator", TemplateScanBenchmark::validator);
        return scanners;
    }

    /// The text work of [TemplateValidator#validate] with the default checks, in its order.
    private static int validator(String content) {
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(content);
        List<TemplateReference.TagAt> tags = TemplateReference.tags(content);
        List<ParameterReference.Block> blocks = ParameterReference.blocks(content, tags, namespaces);
        int result = ParameterReference.namesByComponent(blocks).size();
        result += references(tags, namespaces); // validateTag
        result += TemplateReference.messageKeys(content).size(); // validateMessages
        result += expressions(content); // validateExpressions
        result += root(content); // validateRoot
        result += references(tags, namespaces); // validateDuplicateIds
        result += RenderedComments.find(content).size(); // validateComments
        return result;
    }

    private static int tags(String content) {
        int result = 0;
        for (int start = TemplateReference.nextTag(content, 0); start >= 0; start =
            TemplateReference.nextTag(content, start + 1)) {
            TemplateReference.Tag tag = TemplateReference.Tag.parse(content, start);
            if (tag != null) {
                result += tag.attributes().size();
            }
        }

        return result;
    }

    private static int references(String content) {
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(content);
        int result = 0;
        for (int start = TemplateReference.nextTag(content, 0); start >= 0; start =
            TemplateReference.nextTag(content, start + 1)) {
            if (content.startsWith("</", start)) {
                continue;
            }

            TemplateReference.Tag tag = TemplateReference.Tag.parse(content, start);
            if (tag != null) {
                List<TemplateReference> references = TemplateReference.references(tag, namespaces, false);
                result += references.size();
            }
        }

        return result;
    }

    /// The references of the start tags in `tags`.
    private static int references(List<TemplateReference.TagAt> tags, TemplateReference.Namespaces namespaces) {
        int result = 0;
        for (TemplateReference.TagAt tagAt : tags) {
            if (!tagAt.endTag()) {
                List<TemplateReference> references = TemplateReference.references(tagAt.tag(), namespaces, false);
                result += references.size();
            }
        }

        return result;
    }

    private static int expressions(String content) {
        int result = 0;
        for (TemplateExpressions.Expression expression : TemplateExpressions.find(content)) {
            List<List<TemplateExpressions.Segment>> chains = TemplateExpressions.chains(expression);
            result += chains.size();
        }

        return result;
    }

    /// What `validateRoot` does: whether the fixes apply, without building their text.
    private static int root(String content) {
        RootContainer.Root finished = RootContainer.finishedRoot(content);
        if (finished == null) {
            return 0;
        }

        TemplateReference.Attribute type = RootContainer.componentType(content, finished.tag());
        if (type == null) {
            return 1;
        }

        return 2;
    }

    private static Cost measure(List<Template> templates, ToIntFunction<String> scanner) {
        for (int round = 0; round < WARMUP_ROUNDS; round++) {
            run(templates, scanner);
        }

        long bytes = 0;
        long nanos = 0;
        for (int round = 0; round < ROUNDS; round++) {
            Cost cost = run(templates, scanner);
            bytes += cost.bytes();
            nanos += cost.nanos();
        }

        return new Cost(bytes / ROUNDS, nanos / ROUNDS);
    }

    private static Cost run(List<Template> templates, ToIntFunction<String> scanner) {
        long bytesBefore = THREADS.getCurrentThreadAllocatedBytes();
        long nanosBefore = System.nanoTime();
        for (Template template : templates) {
            sink += scanner.applyAsInt(template.content());
        }

        long nanos = System.nanoTime() - nanosBefore;
        long bytes = THREADS.getCurrentThreadAllocatedBytes() - bytesBefore;
        return new Cost(bytes, nanos);
    }

    /// The templates the validator allocates most for, with their size and number of `<p:…>` tags.
    private static void printTop(List<Template> templates, ToIntFunction<String> validator) {
        record Measured(Template template, long bytes) {
        }

        List<Measured> measured = new ArrayList<>();
        for (Template template : templates) {
            String content = template.content();
            long before = THREADS.getCurrentThreadAllocatedBytes();
            sink += validator.applyAsInt(content);
            long bytes = THREADS.getCurrentThreadAllocatedBytes() - before;
            measured.add(new Measured(template, bytes));
        }

        measured.sort(Comparator.comparingLong(Measured::bytes).reversed());
        System.out.println();
        System.out.printf("Top %d templates by validator allocation%n", TOP);
        System.out.printf("%10s %8s %8s %10s  %s%n", "KB alloc", "KB text", "<p:…>", "bytes/char", "template");
        int shown = Math.min(TOP, measured.size());
        for (Measured entry : measured.subList(0, shown)) {
            String content = entry.template().content();
            long blocks = parameterTags(content);
            double bytesPerChar = (double) entry.bytes() / content.length();
            System.out.printf("%10d %8d %8d %10.0f  %s%n",
                              entry.bytes() / 1024,
                              content.length() / 1024,
                              blocks,
                              bytesPerChar,
                              entry.template().path());
        }
    }

    private static long parameterTags(String content) {
        TemplateReference.Namespaces namespaces = TemplateReference.Namespaces.of(content);
        long count = 0;
        for (int start = TemplateReference.nextTag(content, 0); start >= 0; start =
            TemplateReference.nextTag(content, start + 1)) {
            if (content.startsWith("</", start)) {
                continue;
            }

            TemplateReference.Tag tag = TemplateReference.Tag.parse(content, start);
            if (tag != null) {
                String prefix = TemplateReference.prefix(tag.name());
                if (namespaces.isParameter(prefix)) {
                    count++;
                }
            }
        }

        return count;
    }

    private static List<Template> templates(String[] folders) throws IOException {
        List<Template> templates = new ArrayList<>();
        for (String folder : folders) {
            Path root = Path.of(folder);
            try (Stream<Path> paths = Files.walk(root)) {
                List<Path> files = paths.filter(TemplateScanBenchmark::isTemplate).sorted().toList();
                for (Path file : files) {
                    String content = read(file);
                    templates.add(new Template(file, content));
                }
            }
        }

        return templates;
    }

    private static boolean isTemplate(Path path) {
        if (!path.toString().endsWith(".tml")) {
            return false;
        }

        for (Path part : path) {
            if (SKIPPED_FOLDERS.contains(part.toString())) {
                return false;
            }
        }

        return true;
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static double megabytes(long bytes) {
        return bytes / (1024.0 * 1024.0);
    }
}
