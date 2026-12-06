package it.ness.queryable.plugin.migrate;

import org.apache.maven.project.MavenProject;
import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.JavaType;
import org.jboss.forge.roaster.model.source.JavaClassSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

final class V3Migration {
    private static final String LEGACY = "it.ness.queryable.annotations.";
    private static final Pattern FILTER_CALL = Pattern.compile("\\bsearch\\s*\\.\\s*filter\\s*\\(");
    private static final Pattern NAMED_FILTER = Pattern.compile("\\bsearch\\s*\\.\\s*filter\\s*\\(\\s*\"([^\"]+)\"");
    private static final Pattern DEFAULT_ORDER = Pattern.compile("^\\s*return\\s+(\"(?:\\\\.|[^\"\\\\])*\")\\s*;\\s*$");
    private static final Pattern SEARCH_CALL = Pattern.compile("\\b([\\w$]+(?:\\.[\\w$]+)*)\\s*\\(");
    private static final Set<String> SEARCH_HELPERS = Set.of(
            "if", "sort", "nn", "get", "_integer", "_long", "_boolean", "_double", "_float",
            "asList", "asLongList", "asIntegerList", "asBigIntegerList", "asBigDecimalList",
            "likeParamToLowerCase", "Map.of", "LocalDate.parse", "LocalDateTime.parse",
            "OffsetDateTime.parse", "Instant.parse", "search.filter");

    record Change(Path path, String before, String after) {
    }

    record Plan(List<Change> changes, List<String> warnings) {
        void apply() throws IOException {
            for (Change change : changes) {
                if (change.before() == null ? Files.exists(change.path()) || Files.isSymbolicLink(change.path())
                        : Files.isSymbolicLink(change.path())
                        || !Files.readString(change.path(), StandardCharsets.UTF_8).equals(change.before())) {
                    throw new IOException("File changed during migration or is a symbolic link: " + change.path());
                }
            }
            List<Change> written = new ArrayList<>();
            try {
                for (Change change : changes) {
                    if (change.before() == null) {
                        Files.createFile(change.path());
                        written.add(change);
                    }
                    write(change.path(), change.after());
                    if (change.before() != null) written.add(change);
                }
            } catch (IOException failure) {
                for (int i = written.size() - 1; i >= 0; i--) {
                    try {
                        Change change = written.get(i);
                        if (change.before() == null) Files.deleteIfExists(change.path());
                        else write(change.path(), change.before());
                    } catch (IOException rollback) {
                        failure.addSuppressed(rollback);
                    }
                }
                throw failure;
            }
        }
    }

    static Plan prepare(MavenProject project) throws IOException {
        Path pomPath = project.getFile().toPath();
        String pomSource = Files.readString(pomPath, StandardCharsets.UTF_8);
        String version = project.getProperties().getProperty("quarkus.platform.version");
        if (version == null) version = project.getProperties().getProperty("quarkus.version");
        PomMigration.Result pom = PomMigration.prepare(pomSource, version);
        if (!pom.ready()) {
            throw new IllegalArgumentException("POM migration blocked: " + pom.blockers());
        }
        Path sourceRoot = project.getBasedir().toPath().resolve("src/main/java");
        if (!Files.isDirectory(sourceRoot)) {
            throw new IOException("Source directory not found: " + sourceRoot);
        }
        Map<Path, String> sources = new LinkedHashMap<>();
        Map<Path, JavaClassSource> classes = new LinkedHashMap<>();
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java"))
                    .filter(Files::isRegularFile).sorted().toList()) {
                String source = Files.readString(path, StandardCharsets.UTF_8);
                if (!source.contains(LEGACY) && !source.contains("RsRepositoryServiceV3")) continue;
                JavaType<?> parsed = Roaster.parse(source);
                if (parsed.hasSyntaxErrors()) {
                    throw new IOException("Syntax errors in " + path + ": " + parsed.getSyntaxErrors());
                }
                if (!(parsed instanceof JavaClassSource type)) {
                    throw new IOException("Unsupported Queryable source: " + path);
                }
                sources.put(path, source);
                classes.put(path, type);
            }
        }
        Map<String, Path> services = new HashMap<>();
        for (var entry : classes.entrySet()) {
            var types = V3ServiceMigration.types(entry.getValue());
            if (types == null) continue;
            String entity = entry.getValue().resolveType(types.entity());
            if (services.putIfAbsent(entity, entry.getKey()) != null) {
                throw new IllegalArgumentException("Multiple V3 services for " + entity);
            }
        }
        Map<Path, Change> changes = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        List<String> blockers = new ArrayList<>();
        Set<Path> migratedServices = new HashSet<>();
        boolean existingRestDataMapper;
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            existingRestDataMapper = paths.filter(path -> path.toString().endsWith(".java"))
                    .filter(Files::isRegularFile)
                    .anyMatch(path -> {
                        try {
                            return Files.readString(path, StandardCharsets.UTF_8).contains("RestDataPanacheException");
                        } catch (IOException error) {
                            throw new java.io.UncheckedIOException(error);
                        }
                    });
        } catch (java.io.UncheckedIOException error) {
            throw error.getCause();
        }
        String preActionMapper = null;
        boolean listenerPreUpdate = false;
        for (var entry : classes.entrySet()) {
            JavaClassSource entity = entry.getValue();
            if (!sources.get(entry.getKey()).contains(LEGACY)) continue;
            Path servicePath = services.get(entity.getQualifiedName());
            JavaClassSource service = servicePath == null ? null : classes.get(servicePath);
            boolean preserve = service != null && needsLegacyList(entity, service);
            var resourceFilters = preserve ? V3ResourceFilterMigration.inspect(entity, service)
                    : List.<V3ResourceFilterMigration.Filter>of();
            if (!resourceFilters.isEmpty() && !V3ResourceFilterMigration.hasExpectedHelpers(sourceRoot, service)) {
                resourceFilters = List.of();
            }
            var helperFilters = preserve && resourceFilters.isEmpty()
                    ? V3HelperFilterMigration.inspect(sourceRoot, entity, service) : null;
            var ownerResource = preserve && resourceFilters.isEmpty() && helperFilters == null
                    ? V3OwnerResourceMigration.inspect(sourceRoot, entity, service) : null;
            boolean nativeService = ownerResource != null || service != null && V3ServiceMigration.canUseNativeService(service,
                    preserve && resourceFilters.isEmpty() && helperFilters == null);
            if (service != null && !nativeService) {
                blockers.add(servicePath + (preserve
                        ? " (custom search or filters require manual migration)"
                        : " (legacy lifecycle or service behavior requires manual migration)"));
                continue;
            }
            var entityRoute = entity.getAnnotation(LEGACY + "QRs");
            var serviceRoute = service == null ? null : service.getAnnotation("Path");
            boolean matchingRoute = entityRoute != null && serviceRoute != null
                    && entityRoute.getLiteralValue() != null
                    && entityRoute.getLiteralValue().equals(serviceRoute.getLiteralValue());
            boolean resource = service != null && (!V3ServiceMigration.canUseListener(service, false)
                    || !matchingRoute || !resourceFilters.isEmpty() || helperFilters != null || ownerResource != null);
            if (!resource && service != null && V3ServiceMigration.hasPreActions(service)) {
                if (existingRestDataMapper || service.getPackage() == null || service.getPackage().isBlank()) {
                    resource = true;
                    warnings.add("Kept a custom resource for " + entity.getQualifiedName()
                            + " because a safe shared pre-action mapper could not be generated.");
                } else if (preActionMapper == null) {
                    Path mapperPath = servicePath.resolveSibling("QueryableMigrationPreActionMapper.java");
                    if (Files.exists(mapperPath) || Files.isSymbolicLink(mapperPath)) {
                        throw new IllegalArgumentException("Migration exception mapper already exists: " + mapperPath);
                    }
                    preActionMapper = service.getPackage() + ".QueryableMigrationPreActionMapper";
                    changes.put(mapperPath, new Change(mapperPath, null, preActionMapperSource(service.getPackage())));
                    warnings.add("Generated a RestDataPanacheException mapper for legacy pre-action errors; "
                            + "review custom exception mappers supplied by dependencies.");
                }
            }
            if (!resource && service != null && service.getMethods().stream()
                    .anyMatch(method -> method.getName().equals("preUpdate"))) listenerPreUpdate = true;
            V3EntityMigration.Result converted = V3EntityMigration.prepareForApply(entity, false, resource);
            if (!converted.ready()) {
                throw new IllegalArgumentException("Cannot migrate " + entry.getKey() + ": " + converted.blockers());
            }
            String convertedEntity = converted.source();
            if (ownerResource != null) {
                convertedEntity = V3OwnerResourceMigration.groupOwnerCondition(convertedEntity, ownerResource);
            }
            if (service != null && (!preserve || helperFilters != null || ownerResource != null)) {
                var order = service.getMethods().stream()
                        .filter(method -> method.getName().equals("getDefaultOrderBy")
                                && method.getParameters().isEmpty())
                        .findFirst();
                if (order.isPresent()) {
                    Matcher literal = DEFAULT_ORDER.matcher(order.get().getBody());
                    if (literal.matches()) {
                        JavaClassSource migratedEntity = Roaster.parse(JavaClassSource.class, convertedEntity);
                        var annotation = migratedEntity.getAnnotation("QOrderBy");
                        if (annotation == null) {
                            migratedEntity.addImport("io.quarkiverse.queryable.runtime.QOrderBy");
                            annotation = migratedEntity.addAnnotation("QOrderBy");
                        }
                        annotation.setLiteralValue(literal.group(1));
                        convertedEntity = migratedEntity.toString();
                    }
                }
            }
            changes.put(entry.getKey(), new Change(entry.getKey(), sources.get(entry.getKey()), convertedEntity));
            if (service != null) {
                if (V3ServiceMigration.usesResponseHelpers(service) || V3ServiceMigration.hasPreActions(service)) {
                    validateResponseHelpers(sourceRoot, service);
                }
                String convertedService = ownerResource == null
                        ? V3ServiceMigration.prepareNative(service, resource, preActionMapper)
                        : V3OwnerResourceMigration.prepare(service, ownerResource);
                if (!resourceFilters.isEmpty()) {
                    JavaClassSource migratedService = Roaster.parse(JavaClassSource.class, convertedService);
                    V3ResourceFilterMigration.addList(migratedService, V3ServiceMigration.types(service), resourceFilters);
                    convertedService = migratedService.toString();
                } else if (helperFilters != null) {
                    if (changes.containsKey(helperFilters.path())) {
                        throw new IllegalArgumentException("Filter helper used by multiple migrations: " + helperFilters.path());
                    }

                    JavaClassSource migratedService = Roaster.parse(JavaClassSource.class, convertedService);
                    V3HelperFilterMigration.addList(migratedService, V3ServiceMigration.types(service), helperFilters);
                    convertedService = migratedService.toString();
                    changes.put(helperFilters.path(), new Change(helperFilters.path(),
                            helperFilters.before(), helperFilters.after()));
                }
                convertedService = V3StandardIdMigration.removeIfStandard(sourceRoot, entity, convertedService);
                if (V3ServiceMigration.needsUpdateOverride(service)) {
                    warnings.add("Review update ID validation and callbacks for " + entity.getQualifiedName()
                            + ": the preUpdate method may replace the entity.");
                }
                if (V3ServiceMigration.hasAfterPersist(service)) {
                    warnings.add("Review afterPersist timing and failure handling for " + entity.getQualifiedName()
                            + ": the extension executes its create operation before this action.");
                }
                if (ownerResource != null) {
                    warnings.add("Review owner-protected GET and DELETE error responses for " + entity.getQualifiedName()
                            + ": not-found bodies and exception handling differ from the legacy service.");
                    warnings.add("The owner filter condition is parenthesized when combined with other filters for "
                            + entity.getQualifiedName() + "; verify any clients relying on legacy SQL operator precedence.");
                }
                changes.put(servicePath, new Change(servicePath, sources.get(servicePath), convertedService));
                migratedServices.add(servicePath);
            }
        }
        if (!blockers.isEmpty()) {
            throw new IllegalArgumentException("Unsupported services; no files were changed: "
                    + String.join("; ", blockers));
        }
        for (Path service : services.values()) {
            if (!migratedServices.contains(service)) {
                throw new IllegalArgumentException("No migratable entity found for " + service);
            }
        }
        migrateImports(sourceRoot, changes, false);
        Path testRoot = project.getBasedir().toPath().resolve("src/test/java");
        if (Files.isDirectory(testRoot)) {
            migrateImports(testRoot, changes, true);
            warnings.add("Review tests that call legacy service methods or refer to legacy filters or entity-level @QRs; "
                    + "they may require changes before test compilation.");
        }
        changes.put(pomPath, new Change(pomPath, pomSource, pom.source()));
        if (listenerPreUpdate) {
            warnings.add("Listener pre-update actions run after the native PUT lookup and ID handling; "
                    + "missing records, database errors and ID mismatches may bypass legacy validation.");
        }
        warnings.add("Native from/to ranges exclude their endpoints; clients needing inclusive ranges must use efrom/eto.");
        warnings.add("Native resources do not provide the legacy /listSize and /{id}/exist routes; review CRUD statuses and bodies.");
        warnings.add("Review blank values, pagination, listSize and custom queries before deployment.");
        return new Plan(List.copyOf(changes.values()), List.copyOf(warnings));
    }

    private static String preActionMapperSource(String packageName) {
        return """
                package %s;

                @jakarta.ws.rs.ext.Provider
                @jakarta.annotation.Priority(1)
                public class QueryableMigrationPreActionMapper implements jakarta.ws.rs.ext.ExceptionMapper<io.quarkus.rest.data.panache.RestDataPanacheException> {
                    public static class Failure extends RuntimeException {
                        private final jakarta.ws.rs.core.Response response;
                        public Failure(jakarta.ws.rs.core.Response response, Exception cause) {
                            super(cause);
                            this.response = response;
                        }
                    }

                    @Override
                    public jakarta.ws.rs.core.Response toResponse(io.quarkus.rest.data.panache.RestDataPanacheException error) {
                        java.util.Set<Throwable> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                        for (Throwable cause = error; cause != null && visited.add(cause); cause = cause.getCause()) {
                            if (cause instanceof Failure failure) {
                                org.jboss.logging.Logger.getLogger(QueryableMigrationPreActionMapper.class)
                                        .warn("Legacy pre-action failed", failure.getCause());
                                return failure.response;
                            }
                        }
                        return new io.quarkus.hibernate.orm.rest.data.panache.runtime.RestDataPanacheExceptionMapper().toResponse(error);
                    }
                }
                """.formatted(packageName);
    }

    private static void validateResponseHelpers(Path sourceRoot, JavaClassSource service) throws IOException {
        String base = service.resolveType("RsRepositoryServiceV3");
        if (base == null || !base.contains(".")) {
            throw new IllegalArgumentException("Cannot resolve response helper package for " + service.getQualifiedName());
        }
        String helper = base.substring(0, base.lastIndexOf('.')) + ".RsResponseService";
        Path path = sourceRoot.resolve(helper.replace('.', '/') + ".java");
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("Response helper not found: " + path);
        }
        JavaType<?> parsed = Roaster.parse(Files.readString(path, StandardCharsets.UTF_8));
        if (parsed.hasSyntaxErrors() || !(parsed instanceof JavaClassSource type)
                || Map.of("jsonMessageResponse", 2, "jsonErrorMessageResponse", 1).entrySet().stream()
                .anyMatch(expected -> type.getMethods().stream().noneMatch(method ->
                        method.getName().equals(expected.getKey()) && method.isPublic() && method.isStatic()
                                && method.getParameters().size() == expected.getValue()))) {
            throw new IllegalArgumentException("Unsupported response helpers in " + path);
        }
    }

    private static void migrateImports(Path root, Map<Path, Change> changes, boolean tests) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".java"))
                    .filter(Files::isRegularFile).sorted().toList()) {
                Change existing = changes.get(path);
                String before = existing == null ? Files.readString(path, StandardCharsets.UTF_8) : existing.before();
                String after = existing == null ? before : existing.after();
                after = after.replace("org.jboss.resteasy.annotations.providers.multipart.MultipartForm",
                                "org.jboss.resteasy.reactive.MultipartForm")
                        .replace("org.jboss.resteasy.annotations.providers.multipart.PartType",
                                "org.jboss.resteasy.reactive.PartType");
                if (tests) {
                    for (String annotation : List.of("Q", "QLike", "QList", "QOrderBy", "QRs", "QLogicalDelete")) {
                        after = after.replace(LEGACY + annotation + ";",
                                "io.quarkiverse.queryable.runtime." + annotation + ";");
                    }
                }
                if (!after.equals(before)) changes.put(path, new Change(path, before, after));
            }
        }
    }

    private static boolean needsLegacyList(JavaClassSource entity, JavaClassSource service) {
        var findings = V3FilterAnalysis.inspect(entity);
        Set<String> matching = new HashSet<>();
        for (var finding : findings) {
            if (!finding.matching()) return true;
            matching.add(finding.filter());
        }
        for (var annotation : entity.getAnnotations()) {
            if ((annotation.getName().equals("Filter") || annotation.getName().equals("FilterDef"))
                    && !matching.contains(annotation.getStringValue("name"))) return true;
            if (annotation.getName().equals("Filters") || annotation.getName().equals("FilterDefs")) return true;
        }
        for (var method : service.getMethods()) {
            if (method.getName().equals("postList") || method.getName().equals("replaceOrderByField")) return true;
            if (method.getName().equals("getDefaultOrderBy")
                    && (method.getBody() == null || !DEFAULT_ORDER.matcher(method.getBody()).matches())) return true;
            if (method.getAnnotation("GET") != null && method.getAnnotation("Path") == null) return true;
            if (!method.getName().equals("getSearch") || method.getBody() == null) continue;
            String body = method.getBody();
            Matcher helpers = SEARCH_CALL.matcher(body);
            while (helpers.find()) {
                String call = helpers.group(1);
                if (!SEARCH_HELPERS.contains(call) && !call.equals(entity.getName() + ".find")
                        && !call.equals(entity.getName() + ".findAll")) return true;
            }
            Matcher calls = FILTER_CALL.matcher(body);
            Matcher named = NAMED_FILTER.matcher(body);
            int count = 0;
            while (calls.find()) count++;
            int names = 0;
            while (named.find()) {
                names++;
                if (!matching.contains(named.group(1))) return true;
            }
            if (count != names || !body.matches("(?s).*\\breturn\\s+search\\s*;\\s*")) return true;
        }
        return false;
    }

    private static void write(Path path, String contents) throws IOException {
        Path temporary = Files.createTempFile(path.getParent(), ".queryable-migrate-", ".tmp");
        try {
            Files.writeString(temporary, contents, StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(path));
            } catch (UnsupportedOperationException ignored) {
                // The filesystem does not support POSIX permissions.
            }
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
