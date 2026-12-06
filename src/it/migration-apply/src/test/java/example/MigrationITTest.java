package example;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;

@QuarkusTest
class MigrationITTest {
    @Test
    void migratedHelperPreservesTransformationsDefaultsAndCombinedFilters() {
        int first = given().contentType("application/json")
                .body("{\"name\":\"ALICE\",\"number\":5,\"age\":31,\"validFrom\":\"2000-01-01\",\"mode\":\"ACTIVE\",\"kind\":\"A\"}")
                .post("/helper-customers").then().statusCode(201).extract().path("id");
        int second = given().contentType("application/json")
                .body("{\"name\":\"BOB\",\"number\":6,\"age\":42,\"validFrom\":\"2000-01-01\",\"mode\":\"ACTIVE\",\"kind\":\"B\"}")
                .post("/helper-customers").then().statusCode(201).extract().path("id");
        given().queryParam("name", " alice ").get("/helper-customers").then().statusCode(200)
                .header("listSize", "1").body("[0].name", equalTo("ALICE"));
        given().queryParam("number", "5").get("/helper-customers").then().statusCode(200)
                .header("listSize", "1").body("[0].name", equalTo("ALICE"));
        given().queryParam("age", "42").get("/helper-customers").then().statusCode(200)
                .header("listSize", "1").body("[0].name", equalTo("BOB"));
        given().queryParam("number", "5").queryParam("at", "1900-01-01").get("/helper-customers")
                .then().statusCode(200).header("listSize", "0");
        given().queryParam("mode", "ACTIVE").queryParam("kind", "B").get("/helper-customers")
                .then().statusCode(200).header("listSize", "1").body("[0].name", equalTo("BOB"));
        given().queryParam("mode", "ACTIVE").get("/helper-customers").then().statusCode(200).header("listSize", "2");
        given().queryParam("kind", "A").get("/helper-customers").then().statusCode(200)
                .header("listSize", "1").body("[0].name", equalTo("ALICE"));
        given().queryParam("obj.name", "ALICE").queryParam("kind", "B").get("/helper-customers")
                .then().statusCode(200).header("listSize", "0");
        given().queryParam("obj.name", "ALICE").queryParam("kind", "A").get("/helper-customers")
                .then().statusCode(200).header("listSize", "1").body("[0].name", equalTo("ALICE"));
        given().queryParam("name", "alice").queryParam("number", "invalid").get("/helper-customers")
                .then().statusCode(500);
        given().get("/helper-customers").then().statusCode(200).header("listSize", "2");
        given().delete("/helper-customers/" + first).then().statusCode(204);
        given().delete("/helper-customers/" + second).then().statusCode(204);
    }

    @Test
    void migratedHibernateFilterAppliesToListAndCountWithoutLeaking() {
        int first = given().contentType("application/json").body("{\"groupName\":\"alpha\",\"name\":\"first\"}")
                .post("/filtered-customers").then().statusCode(201).extract().path("id");
        int second = given().contentType("application/json").body("{\"groupName\":\"beta\"}")
                .post("/filtered-customers").then().statusCode(201).extract().path("id");
        given().queryParam("group", "alpha").get("/filtered-customers").then().statusCode(200)
                .header("listSize", "1").body("size()", equalTo(1)).body("[0].groupName", equalTo("alpha"));
        given().queryParam("group", "beta").get("/filtered-customers").then().statusCode(200)
                .header("listSize", "1").body("[0].groupName", equalTo("beta"));
        given().queryParam("group2", "alpha").queryParam("exclude", "first").get("/filtered-customers")
                .then().statusCode(200).header("listSize", "0").body("size()", equalTo(0));
        given().queryParam("group2", "alpha").get("/filtered-customers")
                .then().statusCode(200).header("listSize", "2").body("size()", equalTo(2));
        given().get("/filtered-customers").then().statusCode(200)
                .header("listSize", "2").body("size()", equalTo(2));
        given().queryParam("group", " ").get("/filtered-customers").then().statusCode(200)
                .header("listSize", "2").body("size()", equalTo(2));
        given().delete("/filtered-customers/" + first).then().statusCode(204);
        given().delete("/filtered-customers/" + second).then().statusCode(204);
    }

    @Test
    void migratedListenerRunsOnNativeCrud() {
        given().contentType("application/json").body("{\"name\":\"invalid\"}")
                .post("/native-customers").then().statusCode(400)
                .body(equalTo("java.lang.IllegalArgumentException: invalid name"));
        given().contentType("application/json").body("{\"name\":\"database-error\"}")
                .post("/native-customers").then().statusCode(500);
        int id = given().contentType("application/json").body("{\"name\":\"one\"}")
                .post("/native-customers").then().statusCode(201)
                .body("name", equalTo("created:one")).extract().path("id");
        given().contentType("application/json").body("{\"name\":\"one\"}")
                .post("/native-customers").then().statusCode(409);
        given().contentType("application/json").body("{\"id\":" + id + ",\"name\":\"two\"}")
                .put("/native-customers/" + id).then().statusCode(204);
        given().get("/native-customers/" + id).then().statusCode(200).body("name", equalTo("updated:two"));
        given().contentType("application/json").body("{\"id\":" + id + ",\"name\":\"invalid\"}")
                .put("/native-customers/" + id).then().statusCode(400);
        given().get("/native-customers/" + id).then().statusCode(200).body("name", equalTo("updated:two"));
        given().delete("/native-customers/" + id).then().statusCode(204);
    }

    @Test
    void migratedNativeResourceForwardsCustomRoute() {
        given().get("/native-routes/custom").then().statusCode(200).body(equalTo("custom"));
        given().get("/native-routes/principal").then().statusCode(200);
        int id = given().contentType("application/json").body("{\"name\":\"one\"}")
                .post("/native-routes").then().statusCode(201).extract().path("id");
        given().contentType("application/json").body("{\"id\":" + id + ",\"name\":\"two\"}")
                .put("/native-routes/" + id).then().statusCode(200).body("name", equalTo("replacement:two"));
        given().get("/native-routes/" + id).then().statusCode(200).body("name", equalTo("replacement:two"));
        given().delete("/native-routes/" + id).then().statusCode(202).header("X-Custom-Delete", "yes");
        given().get("/native-routes/" + id).then().statusCode(404);
        given().delete("/native-routes/" + id).then().statusCode(404).body(equalTo(Integer.toString(id)));
    }

    @Test
    void migratedResourceKeepsCrudActionsAndCustomRoute() {
        int id = given().contentType("application/json").body("{\"name\":\"one\",\"created\":\"2024-01-02\"}")
                .post("/customers").then().statusCode(201)
                .body("name", equalTo("before:one:after")).extract().path("id");
        int other = given().contentType("application/json").body("{\"name\":\"alpha\",\"created\":\"2024-01-03\"}")
                .post("/customers").then().statusCode(201).extract().path("id");
        given().get("/customers").then().statusCode(200)
                .body("[0].name", equalTo("before:alpha:after"));
        given().queryParam("from.created", "2024-01-02").get("/customers")
                .then().statusCode(200).body("size()", equalTo(1));
        given().queryParam("to.created", "2024-01-02").get("/customers")
                .then().statusCode(200).body("size()", equalTo(0));
        given().queryParam("efrom.created", "2024-01-02").get("/customers")
                .then().statusCode(200).body("size()", equalTo(2));
        given().queryParam("eto.created", "2024-01-02").get("/customers")
                .then().statusCode(200).body("size()", equalTo(1));
        given().get("/customers/" + id).then().statusCode(200).body("name", equalTo("before:one:after"));
        given().queryParam("obj.name", "before:one:after").get("/customers")
                .then().statusCode(200).body("size()", equalTo(1));
        given().queryParam("obj.name", "before:one:after").get("/customers")
                .then().statusCode(200).header("listSize", "1");
        given().contentType("application/json").body("{\"id\":" + id + ",\"name\":\"two\"}")
                .put("/customers/" + id).then().statusCode(200).body("name", equalTo("updated:two"));
        given().get("/customers/custom").then().statusCode(200).body(equalTo("custom"));
        given().delete("/customers/" + id).then().statusCode(204);
        given().delete("/customers/" + other).then().statusCode(204);
        given().get("/customers/" + id).then().statusCode(404);
    }

}
