package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

final class V3OwnerResourceMigration {
    record Result(JavaClassSource service, String ownerFilter, String idsFilter) {}

    static Result inspect(Path root, JavaClassSource entity, JavaClassSource service) throws IOException {
        var types = V3ServiceMigration.types(service);
        if (types == null || !types.id().equals("String")
                || !entity.getQualifiedName().equals(service.resolveType(types.entity()))
                || entity.getSuperType() == null
                || !List.of("io.quarkus.hibernate.orm.panache.PanacheEntityBase",
                        "io.quarkus.hibernate.orm.panache.PanacheEntity").contains(entity.getSuperType())
                || service.getField("legacyQueryUriInfo") != null || service.getMethod("asList", "String") != null
                || service.getField("securityIdentity") == null
                || !service.getField("securityIdentity").getType().getQualifiedName()
                        .equals("io.quarkus.security.identity.SecurityIdentity")
                || service.getField("securityIdentity").getAnnotation("jakarta.inject.Inject") == null
                || entity.getAnnotations().stream().anyMatch(a -> List.of("Filters", "FilterDefs", "QFilter", "QFilters")
                        .contains(a.getName()))
                || V3FilterAnalysis.inspect(entity).stream().anyMatch(f -> !f.matching())) return null;

        var methods = service.getMethods();
        if (methods.stream().anyMatch(m -> !m.isConstructor() && !List.of("find", "execute", "getSearch",
                "getId", "getDefaultOrderBy").contains(m.getName()))) return null;
        var find = service.getMethod("find", "String");
        var execute = service.getMethod("execute", "String");
        var order = service.getMethod("getDefaultOrderBy");
        if (find == null || execute == null || order == null || order.getBody() == null
                || !order.getBody().matches("\\s*return\\s+\"(?:\\\\.|[^\"\\\\])*\"\\s*;\\s*")
                || find.getBody() == null || find.isStatic()
                || !entity.getQualifiedName().equals(find.getReturnType().getQualifiedName())
                || execute.getAnnotation("GET") == null || execute.getAnnotation("Path") == null
                || !"/execute".equals(execute.getAnnotation("Path").getStringValue())
                || execute.getBody() == null || !execute.getBody().contains("asList(\"obj.uuids\")")
                || Pattern.compile("\\b(?:super\\s*\\.|getCurrentUser\\s*\\(|get\\s*\\(|nn\\s*\\(|sort\\s*\\()")
                        .matcher(execute.getBody()).find()) return null;
        String argument = find.getParameters().get(0).getName();
        var ownerCall = Pattern.compile("\\s*return\\s+([A-Za-z_$][\\w$]*)\\.find\\s*\\(\\s*"
                + Pattern.quote(argument) + "\\s*,\\s*securityIdentity\\.getPrincipal\\(\\)\\.getName\\(\\)\\s*\\)\\s*;\\s*")
                .matcher(find.getBody());
        if (!ownerCall.matches()) return null;

        String idsFilter = entity.getName() + ".obj.ids";
        String idsStatement = "if (nn(\"obj.ids\")) { search.filter(\"" + idsFilter
                + "\", Map.of(\"ids\", asList(\"obj.ids\").stream().map(identifier -> identifier.trim()).toList())); }";
        String tail = V3GeneratedFilterSearch.helperReturn(entity, service, List.of(idsStatement));
        if (tail == null || !tail.matches("\\s*return\\s+" + Pattern.quote(ownerCall.group(1))
                + "\\.apply\\(search,\\s*securityIdentity\\.getPrincipal\\(\\)\\.getName\\(\\)\\);\\s*")) return null;

        String helperName = service.resolveType(ownerCall.group(1));
        var helper = V3ResourceFilterMigration.readClass(root, helperName);
        if (helper == null || !"java.util.Map".equals(helper.resolveType("Map"))) return null;
        var apply = helper.getMethods().stream().filter(m -> m.getName().equals("apply")).toList();
        if (apply.size() != 1 || !apply.get(0).isStatic() || apply.get(0).getParameters().size() != 2
                || apply.get(0).getBody() == null) return null;
        var query = apply.get(0).getParameters().get(0);
        var username = apply.get(0).getParameters().get(1);
        if (!query.getType().getQualifiedName().equals("io.quarkus.hibernate.orm.panache.PanacheQuery")
                || !username.getType().getQualifiedName().equals("java.lang.String")) return null;
        var owner = Pattern.compile("\\s*return\\s+" + Pattern.quote(query.getName())
                + "\\.filter\\(\"([A-Za-z0-9_.-]+)\",\\s*Map\\.of\\(\"owner\",\\s*"
                + Pattern.quote(username.getName()) + "\\)\\);\\s*").matcher(apply.get(0).getBody());
        if (!owner.matches() || V3FilterAnalysis.inspect(entity).stream().anyMatch(f -> f.filter().equals(owner.group(1)))
                || !V3ResourceFilterMigration.hasStringFilter(entity, owner.group(1),
                        List.of(new V3ResourceFilterMigration.Argument("owner", "owner")))
                || !V3ResourceFilterMigration.hasStringFilter(entity, idsFilter,
                        List.of(new V3ResourceFilterMigration.Argument("ids", "obj.ids")))) return null;
        var mappings = entity.getAnnotations().stream().filter(a ->
                a.getQualifiedName().equals("org.hibernate.annotations.Filter")
                        && owner.group(1).equals(a.getStringValue("name"))).toList();
        if (mappings.size() != 1 || mappings.get(0).getStringValue("condition") == null) return null;

        var base = V3ResourceFilterMigration.readClass(root, service.resolveType("RsRepositoryServiceV3"));
        var parent = V3ResourceFilterMigration.helperParent(root, service);
        if (base == null || parent == null || !V3ResourceFilterMigration.hasExpectedHelpers(root, service)
                || base.getMethods().stream().anyMatch(m -> m.getName().equals("asList"))
                || !empty(base, "preDelete") || !empty(base, "postDelete") || !empty(base, "postFetch")
                || base.getMethods().stream().filter(m -> m.getName().equals("toDelete")).count() != 1
                || base.getMethods().stream().filter(m -> m.getName().equals("toDelete")).findFirst()
                        .map(m -> m.getParameters().size() != 1 || m.getBody() == null
                                || !m.getBody().replaceAll("\\s+", "").equals(m.getParameters().get(0).getName() + ".delete();"))
                        .orElse(true)) return null;
        var asList = parent.getMethod("asList", "String");
        if (asList == null || asList.getBody() == null || !"java.util.stream.Stream".equals(parent.resolveType("Stream"))
                || !"java.util.stream.Collectors".equals(parent.resolveType("Collectors"))
                || !asList.getBody().replaceAll("\\s+", "").equals("Stringvalue=get(" + asList.getParameters().get(0).getName()
                        + ");returnStream.of(value.split(\",\",-1)).collect(Collectors.toList());")) return null;
        JavaClassSource copy = Roaster.parse(JavaClassSource.class, service.toUnformattedString());
        copy.removeMethod(copy.getMethod("find", "String"));
        if (!V3ServiceMigration.canUseNativeService(copy, false)) return null;
        return new Result(copy, owner.group(1), idsFilter);
    }

    private static boolean empty(JavaClassSource type, String name) {
        var methods = type.getMethods().stream().filter(m -> m.getName().equals(name)).toList();
        return methods.size() == 1 && methods.get(0).getBody() != null && methods.get(0).getBody().isBlank();
    }

    static String prepare(JavaClassSource original, Result result) {
        var types = V3ServiceMigration.types(original);
        var resource = Roaster.parse(JavaClassSource.class, V3ServiceMigration.prepareNative(result.service(), true));
        var find = resource.addMethod(original.getMethod("find", "String"));
        if (find.getAnnotation("Override") != null) find.removeAnnotation(find.getAnnotation("Override"));
        resource.addImport("jakarta.ws.rs.core.Context");
        resource.addImport("jakarta.ws.rs.core.UriInfo");
        resource.addImport("jakarta.ws.rs.core.Response");
        resource.addImport("jakarta.transaction.Transactional");
        resource.addImport("io.quarkiverse.queryable.runtime.QueryableContext");
        resource.addField("@Context UriInfo legacyQueryUriInfo;");
        resource.addMethod("private java.util.List<String> asList(String key) { return java.util.Arrays.asList("
                + "legacyQueryUriInfo.getQueryParameters().getFirst(key).split(\",\", -1)); }");
        resource.addMethod("@Override public Response list(QueryableContext<" + types.entity() + ", String> context) { "
                + "context.filter(\"" + result.ownerFilter() + "\", java.util.Map.of(\"owner\", securityIdentity.getPrincipal().getName())); "
                + "String ids = context.getUriInfo().getQueryParameters().getFirst(\"obj.ids\"); "
                + "if (ids != null && !ids.trim().isEmpty()) context.filter(\"" + result.idsFilter()
                + "\", java.util.Map.of(\"ids\", java.util.Arrays.stream(ids.split(\",\", -1)).map(String::trim).toList())); "
                + "return context.proceed(); }");
        resource.addMethod("@Override @Transactional public Response get(String id, QueryableContext<" + types.entity()
                + ", String> context) { " + types.entity() + " entity = find(id); "
                + "return entity == null ? Response.status(404).build() : Response.ok(entity).build(); }");
        resource.addMethod("@Override @Transactional public Response delete(String id, QueryableContext<" + types.entity()
                + ", String> context) { " + types.entity() + " entity = find(id); "
                + "if (entity == null) return Response.status(404).build(); entity.delete(); return Response.noContent().build(); }");
        return resource.toString();
    }

    static String groupOwnerCondition(String entity, Result result) {
        var migrated = Roaster.parse(JavaClassSource.class, entity);
        var filter = migrated.getAnnotations().stream().filter(a ->
                a.getQualifiedName().equals("org.hibernate.annotations.Filter")
                        && result.ownerFilter().equals(a.getStringValue("name"))).findFirst().orElseThrow();
        filter.setStringValue("condition", "(" + filter.getStringValue("condition") + ")");
        return migrated.toString();
    }
}
