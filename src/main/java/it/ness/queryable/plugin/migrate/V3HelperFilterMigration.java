package it.ness.queryable.plugin.migrate;

import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePathScanner;
import org.jboss.forge.roaster.Roaster;
import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.jboss.forge.roaster.model.source.MethodSource;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class V3HelperFilterMigration {
    private static final String QUERY = "io.quarkus.hibernate.orm.panache.PanacheQuery";
    private static final Pattern HELPER = Pattern.compile(
            "\\s*return\\s+([A-Za-z_$][\\w$]*)\\.([A-Za-z_$][\\w$]*)\\s*\\(\\s*search\\s*,\\s*"
                    + "this\\s*::\\s*nn\\s*,\\s*this\\s*::\\s*get\\s*,\\s*"
                    + "this\\s*::\\s*_integer\\s*,\\s*this\\s*::\\s*_long\\s*\\)\\s*;\\s*");

    record Result(Path path, String before, String after, String invocation) {}

    static Result inspect(Path sourceRoot, JavaClassSource entity, JavaClassSource service) throws IOException {
        String superType = entity.getSuperType();
        if (superType != null && !List.of("java.lang.Object",
                "io.quarkus.hibernate.orm.panache.PanacheEntity",
                "io.quarkus.hibernate.orm.panache.PanacheEntityBase").contains(superType)) return null;
        if (V3FilterAnalysis.inspect(entity).stream().anyMatch(finding -> !finding.matching())
                || entity.getAnnotations().stream().anyMatch(annotation ->
                List.of("Filters", "FilterDefs", "QFilter", "QFilters").contains(annotation.getName())
                        || annotation.getQualifiedName().startsWith("io.quarkiverse.queryable.runtime.QFilter."))) return null;
        if (service.getField("ui") != null || service.getMethods().stream().anyMatch(method ->
                List.of("list", "postList", "replaceOrderByField",
                        "get", "nn", "_integer", "_long").contains(method.getName())
                        || (method.getAnnotation("GET") != null && method.getAnnotation("Path") == null))) return null;
        if (service.getMethods().stream().anyMatch(method -> method.getName().equals("getDefaultOrderBy")
                && (method.getParameters().size() != 0 || method.getBody() == null
                || !method.getBody().matches("\\s*return\\s+\"(?:\\\\.|[^\"\\\\])*\"\\s*;\\s*")))) return null;
        String inherited = "get|nn|_integer|_long|_boolean|_double|_float|_bigdecimal|_biginteger"
                + "|asList|asLongList|asIntegerList|asBigIntegerList|asBigDecimalList"
                + "|likeParamToLowerCase|sort|getSearch|getDefaultOrderBy";
        Pattern inheritedCalls = Pattern.compile("(?<![\\w$.])(?:this\\s*\\.\\s*)?(?:" + inherited + ")\\s*\\("
                + "|\\bthis\\s*::\\s*(?:" + inherited + ")\\b");
        if (service.getMethods().stream().anyMatch(method -> !method.isConstructor()
                && !List.of("getSearch", "getDefaultOrderBy").contains(method.getName()) && method.getBody() != null
                && inheritedCalls.matcher(method.getBody()).find())) return null;
        var searches = service.getMethods().stream().filter(method -> method.getName().equals("getSearch")).toList();
        if (searches.size() != 1 || searches.get(0).getParameters().size() != 1 || searches.get(0).getBody() == null) return null;
        String body = searches.get(0).getBody();
        Matcher declaration = Pattern.compile("\\s*PanacheQuery\\s*<\\s*" + Pattern.quote(entity.getName())
                + "\\s*>\\s+search\\s*=\\s*" + Pattern.quote(entity.getName())
                + "\\s*\\.\\s*findAll\\s*\\(\\s*\\)\\s*;").matcher(body);
        String returnStatement = declaration.lookingAt() && V3FilterAnalysis.inspect(entity).isEmpty()
                ? body.substring(declaration.end()) : V3GeneratedFilterSearch.helperReturn(entity, service);
        if (returnStatement == null) return null;
        Matcher call = HELPER.matcher(returnStatement);
        if (!call.matches() || !V3ResourceFilterMigration.hasExpectedHelpers(sourceRoot, service, true)) return null;
        String helperName = service.resolveType(call.group(1));
        if (helperName == null || !helperName.contains(".")) return null;
        Path path = sourceRoot.resolve(helperName.replace('.', '/') + ".java");
        if (!Files.isRegularFile(path)) return null;
        String original = Files.readString(path, StandardCharsets.UTF_8);
        var parsed = Roaster.parse(original);
        if (parsed.hasSyntaxErrors() || !(parsed instanceof JavaClassSource helper)) return null;

        List<MethodSource<JavaClassSource>> queryMethods = new ArrayList<>();
        for (var method : helper.getMethods()) {
            if (method.getParameters().isEmpty()) continue;
            var type = method.getParameters().get(0).getType();
            if (!QUERY.equals(type.getQualifiedName())) continue;
            if (!method.isStatic() || type.getTypeArguments().size() != 1
                    || !entity.getQualifiedName().equals(type.getTypeArguments().get(0).getQualifiedName())
                    || method.getBody() == null) return null;
            queryMethods.add(method);
        }
        if (queryMethods.stream().noneMatch(method -> method.getName().equals(call.group(2))
                && method.getParameters().size() == 5)) return null;
        Set<String> names = queryMethods.stream().map(MethodSource::getName).collect(Collectors.toSet());
        if (names.size() != queryMethods.size()
                || helper.getMethods().stream().anyMatch(method -> names.contains(method.getName())
                && !queryMethods.contains(method))) return null;
        for (var method : queryMethods) {
            if (!safeQueryUsage(method, names)) return null;
        }
        if (!V3HelperFilterNames.safe(original, entity, names)) return null;
        JavaClassSource converted = Roaster.parse(JavaClassSource.class, original);
        var types = V3ServiceMigration.types(service);
        for (var method : queryMethods) {
            var copy = converted.addMethod(method);
            String first = method.getParameters().get(0).getName();
            String id = service.resolveType(types.id());
            if (id == null) return null;
            String parameters = "io.quarkiverse.queryable.runtime.QueryableContext<" + entity.getQualifiedName()
                    + ", " + id + "> " + first;
            for (int i = 1; i < method.getParameters().size(); i++) {
                parameters += ", " + method.getParameters().get(i);
            }

            copy.setParameters(parameters);
            if (QUERY.equals(method.getReturnType().getQualifiedName())) {
                copy.setReturnTypeVoid();
                copy.setBody(method.getBody().replaceFirst("\\breturn\\s+" + Pattern.quote(first) + "\\s*;\\s*$", "return;"));
            }
        }
        return new Result(path, original, converted.toString(), call.group(1) + "." + call.group(2));
    }

    private static boolean safeQueryUsage(MethodSource<JavaClassSource> method, Set<String> methodNames) throws IOException {
        String parameter = method.getParameters().get(0).getName();
        String name = Pattern.quote(parameter);
        String body = method.getBody();
        if (QUERY.equals(method.getReturnType().getQualifiedName())) {
            if (!body.matches("(?s).*\\breturn\\s+" + name + "\\s*;\\s*")) return false;
        } else if (!method.isReturnTypeVoid()) {
            return false;
        }
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalArgumentException("A JDK compiler is required to analyze filter helpers");
        JavaFileObject file = new SimpleJavaFileObject(URI.create("string:///FilterCheck.java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return "class FilterCheck { void check() { " + method.getBody() + " } }";
            }
        };
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        boolean[] valid = {true};
        int[] returns = {0};
        try (var manager = compiler.getStandardFileManager(diagnostics, null, null)) {
            var task = (JavacTask) compiler.getTask(null, manager, diagnostics, List.of("-proc:none"), null, List.of(file));
            for (var unit : task.parse()) {
                new TreePathScanner<Void, Void>() {
                    @Override public Void visitIdentifier(IdentifierTree tree, Void unused) {
                        if (!tree.getName().contentEquals(parameter)) return super.visitIdentifier(tree, unused);
                        var parent = getCurrentPath().getParentPath();
                        if (parent.getLeaf() instanceof ReturnTree) {
                            returns[0]++;
                            return super.visitIdentifier(tree, unused);
                        }
                        if (parent.getLeaf() instanceof MemberSelectTree select
                                && select.getIdentifier().contentEquals("filter")
                                && parent.getParentPath().getLeaf() instanceof MethodInvocationTree invocation
                                && invocation.getMethodSelect() == select && invocation.getArguments().size() == 2
                                && parent.getParentPath().getParentPath().getLeaf() instanceof ExpressionStatementTree) {
                            return super.visitIdentifier(tree, unused);
                        }
                        if (parent.getLeaf() instanceof MethodInvocationTree invocation
                                && !invocation.getArguments().isEmpty() && invocation.getArguments().get(0) == tree
                                && invocation.getMethodSelect() instanceof IdentifierTree target
                                && methodNames.contains(target.getName().toString())
                                && parent.getParentPath().getLeaf() instanceof ExpressionStatementTree) {
                            return super.visitIdentifier(tree, unused);
                        }
                        valid[0] = false;
                        return super.visitIdentifier(tree, unused);
                    }
                }.scan(unit, null);
            }
        }
        return valid[0] && returns[0] == (method.isReturnTypeVoid() ? 0 : 1)
                && diagnostics.getDiagnostics().stream().noneMatch(d -> d.getKind() == Diagnostic.Kind.ERROR);
    }

    static void addList(JavaClassSource resource, V3ServiceMigration.Types types, Result helper) {
        resource.addImport("jakarta.ws.rs.core.Response");
        resource.addImport("io.quarkiverse.queryable.runtime.QueryableContext");
        resource.addMethod("@Override public Response list(QueryableContext<" + types.entity() + ", " + types.id()
                + "> context) { var parameters = context.getUriInfo().getQueryParameters(); "
                + helper.invocation() + "(context, key -> { String value = parameters.getFirst(key); "
                + "return parameters.containsKey(key) && value != null && !value.trim().isEmpty(); }, "
                + "parameters::getFirst, key -> Integer.valueOf(parameters.getFirst(key)), "
                + "key -> Long.valueOf(parameters.getFirst(key))); return context.proceed(); }");
    }
}
