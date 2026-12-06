package example;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.transaction.Transactional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;

@QuarkusTest
class OwnedWidgetMigrationTest {
    @AfterEach
    @Transactional
    void cleanUp() {
        OwnedWidget.deleteAll();
    }

    @Test
    @TestSecurity(user = "alice")
    void ownerFilterProtectsListGetAndDeleteAndKeepsExecute() {
        create("alice-1", "alice", "First");
        create("bob-1", "bob", "Other");
        create("all-1", "ALL", "Public");
        given().get("/owned-widgets").then().statusCode(200).header("listSize", "2")
                .body("uuid", containsInAnyOrder("alice-1", "all-1"));
        given().queryParam("obj.ids", " alice-1 , bob-1 ").get("/owned-widgets").then()
                .statusCode(200).header("listSize", "1").body("[0].uuid", equalTo("alice-1"));
        given().queryParam("obj.ids", "bob-1").get("/owned-widgets").then()
                .statusCode(200).header("listSize", "0").body("size()", equalTo(0));
        given().queryParam("obj.uuids", "bob-1").get("/owned-widgets").then()
                .statusCode(200).header("listSize", "0").body("size()", equalTo(0));
        given().queryParam("obj.ids", "all-1").queryParam("like.title", "first").get("/owned-widgets").then()
                .statusCode(200).header("listSize", "0").body("size()", equalTo(0));
        given().queryParam("like.title", "public").get("/owned-widgets").then()
                .statusCode(200).header("listSize", "1").body("[0].uuid", equalTo("all-1"));
        given().get("/owned-widgets/bob-1").then().statusCode(404);
        given().delete("/owned-widgets/bob-1").then().statusCode(404);
        given().get("/owned-widgets/alice-1").then().statusCode(200).body("owner", equalTo("alice"));
        given().get("/owned-widgets/all-1").then().statusCode(200).body("owner", equalTo("ALL"));
        given().queryParam("obj.uuids", " alice-1 , all-1 ").get("/owned-widgets/execute").then()
                .statusCode(200).body("$", equalTo(java.util.List.of("alice:alice-1", "alice:all-1")));
        given().queryParam("obj.uuids", "alice-1,").get("/owned-widgets/execute").then().statusCode(400);
        given().get("/owned-widgets/execute").then().statusCode(400);
        given().delete("/owned-widgets/alice-1").then().statusCode(204);
        given().delete("/owned-widgets/all-1").then().statusCode(204);
        given().get("/owned-widgets").then().statusCode(200).header("listSize", "0");
    }

    @Test
    @TestSecurity(user = "bob")
    void anotherUserSeesTheirOwnRecords() {
        create("bob-2", "bob", "Second");
        create("alice-2", "alice", "Private");
        given().get("/owned-widgets").then().statusCode(200).header("listSize", "1")
                .body("[0].uuid", equalTo("bob-2"));
        given().get("/owned-widgets/alice-2").then().statusCode(404);
        given().delete("/owned-widgets/bob-2").then().statusCode(204);
    }

    private static void create(String id, String owner, String title) {
        given().contentType("application/json")
                .body("{\"uuid\":\"" + id + "\",\"owner\":\"" + owner + "\",\"title\":\"" + title + "\"}")
                .post("/owned-widgets").then().statusCode(201);
    }
}
