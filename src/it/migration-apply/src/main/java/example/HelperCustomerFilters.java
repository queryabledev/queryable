package example;

import io.quarkus.hibernate.orm.panache.PanacheQuery;
import java.time.LocalDate;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Predicate;

final class HelperCustomerFilters {
    static PanacheQuery<HelperCustomer> apply(PanacheQuery<HelperCustomer> search,
            Predicate<String> has, Function<String, String> get,
            Function<String, Integer> getInteger, Function<String, Long> getLong) {
        if (has.test("name")) {
            String value = get.apply("name").trim().toUpperCase();
            search.filter("HelperCustomer.name", Map.of("name", value));
        }
        applyInteger(search, has, getInteger, "age");
        applyWindow(search, has, get, getLong, "window");
        applyContract(search, has, get);
        return search;
    }

    private static void applyInteger(PanacheQuery<HelperCustomer> search, Predicate<String> has,
            Function<String, Integer> getInteger, String filter) {
        if (has.test(filter)) {
            search.filter("HelperCustomer." + filter, Map.of("age", getInteger.apply(filter)));
        }
    }

    private static void applyWindow(PanacheQuery<HelperCustomer> search, Predicate<String> has,
            Function<String, String> get, Function<String, Long> getLong, String filter) {
        if (has.test("number")) {
            LocalDate at = has.test("at") ? LocalDate.parse(get.apply("at")) : LocalDate.now();
            search.filter("HelperCustomer." + filter, Map.of("number", getLong.apply("number"), "at", at));
        }
    }

    private static void applyContract(PanacheQuery<HelperCustomer> search, Predicate<String> has,
            Function<String, String> get) {
        if (has.test("mode") && has.test("kind")) {
            search.filter("HelperCustomer.contract", Map.of("mode", get.apply("mode"), "kind", get.apply("kind")));
        } else if (has.test("mode")) {
            search.filter("HelperCustomer.mode", Map.of("mode", get.apply("mode")));
        } else if (has.test("kind")) {
            search.filter("HelperCustomer.kind", Map.of("kind", get.apply("kind")));
        }
    }
}
