package it.ness.queryable.plugin.migrate;

import it.ness.queryable.util.PreservedFilters;
import it.ness.queryable.util.StringUtil;
import org.jboss.forge.roaster.model.source.AnnotationSource;
import org.jboss.forge.roaster.model.source.FieldSource;
import org.jboss.forge.roaster.model.source.JavaClassSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class V3FilterAnalysis {
    private static final Map<String, String> SUPPORTED_TYPES = Map.ofEntries(
            Map.entry("String", "java.lang.String"),
            Map.entry("Integer", "java.lang.Integer"),
            Map.entry("int", "java.lang.Integer"),
            Map.entry("Long", "java.lang.Long"),
            Map.entry("long", "java.lang.Long"),
            Map.entry("Boolean", "java.lang.Boolean"),
            Map.entry("boolean", "java.lang.Boolean"),
            Map.entry("BigInteger", "java.math.BigInteger"),
            Map.entry("BigDecimal", "java.math.BigDecimal"),
            Map.entry("LocalDate", "java.time.LocalDate"),
            Map.entry("LocalDateTime", "java.time.LocalDateTime"),
            Map.entry("Instant", "java.time.Instant"),
            Map.entry("ZonedDateTime", "java.time.ZonedDateTime"),
            Map.entry("Date", "java.util.Date"));
    private static final Set<String> TEMPORAL_TYPES =
            Set.of("LocalDate", "LocalDateTime", "Instant", "ZonedDateTime", "Date");
    private static final Pattern TYPE_LITERAL = Pattern.compile(
            "(?:\\(|,)\\s*type\\s*=\\s*[A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)*\\.class\\s*(?:,|\\))");

    record Finding(String filter, String queryParameter, boolean matching, String reason) {
    }

    static List<Finding> inspect(JavaClassSource entity) {
        List<Finding> findings = new ArrayList<>();
        Set<String> preserved;
        try {
            preserved = PreservedFilters.names(entity);
        } catch (IllegalArgumentException e) {
            return List.of(new Finding(entity.getName(), "", false,
                    "invalid or non-literal QPreserveFilters; inspect all filters manually"));
        }
        for (FieldSource<JavaClassSource> field : entity.getFields()) {
            inspectAnnotation(entity, field, "Q", "obj", preserved, findings);
            inspectAnnotation(entity, field, "QLike", "like", preserved, findings);
            inspectAnnotation(entity, field, "QList", "obj", preserved, findings);
            inspectAnnotation(entity, field, "QNil", "nil", preserved, findings);
            inspectAnnotation(entity, field, "QNotNil", "notNil", preserved, findings);
            inspectAnnotation(entity, field, "QLogicalDelete", "obj", preserved, findings);
        }
        Map<String, Integer> occurrences = new HashMap<>();
        for (Finding finding : findings) {
            if (!finding.queryParameter().isEmpty()) {
                occurrences.merge(finding.queryParameter(), 1, Integer::sum);
            }
        }
        return findings.stream().map(finding -> occurrences.getOrDefault(finding.queryParameter(), 0) > 1
                ? new Finding(finding.filter(), finding.queryParameter(), false,
                        "multiple fields or annotations use the same query parameter")
                : finding).toList();
    }

    private static void inspectAnnotation(JavaClassSource entity, FieldSource<JavaClassSource> field,
                                          String annotationName, String defaultPrefix, Set<String> preserved,
                                          List<Finding> findings) {
        var annotation = field.getAnnotation(annotationName);
        if (annotation == null) {
            return;
        }
        if (annotation.getQualifiedName().equals("io.quarkiverse.queryable.runtime." + annotationName)) {
            return;
        }
        if (!annotation.getQualifiedName().equals("it.ness.queryable.annotations." + annotationName)) {
            findings.add(new Finding(entity.getName() + "." + annotationName + "." + field.getName(), "", false,
                    "annotation origin is ambiguous; use an explicit import"));
            return;
        }
        String prefix = annotation.getStringValue("prefix");
        String configuredName = annotation.getStringValue("name");
        String fieldName = field.getName();
        if ((annotation.getLiteralValue("prefix") != null && prefix == null)
                || (annotation.getLiteralValue("name") != null && configuredName == null)) {
            findings.add(new Finding(entity.getName() + "." + annotationName + "." + fieldName, "", false,
                    "non-literal prefix or name requires manual review"));
            return;
        }
        if (prefix == null) {
            prefix = defaultPrefix;
        }
        if (configuredName == null) {
            configuredName = fieldName;
        }
        if (prefix.isBlank() || !configuredName.equals(fieldName)
                || annotation.getLiteralValue("condition") != null
                || annotation.getLiteralValue("options") != null) {
            findings.add(new Finding(entity.getName() + "." + annotationName + "." + fieldName, "", false,
                    "custom name, prefix, condition or options require manual review"));
            return;
        }
        String fieldType = field.getType().getName();
        var columnAnnotation = field.getAnnotation("Column");
        String columnName = columnAnnotation != null
                && columnAnnotation.getQualifiedName().equals("jakarta.persistence.Column")
                ? columnAnnotation.getStringValue("name") : null;
        if (columnName == null || columnName.isBlank()) columnName = fieldName;
        String expectedType = SUPPORTED_TYPES.get(fieldType);
        if (expectedType == null
                || (!field.getType().isPrimitive() && !expectedType.equals(field.getType().getQualifiedName()))
                || field.isStatic() || field.getAnnotation("Transient") != null
                || field.getAnnotation("Enumerated") != null
                || (annotationName.equals("QLike") && !fieldType.equals("String"))
                || (annotationName.equals("QList") && (fieldType.equals("Boolean") || fieldType.equals("boolean")
                || fieldType.equals("int") || fieldType.equals("long") || TEMPORAL_TYPES.contains(fieldType)))
                || (annotationName.equals("QLogicalDelete")
                && !fieldType.equals("Boolean") && !fieldType.equals("boolean"))) {
            findings.add(new Finding(entity.getName() + "." + annotationName + "." + fieldName, "", false,
                    "field type or enum requires manual review"));
            return;
        }
        if (annotationName.equals("Q") && TEMPORAL_TYPES.contains(fieldType)) {
            if (!prefix.equals("obj")) {
                findings.add(new Finding(entity.getName() + ".Q." + fieldName, "", false,
                        "custom temporal prefix requires manual review"));
                return;
            }
            for (String temporalPrefix : List.of("obj", "from", "to")) {
                String queryParameter = temporalPrefix + "." + fieldName;
                String filterName = entity.getName() + "." + queryParameter;
                String operator = switch (temporalPrefix) {
                    case "from" -> ">=";
                    case "to" -> "<=";
                    default -> "=";
                };
                boolean matches = !preserved.contains(filterName)
                        && (matchesPair(entity, filterName, fieldName + " " + operator + " :" + fieldName,
                        fieldName, expectedType) || matchesPair(entity, filterName,
                        columnName + " " + operator + " :" + fieldName, fieldName, expectedType));
                findings.add(new Finding(filterName, queryParameter, matches,
                        preserved.contains(filterName) ? "explicitly preserved filter"
                        : matches ? "matches the V3 generated temporal shape; verify range semantics"
                        : "missing, ambiguous or different Hibernate definition; preserve and inspect manually"));
            }
            return;
        }
        String parameter = annotationName.equals("QList") ? plural(fieldName) : fieldName;
        String queryParameter = prefix + "." + parameter;
        String filterName = entity.getName() + "." + queryParameter;
        if (preserved.contains(filterName)) {
            findings.add(new Finding(filterName, queryParameter, false, "explicitly preserved filter"));
            return;
        }
        String condition = switch (annotationName) {
            case "Q" -> fieldName + " = :" + parameter;
            case "QLike" -> "lower(" + fieldName + ") LIKE :" + parameter;
            case "QList" -> fieldName + " IN (:" + parameter + ")";
            case "QNil" -> fieldName + " IS NULL";
            case "QNotNil" -> fieldName + " IS NOT NULL";
            case "QLogicalDelete" -> fieldName + " = :" + parameter;
            default -> throw new IllegalStateException("Unsupported annotation " + annotationName);
        };
        boolean matches = matchesPair(entity, filterName, condition,
                annotationName.equals("QNil") || annotationName.equals("QNotNil") ? null : parameter, expectedType);
        if (!matches && !columnName.equals(fieldName)) {
            String columnCondition = switch (annotationName) {
                case "Q", "QLogicalDelete" -> columnName + " = :" + parameter;
                case "QLike" -> "lower(" + columnName + ") LIKE :" + parameter;
                case "QList" -> columnName + " IN (:" + parameter + ")";
                case "QNil" -> columnName + " IS NULL";
                case "QNotNil" -> columnName + " IS NOT NULL";
                default -> throw new IllegalStateException("Unsupported annotation " + annotationName);
            };
            matches = matchesPair(entity, filterName, columnCondition,
                    annotationName.equals("QNil") || annotationName.equals("QNotNil") ? null : parameter, expectedType);
        }
        String reason = matches
                ? (annotationName.equals("QList") ? "preserve parameter with QList(name = \"" + parameter + "\")"
                : "matches the V3 generated shape; verify its use in the service")
                : "missing, ambiguous or different Hibernate definition; preserve and inspect manually";
        findings.add(new Finding(filterName, queryParameter, matches, reason));
    }

    static String plural(String name) {
        int underscore = name.indexOf('_');
        return underscore < 0 ? StringUtil.getPlural(name)
                : name.substring(0, underscore + 1) + StringUtil.getPlural(name.substring(underscore + 1));
    }

    static boolean isTemporal(String type) {
        return TEMPORAL_TYPES.contains(type);
    }

    private static boolean matchesPair(JavaClassSource entity, String name, String condition, String parameter,
                                       String expectedType) {
        List<AnnotationSource<JavaClassSource>> definitions = new ArrayList<>();
        List<AnnotationSource<JavaClassSource>> filters = new ArrayList<>();
        for (AnnotationSource<JavaClassSource> annotation : entity.getAnnotations()) {
            String annotationName = annotation.getName();
            if (annotationName.endsWith("FilterDefs") || annotationName.endsWith("Filters")) {
                return false;
            }
            if (name.equals(annotation.getStringValue("name"))) {
                if (annotation.getQualifiedName().equals("org.hibernate.annotations.FilterDef")) {
                    definitions.add(annotation);
                } else if (annotation.getQualifiedName().equals("org.hibernate.annotations.Filter")) {
                    filters.add(annotation);
                }
            }
        }
        if (definitions.size() != 1 || filters.size() != 1) {
            return false;
        }
        var filter = filters.get(0);
        var definition = definitions.get(0);
        if (filter.getValues().size() != 2 || definition.getValues().size() != (parameter == null ? 1 : 2)
                || !condition.equals(filter.getStringValue("condition"))) {
            return false;
        }
        if (parameter == null) {
            return true;
        }
        var param = definition.getAnnotationValue("parameters");
        if (param == null || !entity.resolveType(param.getName()).equals("org.hibernate.annotations.ParamDef")
                || param.getValues().size() != 2
                || !parameter.equals(param.getStringValue("name"))) {
            return false;
        }
        String literal = param.getLiteralValue("type");
        if (literal == null || !TYPE_LITERAL.matcher(param.toString()).find()) {
            return false;
        }
        return expectedType.equals(entity.resolveType(literal));
    }
}
