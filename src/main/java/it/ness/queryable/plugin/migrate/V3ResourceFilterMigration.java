package it.ness.queryable.plugin.migrate;

import org.jboss.forge.roaster.model.source.JavaClassSource;
import org.jboss.forge.roaster.Roaster;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class V3ResourceFilterMigration {
    private static final String NAME = "[A-Za-z0-9_.-]+";
    private static final String PRESENT = "nn\\s*\\(\\s*\"(" + NAME + ")\"\\s*\\)";
    private static final Pattern FILTER = Pattern.compile(
            "\\s*if\\s*\\(\\s*(" + PRESENT + "(?:\\s*&&\\s*" + PRESENT + ")*)\\s*\\)\\s*\\{\\s*"
                    + "search\\s*\\.\\s*filter\\s*\\(\\s*\"(" + NAME + ")\"\\s*,\\s*"
                    + "Map\\.of\\s*\\((.*?)\\)\\s*\\)\\s*;\\s*\\}", Pattern.DOTALL);
    private static final Pattern ARGUMENT = Pattern.compile("\\s*\"(" + NAME + ")\"\\s*,\\s*get\\s*\\(\\s*\"("
            + NAME + ")\"\\s*\\)\\s*(?:,\\s*|$)");
    private static final Pattern PARAM_DEF = Pattern.compile(
            "\\s*@(?:[\\w.]+\\.)?ParamDef\\s*\\(\\s*name\\s*=\\s*\"(" + NAME
                    + ")\"\\s*,\\s*type\\s*=\\s*(?:java\\.lang\\.)?String\\.class\\s*\\)\\s*(?:,\\s*|$)");

    record Argument(String parameter, String query) {}
    record Filter(String name, List<Argument> arguments) {}

    static List<Filter> inspect(JavaClassSource entity, JavaClassSource service) {
        String superType = entity.getSuperType();
        if (superType != null && !List.of("java.lang.Object",
                "io.quarkus.hibernate.orm.panache.PanacheEntity",
                "io.quarkus.hibernate.orm.panache.PanacheEntityBase").contains(superType)) return List.of();
        if (!"java.util.Map".equals(service.resolveType("Map")) || service.getField("ui") != null) return List.of();
        if (service.getMethods().stream().anyMatch(method -> method.getName().equals("list")
                || method.getName().equals("postList") || method.getName().equals("replaceOrderByField")
                || method.getName().equals("getDefaultOrderBy")
                || method.getName().equals("get") || method.getName().equals("nn")
                || (method.getAnnotation("GET") != null && method.getAnnotation("Path") == null))) return List.of();
        if (!V3FilterAnalysis.inspect(entity).isEmpty()
                || entity.getAnnotations().stream().anyMatch(annotation ->
                annotation.getName().equals("Filters") || annotation.getName().equals("FilterDefs")
                        || annotation.getName().equals("QFilter") || annotation.getName().equals("QFilters")
                        || annotation.getQualifiedName().startsWith("io.quarkiverse.queryable.runtime.QFilter."))) return List.of();
        var searches = service.getMethods().stream().filter(method -> method.getName().equals("getSearch")).toList();
        if (searches.size() != 1 || searches.get(0).getParameters().size() != 1) return List.of();
        String body = searches.get(0).getBody();
        if (body == null) return List.of();
        Pattern start = Pattern.compile("\\s*PanacheQuery\\s*<\\s*" + Pattern.quote(entity.getName())
                + "\\s*>\\s+search\\s*=\\s*" + Pattern.quote(entity.getName())
                + "\\s*\\.\\s*findAll\\s*\\(\\s*\\)\\s*;");
        Matcher declaration = start.matcher(body);
        if (!declaration.lookingAt()) return List.of();
        Set<String> generated = new HashSet<>();
        for (var finding : V3FilterAnalysis.inspect(entity)) {
            if (finding.matching()) generated.add(finding.filter());
        }
        List<Filter> filters = new ArrayList<>();
        Set<String> names = new HashSet<>();
        int position = declaration.end();
        while (true) {
            Matcher match = FILTER.matcher(body);
            match.region(position, body.length());
            if (!match.lookingAt()) break;
            String name = match.group(4);
            List<Argument> arguments = arguments(match.group(5));
            Set<String> queries = new HashSet<>();
            Matcher presence = Pattern.compile(PRESENT).matcher(match.group(1));
            while (presence.find()) queries.add(presence.group(1));
            if (arguments.isEmpty() || queries.size() != arguments.size()
                    || arguments.stream().anyMatch(argument -> !queries.contains(argument.query()))
                    || generated.contains(name) || !names.add(name)
                    || !hasStringFilter(entity, name, arguments)) return List.of();
            filters.add(new Filter(name, arguments));
            position = match.end();
        }
        if (filters.isEmpty() || !body.substring(position).matches("\\s*return\\s+search\\s*;\\s*")) return List.of();
        return List.copyOf(filters);
    }

    static boolean hasExpectedHelpers(Path sourceRoot, JavaClassSource service) throws IOException {
        return hasExpectedHelpers(sourceRoot, service, false);
    }

    static boolean hasExpectedHelpers(Path sourceRoot, JavaClassSource service, boolean numeric) throws IOException {
        JavaClassSource parent = helperParent(sourceRoot, service);
        if (parent == null || parent.getField("ui") == null
                || !parent.getField("ui").getType().getQualifiedName().equals("jakarta.ws.rs.core.UriInfo")
                || parent.getField("ui").getAnnotation("jakarta.ws.rs.core.Context") == null) return false;
        return hasHelper(parent, "get", "returnui.getQueryParameters().getFirst(KEY);")
                && hasHelper(parent, "nn", "returnui.getQueryParameters().containsKey(KEY)"
                + "&&ui.getQueryParameters().getFirst(KEY)!=null"
                + "&&!ui.getQueryParameters().getFirst(KEY).trim().isEmpty();")
                && (!numeric || (hasHelper(parent, "_integer",
                "Stringvalue=ui.getQueryParameters().getFirst(KEY);returnInteger.valueOf(value);")
                && hasHelper(parent, "_long",
                "Stringvalue=ui.getQueryParameters().getFirst(KEY);returnLong.valueOf(value);")));
    }

    static JavaClassSource helperParent(Path sourceRoot, JavaClassSource service) throws IOException {
        String baseName = service.resolveType("RsRepositoryServiceV3");
        JavaClassSource base = readClass(sourceRoot, baseName);
        if (base == null || base.getField("ui") != null || base.getMethods().stream()
                .anyMatch(method -> List.of("get", "nn", "_integer", "_long").contains(method.getName()))) return null;
        String parentName = base.getSuperType();
        String simpleParent = parentName == null ? "" : parentName.substring(parentName.lastIndexOf('.') + 1);
        boolean explicitImport = base.getImports().stream()
                .anyMatch(imported -> imported.getQualifiedName().endsWith("." + simpleParent));
        boolean qualifiedParent = parentName != null && Pattern.compile("\\bextends\\s+" + Pattern.quote(parentName) + "\\b")
                .matcher(base.toUnformattedString()).find();
        JavaClassSource parent = !explicitImport && !qualifiedParent
                ? readClass(sourceRoot, base.getPackage() + "." + simpleParent) : null;
        if (parent == null) parent = readClass(sourceRoot, parentName);
        return parent;
    }

    static JavaClassSource readClass(Path sourceRoot, String name) throws IOException {
        if (name == null || !name.contains(".")) return null;
        Path path = sourceRoot.resolve(name.replace('.', '/') + ".java");
        if (!Files.isRegularFile(path)) return null;
        var type = Roaster.parse(Files.readString(path, StandardCharsets.UTF_8));
        return !type.hasSyntaxErrors() && type instanceof JavaClassSource source ? source : null;
    }

    private static boolean hasHelper(JavaClassSource source, String name, String expected) {
        var methods = source.getMethods().stream().filter(method -> method.getName().equals(name)).toList();
        if (methods.size() != 1 || methods.get(0).getParameters().size() != 1
                || methods.get(0).getBody() == null) return false;
        var parameter = methods.get(0).getParameters().get(0);
        return parameter.getType().getQualifiedName().equals("java.lang.String")
                && methods.get(0).getBody().replaceAll("\\s+", "")
                .equals(expected.replace("KEY", parameter.getName()));
    }

    private static List<Argument> arguments(String source) {
        List<Argument> arguments = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Matcher matcher = ARGUMENT.matcher(source);
        int position = 0;
        while (position < source.length()) {
            matcher.region(position, source.length());
            if (!matcher.lookingAt() || !names.add(matcher.group(1))) return List.of();
            arguments.add(new Argument(matcher.group(1), matcher.group(2)));
            position = matcher.end();
        }
        return List.copyOf(arguments);
    }

    static boolean hasStringFilter(JavaClassSource entity, String name, List<Argument> arguments) {
        boolean filter = entity.getAnnotations().stream().anyMatch(annotation ->
                annotation.getQualifiedName().equals("org.hibernate.annotations.Filter")
                        && name.equals(annotation.getStringValue("name")));
        long definitions = entity.getAnnotations().stream().filter(annotation ->
                annotation.getQualifiedName().equals("org.hibernate.annotations.FilterDef")
                        && name.equals(annotation.getStringValue("name"))
                        && annotation.getLiteralValue("parameters") != null
                        && parametersMatch(annotation.getLiteralValue("parameters"), arguments)).count();
        return filter && definitions == 1;
    }

    private static boolean parametersMatch(String source, List<Argument> arguments) {
        String text = source.trim();
        if (text.startsWith("{") && text.endsWith("}")) text = text.substring(1, text.length() - 1).trim();
        Set<String> names = new HashSet<>();
        Matcher matcher = PARAM_DEF.matcher(text);
        int position = 0;
        while (position < text.length()) {
            matcher.region(position, text.length());
            if (!matcher.lookingAt() || !names.add(matcher.group(1))) return false;
            position = matcher.end();
        }
        return names.size() == arguments.size()
                && arguments.stream().allMatch(argument -> names.contains(argument.parameter()));
    }

    static void addList(JavaClassSource resource, V3ServiceMigration.Types types, List<Filter> filters) {
        resource.addImport("jakarta.ws.rs.core.Response");
        resource.addImport("io.quarkiverse.queryable.runtime.QueryableContext");
        StringBuilder body = new StringBuilder("@Override public Response list(QueryableContext<")
                .append(types.entity()).append(", ").append(types.id())
                .append("> context) { var parameters = context.getUriInfo().getQueryParameters(); ");
        for (int i = 0; i < filters.size(); i++) {
            Filter filter = filters.get(i);
            for (int j = 0; j < filter.arguments().size(); j++) {
                body.append("String value").append(i).append("_").append(j).append(" = parameters.getFirst(\"")
                        .append(filter.arguments().get(j).query()).append("\"); ");
            }
            body.append("if (");
            for (int j = 0; j < filter.arguments().size(); j++) {
                if (j > 0) body.append(" && ");
                body.append("value").append(i).append("_").append(j).append(" != null && !value")
                        .append(i).append("_").append(j).append(".trim().isEmpty()");
            }
            body.append(") context.filter(\"").append(filter.name()).append("\", java.util.Map.of(");
            for (int j = 0; j < filter.arguments().size(); j++) {
                if (j > 0) body.append(", ");
                body.append("\"").append(filter.arguments().get(j).parameter()).append("\", value")
                        .append(i).append("_").append(j);
            }
            body.append(")); ");
        }
        body.append("return context.proceed(); }");
        resource.addMethod(body.toString());
    }
}
