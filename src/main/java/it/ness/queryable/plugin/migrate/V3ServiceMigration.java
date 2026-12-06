package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.jboss.forge.roaster.model.source.MethodSource;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class V3ServiceMigration {
    private static final Pattern SUPER = Pattern.compile("(?:[\\w.]+\\.)?RsRepositoryServiceV3\\s*<\\s*([\\w.]+)\\s*,\\s*([\\w.]+)\\s*>");

    record Types(String entity, String id) {
    }

    static Types types(JavaClassSource service) {
        String superType = service.getSuperType();
        Matcher matcher = SUPER.matcher(superType == null ? "" : superType);
        return matcher.matches() ? new Types(matcher.group(1), matcher.group(2)) : null;
    }

    static boolean canUseListener(JavaClassSource service, boolean legacyList) {
        return canUseNativeService(service, legacyList) && !hasCustomRoutes(service)
                && !needsUpdateOverride(service) && !hasAfterPersist(service)
                && service.getImports().stream().noneMatch(imported ->
                        (imported.getQualifiedName().endsWith(".PrePersist")
                                && !imported.getQualifiedName().equals("io.quarkiverse.queryable.runtime.PrePersist"))
                        || (imported.getQualifiedName().endsWith(".PreUpdate")
                                && !imported.getQualifiedName().equals("io.quarkiverse.queryable.runtime.PreUpdate")))
                && service.getMethods().stream().noneMatch(method ->
                        method.getAnnotation("PrePersist") != null || method.getAnnotation("PreUpdate") != null);
    }

    static boolean hasPreActions(JavaClassSource service) {
        return service.getMethods().stream().anyMatch(method ->
                method.getName().equals("prePersist") || method.getName().equals("preUpdate"));
    }

    static boolean hasCustomRoutes(JavaClassSource service) {
        return service.getMethods().stream().anyMatch(method -> method.getAnnotation("GET") != null
                || method.getAnnotation("POST") != null || method.getAnnotation("PUT") != null
                || method.getAnnotation("DELETE") != null || method.getAnnotation("PATCH") != null);
    }

    static boolean needsUpdateOverride(JavaClassSource service) {
        return service.getMethods().stream().anyMatch(method -> method.getName().equals("preUpdate")
                && method.getParameters().size() == 1 && !V3LifecycleMigration.returnsOriginalParameter(method));
    }

    static boolean hasAfterPersist(JavaClassSource service) {
        return service.getMethods().stream().anyMatch(method -> method.getName().equals("afterPersist"));
    }

    static boolean canUseNativeService(JavaClassSource service, boolean legacyList) {
        if (legacyList || types(service) == null) return false;
        if (service.getMethods().stream().filter(method -> method.getName().equals("prePersist")).count() > 1
                || service.getMethods().stream().filter(method -> method.getName().equals("preUpdate")).count() > 1) return false;
        String entity = service.resolveType(types(service).entity());
        for (MethodSource<JavaClassSource> method : service.getMethods()) {
            if (List.of("postPersist", "postUpdate", "postFetch", "postList",
                    "preDelete", "postDelete", "persist", "update", "delete", "fetch", "find").contains(method.getName())
                    && !isDirectLegacyCrudRoute(method)) {
                return false;
            }
            if (method.getName().equals("afterPersist")
                    && (method.getParameters().size() != 1 || !method.getThrownExceptions().isEmpty())) return false;
            if (method.getName().equals("prePersist") && (method.getParameters().size() != 1
                    || !method.isReturnTypeVoid() || method.isStatic() || method.getBody() == null
                    || !method.getParameters().get(0).getType().getQualifiedName().equals(entity))) {
                return false;
            }
            if (method.getName().equals("preUpdate") && (method.getParameters().size() != 1
                    || method.isReturnTypeVoid() || method.isStatic() || method.getBody() == null
                    || !method.getParameters().get(0).getType().getQualifiedName().equals(entity)
                    || !method.getReturnType().getQualifiedName().equals(entity))) {
                return false;
            }
            if (method.isConstructor() || List.of("getSearch", "getDefaultOrderBy").contains(method.getName())) continue;
            String body = method.getBody();
            if (body != null && Pattern.compile("\\b(super\\s*\\.|getCurrentUser\\s*\\("
                    + "|entityManager\\b|logger\\b)").matcher(withoutCurrentUser(body)).find()) {
                return false;
            }
        }
        if (hasPreActions(service) && service.getMethods().stream().anyMatch(method ->
                method.getName().equals("create") || isDirectLegacyCrudRoute(method)
                        && (method.getName().equals("persist") || method.getName().equals("update")))) {
            return false;
        }
        return true;
    }

    private static boolean isDirectCrudRoute(MethodSource<JavaClassSource> method) {
        var path = method.getAnnotation("Path");
        String value = path == null ? "" : path.getStringValue();
        if (value == null) return false;
        boolean item = value.matches("/?\\{[\\w$]+(?::\\[\\^/\\]\\+)?\\}/?");
        return (method.getAnnotation("POST") != null && value.isEmpty())
                || (item && (method.getAnnotation("PUT") != null || method.getAnnotation("DELETE") != null
                || method.getAnnotation("GET") != null));
    }

    private static boolean isDirectLegacyCrudRoute(MethodSource<JavaClassSource> method) {
        if (!isDirectCrudRoute(method)) return false;
        return switch (method.getName()) {
            case "persist" -> method.getAnnotation("POST") != null;
            case "update" -> method.getAnnotation("PUT") != null;
            case "delete" -> method.getAnnotation("DELETE") != null;
            case "fetch" -> method.getAnnotation("GET") != null;
            default -> false;
        };
    }

    private static String withoutCurrentUser(String body) {
        if (body.contains("\"") || body.contains("'") || body.contains("//") || body.contains("/*")) {
            return body;
        }
        return body.replaceAll("\\bsuper\\s*\\.\\s*getCurrentUser\\s*\\(\\s*\\)", "securityIdentity");
    }

    static boolean usesResponseHelpers(JavaClassSource service) {
        return service.getMethods().stream().anyMatch(method -> method.getBody() != null
                && Pattern.compile("\\bjson(?:Error)?MessageResponse\\s*\\(").matcher(method.getBody()).find());
    }

    static String prepareNative(JavaClassSource original, boolean resource) {
        return prepareNative(original, resource, null);
    }

    static String prepareNative(JavaClassSource original, boolean resource, String preActionMapper) {
        Types types = types(original);
        if (!canUseNativeService(original, false)) {
            throw new IllegalArgumentException("Service needs explicit custom migration: " + original.getQualifiedName());
        }
        JavaClassSource listener = Roaster.parse(JavaClassSource.class, original.toUnformattedString());
        listener.setSuperType((String) null);
        listener.removeImport("it.ness.queryable.api.service.RsRepositoryServiceV3");
        listener.getImports().stream()
                .filter(imported -> imported.getQualifiedName().endsWith(".RsRepositoryServiceV3"))
                .map(imported -> imported.getQualifiedName()).toList().forEach(listener::removeImport);
        var path = listener.getAnnotation("Path");
        if (resource && (path == null || path.getLiteralValue() == null)) {
            throw new IllegalArgumentException("Missing service @Path: " + original.getQualifiedName());
        }
        String route = path == null ? null : path.getLiteralValue();
        if (path != null) listener.removeAnnotation(path);
        if (resource) {
            listener.addImport("io.quarkiverse.queryable.runtime.QueryableResource");
            listener.addImport("io.quarkiverse.queryable.runtime.QRs");
            listener.addInterface("QueryableResource<" + types.entity() + ", " + types.id() + ">");
            listener.addAnnotation("QRs").setLiteralValue(route);
        } else {
            listener.addImport("io.quarkiverse.queryable.runtime.QueryableRsListener");
            listener.addInterface("QueryableRsListener<" + types.entity() + ">");
        }
        boolean usesUsername = false;
        boolean usesCurrentUser = false;
        boolean usesEntityManager = false;
        for (MethodSource<JavaClassSource> method : List.copyOf(listener.getMethods())) {
            if (method.isConstructor() || List.of("getSearch", "getDefaultOrderBy").contains(method.getName())) {
                listener.removeMethod(method);
                continue;
            }
            if (method.getAnnotation("Override") != null) method.removeAnnotation(method.getAnnotation("Override"));
            if (isDirectCrudRoute(method) && method.getAnnotation("Path") != null) {
                var methodPath = method.getAnnotation("Path");
                String value = methodPath.getStringValue();
                if (value != null && value.contains(":[^/]+")) {
                    methodPath.setStringValue(value.replace(":[^/]+", ""));
                }
            }
            if (method.getBody() != null && !withoutCurrentUser(method.getBody()).equals(method.getBody())) {
                usesCurrentUser = true;
                method.setBody(withoutCurrentUser(method.getBody()));
            }
            if (method.getBody() != null
                    && Pattern.compile("\\bgetCurrentUsername\\s*\\(").matcher(method.getBody()).find()) usesUsername = true;
            if (method.getBody() != null
                    && Pattern.compile("\\bgetEntityManager\\s*\\(").matcher(method.getBody()).find()) usesEntityManager = true;
        }
        if (usesUsername || usesCurrentUser) {
            if (listener.getField("securityIdentity") == null) {
                listener.addImport("jakarta.inject.Inject");
                listener.addImport("io.quarkus.security.identity.SecurityIdentity");
                listener.addField("@Inject SecurityIdentity securityIdentity;");
            } else if (!listener.getField("securityIdentity").getType().getQualifiedName()
                    .equals("io.quarkus.security.identity.SecurityIdentity")) {
                throw new IllegalArgumentException("Conflicting securityIdentity field in " + listener.getQualifiedName());
            }
            if (usesUsername && listener.getMethod("getCurrentUsername") == null) {
                listener.addMethod("protected String getCurrentUsername() { return securityIdentity != null "
                        + "&& securityIdentity.getPrincipal() != null ? securityIdentity.getPrincipal().getName() : \"system\"; }");
            }
            if (usesResponseHelpers(original)) {
                String base = original.resolveType("RsRepositoryServiceV3");
                if (base == null || !base.contains(".")) {
                    throw new IllegalArgumentException("Cannot resolve response helper package for " + original.getQualifiedName());
                }
                String helper = base.substring(0, base.lastIndexOf('.')) + ".RsResponseService";
                listener.addImport(helper + ".jsonMessageResponse").setStatic(true);
                listener.addImport(helper + ".jsonErrorMessageResponse").setStatic(true);
            }
        }
        if (usesEntityManager) {
            if (listener.getField("entityManager") != null || listener.getMethod("getEntityManager") != null) {
                throw new IllegalArgumentException("Conflicting entity manager helper in " + listener.getQualifiedName());
            }
            listener.addImport("jakarta.inject.Inject");
            listener.addImport("jakarta.persistence.EntityManager");
            listener.addField("@Inject EntityManager entityManager;");
            listener.addMethod("protected EntityManager getEntityManager() { return entityManager; }");
        }
        boolean prePersist = original.getMethods().stream().anyMatch(method -> method.getName().equals("prePersist"));
        boolean preUpdate = original.getMethods().stream().anyMatch(method -> method.getName().equals("preUpdate"));
        String base = original.resolveType("RsRepositoryServiceV3");
        String responseHelper = base != null && base.contains(".")
                ? base.substring(0, base.lastIndexOf('.')) + ".RsResponseService" : null;
        if ((prePersist || preUpdate) && (responseHelper == null || !resource && preActionMapper == null)) {
            throw new IllegalArgumentException("Pre-actions require response handling: " + original.getQualifiedName());
        }
        if (!resource && (prePersist || preUpdate)) {
            if (needsUpdateOverride(original)) {
                throw new IllegalArgumentException("Entity replacement requires a custom resource: " + original.getQualifiedName());
            }
            if (listener.getMethods().stream().anyMatch(method ->
                    List.of("queryablePrePersist", "queryablePreUpdate").contains(method.getName()))) {
                throw new IllegalArgumentException("Conflicting lifecycle wrapper in " + original.getQualifiedName());
            }
            if (prePersist) {
                listener.addImport("io.quarkiverse.queryable.runtime.PrePersist");
                listener.addMethod("@PrePersist void queryablePrePersist(" + types.entity() + " entity) { "
                        + "try { prePersist(entity); } catch (Exception error) { throw new " + preActionMapper
                        + ".Failure(" + responseHelper
                        + ".jsonMessageResponse(jakarta.ws.rs.core.Response.Status.BAD_REQUEST, error), error); } }");
            }
            if (preUpdate) {
                listener.addImport("io.quarkiverse.queryable.runtime.PreUpdate");
                listener.addMethod("@PreUpdate void queryablePreUpdate(" + types.entity() + " entity) { "
                        + "try { preUpdate(entity); } catch (Exception error) { throw new " + preActionMapper
                        + ".Failure(" + responseHelper
                        + ".jsonMessageResponse(jakarta.ws.rs.core.Response.Status.BAD_REQUEST, error), error); } }");
            }
            return listener.toString();
        }
        if (needsUpdateOverride(original)) {
            if (!resource || listener.getField("queryableEngine") != null) {
                throw new IllegalArgumentException("Custom update requires a resource and an available queryableEngine field: "
                        + original.getQualifiedName());
            }
            listener.addImport("jakarta.inject.Inject");
            listener.addImport("jakarta.transaction.Transactional");
            listener.addImport("jakarta.ws.rs.core.Response");
            listener.addImport("io.quarkiverse.queryable.runtime.QueryableEngine");
            listener.addImport("io.quarkiverse.queryable.runtime.QueryableContext");
            listener.addField("@Inject QueryableEngine queryableEngine;");
            listener.addMethod("@Override @Transactional public Response update(" + types.id() + " id, "
                    + types.entity() + " entity, QueryableContext<" + types.entity() + ", " + types.id()
                    + "> context) { " + types.entity() + " updated; try { updated = preUpdate(entity); } "
                    + "catch (Exception error) { return " + responseHelper
                    + ".jsonMessageResponse(Response.Status.BAD_REQUEST, error); } "
                    + "return Response.ok(queryableEngine.updateEntity(" + types.entity()
                    + ".class, id, updated)).build(); }");
        } else if (preUpdate) {
            listener.addImport("jakarta.transaction.Transactional");
            listener.addImport("jakarta.ws.rs.core.Response");
            listener.addImport("io.quarkiverse.queryable.runtime.QueryableContext");
            listener.addMethod("@Override @Transactional public Response update(" + types.id() + " id, "
                    + types.entity() + " entity, QueryableContext<" + types.entity() + ", " + types.id()
                    + "> context) { try { preUpdate(entity); } catch (Exception error) { return " + responseHelper
                    + ".jsonMessageResponse(Response.Status.BAD_REQUEST, error); } return context.proceed(); }");
        }
        if (prePersist || hasAfterPersist(original)) {
            if (!resource) throw new IllegalArgumentException("Pre/post actions require a custom resource");
            listener.addImport("jakarta.transaction.Transactional");
            listener.addImport("jakarta.ws.rs.core.Response");
            listener.addImport("io.quarkiverse.queryable.runtime.QueryableContext");
            listener.addMethod("@Override @Transactional public Response create(" + types.entity()
                    + " entity, QueryableContext<" + types.entity() + ", " + types.id() + "> context) { "
                    + (prePersist ? "try { prePersist(entity); } catch (Exception error) { return " + responseHelper
                            + ".jsonMessageResponse(Response.Status.BAD_REQUEST, error); } " : "")
                    + (hasAfterPersist(original) ? "Response response = context.proceed(); "
                            + "if (response.getStatusInfo().getFamily() == Response.Status.Family.SUCCESSFUL) afterPersist(entity); "
                            + "return response;" : "return context.proceed();") + " }");
        }
        return listener.toString();
    }

}
