package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.AnnotationSource;
import org.jboss.forge.roaster.model.source.JavaClassSource;

import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.ImportTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Prepares an entity rewrite in memory. A service and POM migration must be
 * validated before the result can be written to a project.
 */
final class V3EntityMigration {
    private static final String LEGACY = "it.ness.queryable.annotations.";
    private static final String EXTENSION = "io.quarkiverse.queryable.runtime.";
    private static final Set<String> FIELD_ANNOTATIONS =
            Set.of("Q", "QLike", "QList", "QNil", "QNotNil", "QLogicalDelete");

    record Result(String source, List<String> blockers) {
        boolean ready() {
            return blockers.isEmpty();
        }
    }

    static Result prepare(JavaClassSource original) {
        return prepare(original, false, false, true);
    }

    static Result prepareForApply(JavaClassSource original, boolean preserveFilters, boolean hasService) {
        return prepare(original, true, preserveFilters, hasService);
    }

    private static Result prepare(JavaClassSource original, boolean experimental, boolean preserveFilters,
                                  boolean hasService) {
        List<String> blockers = new ArrayList<>();
        String superType = original.getSuperType();
        if (!experimental && superType != null && !superType.equals("java.lang.Object")
                && !superType.equals("io.quarkus.hibernate.orm.panache.PanacheEntity")
                && !superType.equals("io.quarkus.hibernate.orm.panache.PanacheEntityBase")) {
            blockers.add("Custom superclass requires inherited filter and annotation analysis: " + superType);
        }
        var findings = V3FilterAnalysis.inspect(original);
        for (var finding : findings) {
            if (!experimental && !finding.matching()) {
                blockers.add(finding.filter() + ": " + finding.reason());
            }
        }
        Set<String> matchedFilters = new HashSet<>();
        for (var finding : findings) {
            if (finding.matching()) {
                matchedFilters.add(finding.filter());
            }
        }
        for (AnnotationSource<JavaClassSource> annotation : original.getAnnotations()) {
            String name = annotation.getQualifiedName();
            if (name.startsWith(LEGACY) && !name.equals(LEGACY + "QRs") && !name.equals(LEGACY + "QOrderBy")) {
                blockers.add("Unsupported class annotation: " + name);
            }
            if (name.equals(LEGACY + "QOrderBy")
                    && (annotation.getStringValue() == null || annotation.getStringValue().isBlank())) {
                blockers.add("QOrderBy must have a non-empty literal value");
            }
            if (name.equals("org.hibernate.annotations.Filter") || name.equals("org.hibernate.annotations.FilterDef")) {
                if (!experimental && !matchedFilters.contains(annotation.getStringValue("name"))) {
                    blockers.add("Unmatched Hibernate filter: " + annotation.getStringValue("name"));
                }
            } else if (!experimental && (name.equals("org.hibernate.annotations.Filters")
                    || name.equals("org.hibernate.annotations.FilterDefs"))) {
                blockers.add("Hibernate filter containers require manual review");
            } else if ((annotation.getName().equals("Filter") || annotation.getName().equals("FilterDef"))
                    && !name.startsWith("org.hibernate.annotations.")) {
                blockers.add("Ambiguous filter annotation: " + annotation.getName());
            }
        }
        original.getFields().forEach(field -> field.getAnnotations().forEach(annotation -> {
            String name = annotation.getQualifiedName();
            if (name.startsWith(LEGACY) && !FIELD_ANNOTATIONS.contains(name.substring(LEGACY.length()))) {
                blockers.add("Unsupported field annotation on " + field.getName() + ": " + name);
            }
            if (name.startsWith("org.hibernate.annotations.Filter")) {
                blockers.add("Hibernate field filter on " + field.getName() + " requires manual review");
            }
        }));
        original.getMethods().forEach(method -> method.getAnnotations().forEach(annotation -> {
            if (annotation.getQualifiedName().startsWith(LEGACY)) {
                blockers.add("Unsupported method annotation on " + method.getName() + ": "
                        + annotation.getQualifiedName());
            }
        }));
        original.getImports().forEach(imported -> {
            String name = imported.getQualifiedName();
            if (name.startsWith(LEGACY) && !FIELD_ANNOTATIONS.contains(name.substring(LEGACY.length()))
                    && !name.equals(LEGACY + "QRs") && !name.equals(LEGACY + "QOrderBy")) {
                blockers.add("Unsupported legacy import: " + name);
            }
            if (name.startsWith(EXTENSION) && (FIELD_ANNOTATIONS.contains(name.substring(EXTENSION.length()))
                    || name.equals(EXTENSION + "QOrderBy") || name.equals(EXTENSION + "QRs"))) {
                blockers.add("Existing extension annotation import requires manual review: " + name);
            }
        });
        if (!blockers.isEmpty()) {
            return new Result(null, List.copyOf(blockers));
        }

        Set<String> migratedAnnotations = new HashSet<>();
        original.getFields().forEach(field -> field.getAnnotations().forEach(annotation -> {
            if (annotation.getQualifiedName().startsWith(LEGACY)) {
                migratedAnnotations.add(annotation.getQualifiedName().substring(LEGACY.length()));
            }
        }));
        if (original.getAnnotation(LEGACY + "QOrderBy") != null) {
            migratedAnnotations.add("QOrderBy");
        }
        JavaClassSource migrated = Roaster.parse(JavaClassSource.class, original.toUnformattedString());
        for (var annotation : List.copyOf(migrated.getAnnotations())) {
            String name = annotation.getQualifiedName();
            String filterName = annotation.getStringValue("name");
            if (!preserveFilters
                    && (name.equals("org.hibernate.annotations.Filter") || name.equals("org.hibernate.annotations.FilterDef"))
                    && matchedFilters.contains(filterName)) {
                migrated.removeAnnotation(annotation);
            } else if (hasService && name.equals(LEGACY + "QRs")) {
                migrated.removeAnnotation(annotation);
            } else if (name.equals(LEGACY + "QRs")) {
                annotation.setName("QRs");
            } else if (name.equals(LEGACY + "QOrderBy")) {
                annotation.setName("QOrderBy");
            }
        }
        for (var field : migrated.getFields()) {
            for (var annotation : List.copyOf(field.getAnnotations())) {
                String name = annotation.getQualifiedName();
                if (!name.startsWith(LEGACY)) {
                    continue;
                }
                String simpleName = name.substring(LEGACY.length());
                if (simpleName.equals("QList")) {
                    annotation.setStringValue("name", V3FilterAnalysis.plural(field.getName()));
                } else if (simpleName.equals("QNil") || simpleName.equals("QNotNil")) {
                    if (annotation.getStringValue("prefix") == null) {
                        annotation.setStringValue("prefix", simpleName.equals("QNil") ? "nil" : "notNil");
                    }
                }
                annotation.setName(targetAnnotation(simpleName));
            }
        }
        if (!hasService && original.getAnnotation(LEGACY + "QRs") != null) {
            migratedAnnotations.add("QRs");
        }
        for (String name : FIELD_ANNOTATIONS) {
            migrated.removeImport(LEGACY + name);
        }
        migrated.removeImport(LEGACY + "QOrderBy");
        migrated.removeImport(LEGACY + "QRs");
        for (String name : migratedAnnotations) {
            migrated.addImport(EXTENSION + targetAnnotation(name));
        }
        removeUnusedImports(migrated);
        return new Result(migrated.toString(), List.of());
    }

    private static void removeUnusedImports(JavaClassSource entity) {
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalArgumentException("A JDK compiler is required to analyze imports");
        }
        String source = entity.toString();
        JavaFileObject file = new SimpleJavaFileObject(
                URI.create("string:///" + entity.getName() + ".java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return source;
            }
        };
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        Set<String> usedNames = new HashSet<>();
        try (var manager = compiler.getStandardFileManager(diagnostics, null, null)) {
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics, List.of("-proc:none"), null, List.of(file));
            for (var unit : task.parse()) {
                new TreeScanner<Void, Void>() {
                    @Override
                    public Void visitImport(ImportTree tree, Void unused) {
                        return null;
                    }

                    @Override
                    public Void visitIdentifier(IdentifierTree tree, Void unused) {
                        usedNames.add(tree.getName().toString());
                        return super.visitIdentifier(tree, unused);
                    }
                }.scan(unit, null);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot analyze imports in " + entity.getQualifiedName(), e);
        }
        if (diagnostics.getDiagnostics().stream().anyMatch(d -> d.getKind() == Diagnostic.Kind.ERROR)) {
            throw new IllegalArgumentException("Cannot analyze imports in " + entity.getQualifiedName()
                    + ": " + diagnostics.getDiagnostics());
        }
        var documentation = Pattern.compile("(?s)/\\*\\*.*?\\*/").matcher(source);
        while (documentation.find()) {
            var names = Pattern.compile("\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*")
                    .matcher(documentation.group());
            while (names.find()) usedNames.add(names.group());
        }
        for (var imported : List.copyOf(entity.getImports())) {
            if (!imported.isWildcard() && !usedNames.contains(imported.getSimpleName())) {
                entity.removeImport(imported);
            }
        }
    }

    private static String targetAnnotation(String name) {
        return switch (name) {
            case "QNil" -> "QNotNil";
            case "QNotNil" -> "QNil";
            default -> name;
        };
    }
}
