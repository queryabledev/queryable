package it.ness.queryable.plugin.migrate;

import org.apache.maven.model.Dependency;
import org.apache.maven.model.Plugin;
import org.apache.maven.project.MavenProject;
import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.JavaType;
import org.jboss.forge.roaster.model.source.AnnotationSource;
import org.jboss.forge.roaster.model.source.FieldSource;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.jboss.forge.roaster.model.source.MethodSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

final class MigrationAnalysis {
    private static final String LEGACY_GROUP = "it.n-ess.queryable";
    private static final String LEGACY_ARTIFACT = "queryable-maven-plugin";
    private static final String EXTENSION_GROUP = "io.quarkiverse.queryable";
    private static final String EXTENSION_ARTIFACT = "quarkus-queryable";
    private static final Set<String> ACTIONS = Set.of("prePersist", "afterPersist", "postPersist", "preUpdate", "postUpdate",
            "preDelete", "postDelete", "postFetch", "postList");
    private static final Set<String> QUERY_METHODS = Set.of("getSearch", "query", "getDefaultOrderBy",
            "replaceOrderByField");
    private final List<String> lines = new ArrayList<>();

    static MigrationAnalysis inspect(MavenProject project) throws IOException {
        MigrationAnalysis analysis = new MigrationAnalysis();
        analysis.inspectProject(project);
        analysis.inspectSources(project);
        return analysis;
    }

    List<String> lines() {
        return List.copyOf(lines);
    }

    private void inspectProject(MavenProject project) throws IOException {
        lines.add("Queryable migration analysis for " + project.getGroupId() + ":" + project.getArtifactId());
        String version = project.getProperties().getProperty("quarkus.platform.version");
        String alternate = project.getProperties().getProperty("quarkus.version");
        if (version != null && alternate != null && !version.equals(alternate)) {
            lines.add("REVIEW: conflicting Quarkus version properties; resolve the effective platform version.");
            version = null;
        } else if (version == null) {
            version = alternate;
        }
        if (version == null || !version.matches("[34]\\..+")) {
            lines.add("REVIEW: Quarkus 3 or 4 version not reliably determined; no extension version selected.");
        } else {
            lines.add("Quarkus version property: " + version + " (verify against the effective BOM).");
            lines.add("Candidate extension version: " + (version.startsWith("3.") ? "3.18" : "4.0.6")
                    + " (verify compatibility with the actual platform and application).");
        }

        for (Dependency dependency : project.getDependencies()) {
            if (matches(dependency.getGroupId(), dependency.getArtifactId(), LEGACY_GROUP, LEGACY_ARTIFACT)) {
                lines.add("Legacy Queryable dependency: " + dependency.getVersion());
            }
            if (matches(dependency.getGroupId(), dependency.getArtifactId(), EXTENSION_GROUP, EXTENSION_ARTIFACT)) {
                lines.add("Existing Quarkus Queryable dependency: " + dependency.getVersion()
                        + "; inspect any partial migration before changing it.");
            }
        }
        for (Plugin plugin : project.getBuildPlugins()) {
            if (matches(plugin.getGroupId(), plugin.getArtifactId(), LEGACY_GROUP, LEGACY_ARTIFACT)) {
                lines.add("Legacy Queryable build plugin: " + plugin.getVersion()
                        + "; inspect executions and inherited configuration before removal.");
            }
        }
        lines.add("REVIEW: inherited dependencies, profiles, plugin management and other Queryable goals"
                + " require separate verification.");
        if (project.getFile() != null && project.getFile().isFile() && project.getFile().length() > 0) {
            PomMigration.Result prepared = PomMigration.prepare(
                    Files.readString(project.getFile().toPath(), StandardCharsets.UTF_8), version);
            if (prepared.ready()) {
                lines.add("PREVIEW: candidate POM rewrite prepared in memory; verify the effective BOM"
                        + " and complete source migration before applying it.");
            } else {
                for (String blocker : prepared.blockers()) {
                    lines.add("REVIEW: POM rewrite blocked: " + blocker);
                }
            }
        } else {
            lines.add("REVIEW: POM rewrite cannot be prepared because the project file is missing or empty.");
        }
    }

    private void inspectSources(MavenProject project) throws IOException {
        Path base = project.getBasedir().toPath();
        Path root = base.resolve("src/main/java");
        if (!Files.isDirectory(root)) {
            lines.add("REVIEW: src/main/java not found; custom source roots require manual inspection.");
            return;
        }
        int scanned = 0;
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                scanned++;
                String source = Files.readString(path, StandardCharsets.UTF_8);
                if (!relevant(source)) {
                    continue;
                }
                JavaType<?> parsed;
                try {
                    parsed = Roaster.parse(source);
                } catch (RuntimeException e) {
                    throw new IOException("Cannot parse " + base.relativize(path), e);
                }
                if (parsed.hasSyntaxErrors()) {
                    throw new IOException("Syntax errors in " + base.relativize(path) + ": "
                            + parsed.getSyntaxErrors());
                }
                if (parsed instanceof JavaClassSource javaClass) {
                    inspectClass(base.relativize(path), javaClass);
                } else {
                    lines.add("REVIEW: Queryable references in non-class source " + base.relativize(path));
                }
            }
        }
        lines.add("Scanned " + scanned + " Java files under src/main/java.");
        lines.add("REVIEW: test sources, generated sources, custom source roots and external clients"
                + " are not analysed.");
        lines.add("REVIEW: compare status, listSize and pagination headers, and JSON responses against"
                + " a consistent baseline; date range and lifecycle semantics may differ.");
        lines.add("REVIEW: legacy V3 rounds startRow down to a page boundary; the extension uses an exact offset."
                + " With pageSize=0 the reported pageSize can also differ.");
        lines.add("REVIEW: legacy /listSize and /{id}/exist routes and their response formats need explicit migration.");
        lines.add("REVIEW: legacy QList parameter names can be plural; verify all client query parameters.");
        lines.add("REVIEW: legacy filters ignore blank values; the extension can apply them."
                + " List whitespace, empty entries and numeric conversion can also differ.");
        lines.add("REVIEW: the extension supports additional filter operators; parameters ignored by V3"
                + " may change results after migration.");
        lines.add("REVIEW: legacy post-persist and post-update hooks run in finally blocks;"
                + " extension callbacks and proceed() are not equivalent.");
    }

    private boolean relevant(String source) {
        return source.contains("it.ness.queryable.annotations") || source.contains("RsRepositoryServiceV3")
                || source.contains("RsRepositoryServiceV4") || source.contains("@Filter")
                || source.contains("io.quarkiverse.queryable");
    }

    private void inspectClass(Path path, JavaClassSource type) {
        String superType = type.getSuperType();
        boolean service = superType != null && (superType.contains("RsRepositoryServiceV3")
                || superType.contains("RsRepositoryServiceV4"));
        if (type.getName().equals("RsRepositoryServiceV3") || type.getName().equals("RsRepositoryServiceV4")) {
            lines.add("REVIEW: legacy base service " + path
                    + "; compare its implementation and inherited behaviour before migrating subclasses.");
        }
        if (service) {
            lines.add("REVIEW: service " + path + " extends " + superType);
            AnnotationSource<JavaClassSource> route = type.getAnnotation("Path");
            if (route != null) {
                lines.add("  Existing @Path: " + route.getLiteralValue());
            }
            for (MethodSource<JavaClassSource> method : type.getMethods()) {
                if (ACTIONS.contains(method.getName())) {
                    lines.add("  Lifecycle method: " + method.getName()
                            + " (check ordering, exceptions and transaction boundaries).");
                } else if (QUERY_METHODS.contains(method.getName())) {
                    lines.add("  Query or sorting method: " + method.getName()
                            + " (generated or custom; verify before replacing).");
                } else if (method.getAnnotation("QPreservedFilter") != null) {
                    lines.add("  Preserved filter hook: " + method.getName());
                } else if (!method.isConstructor() && !method.getName().equals("getId")) {
                    lines.add("  Additional method: " + method.getName() + " (check routes and references).");
                }
            }
            if (superType.contains("RsRepositoryServiceV3")) {
                V3LifecycleMigration.Result lifecycle = V3LifecycleMigration.prepare(type);
                if (lifecycle.ready() && lifecycle.converted() > 0) {
                    lines.add("PREVIEW: " + lifecycle.converted() + " lifecycle callback(s) prepared in memory for "
                            + path + "; the resource migration is still required.");
                } else if (!lifecycle.ready()) {
                    for (String blocker : lifecycle.blockers()) {
                        lines.add("REVIEW: lifecycle migration blocked for " + path + ": " + blocker);
                    }
                }
            }
        }
        if (type.getAnnotation("QPreserveFilters") != null) {
            lines.add("REVIEW: preserved filters in " + path + "; retain definitions and inspect activation hooks.");
        }
        if (type.getAnnotation("QRs") != null) {
            lines.add("REVIEW: Queryable entity/resource in " + path
                    + "; verify the actual REST path and avoid duplicate routes.");
        }
        for (FieldSource<JavaClassSource> field : type.getFields()) {
            if (field.getAnnotation("QList") != null) {
                lines.add("REVIEW: QList field " + path + "#" + field.getName()
                        + "; verify the legacy plural query parameter.");
            }
        }
        if (type.getAnnotation("FilterDef") != null || type.getAnnotation("FilterDefs") != null
                || type.getAnnotation("Filter") != null || type.getAnnotation("Filters") != null) {
            lines.add("REVIEW: Hibernate filter annotations in " + path
                    + "; structural matches do not establish whether a definition is custom.");
        }
        for (V3FilterAnalysis.Finding finding : V3FilterAnalysis.inspect(type)) {
            lines.add((finding.matching() ? "CANDIDATE: " : "REVIEW: ") + path + " filter "
                    + finding.filter() + ": " + finding.reason()
                    + (finding.queryParameter().isEmpty() ? "" : " [" + finding.queryParameter() + "]"));
        }
        if (type.getAnnotation("Entity") != null
                && type.toUnformattedString().contains("it.ness.queryable.annotations.")) {
            V3EntityMigration.Result prepared = V3EntityMigration.prepare(type);
            if (prepared.ready()) {
                lines.add("PREVIEW: candidate entity rewrite prepared in memory for " + path
                        + "; service and POM still require migration.");
            } else {
                lines.add("REVIEW: entity rewrite blocked for " + path + " (" + prepared.blockers().size()
                        + " issue(s)); no candidate source was prepared.");
                for (String blocker : prepared.blockers()) {
                    lines.add("  Entity blocker: " + blocker);
                }
            }
        }
    }

    private static boolean matches(String group, String artifact, String expectedGroup, String expectedArtifact) {
        return expectedGroup.equals(group) && expectedArtifact.equals(artifact);
    }
}
