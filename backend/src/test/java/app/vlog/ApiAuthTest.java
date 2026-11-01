package app.vlog;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;

@QuarkusTest
class ApiAuthTest {

    private static final String LOGIN_BODY = """
            {"username":"admin","password":"test-password"}""";

    @Test
    void healthEndpointIsPublic() {
        given()
                .when().get("/api/health")
                .then()
                .statusCode(200)
                .body("status", equalTo("ok"))
                .body("app", equalTo("sunset-vlog"));
    }

    @Test
    void videoEndpointsRequireLogin() {
        given()
                .when().get("/api/videos")
                .then()
                .statusCode(401);

        given()
                .header("Authorization", "Bearer not-a-real-token")
                .when().get("/api/videos")
                .then()
                .statusCode(401);
    }

    @Test
    void loginRejectsWrongPassword() {
        given()
                .contentType("application/json")
                .body("""
                        {"username":"admin","password":"wrong-password"}""")
                .when().post("/api/auth/login")
                .then()
                .statusCode(401)
                .body("error", equalTo("unauthorized"));
    }

    @Test
    void loginIssuesTokenThatUnlocksTheApi() {
        String token = given()
                .contentType("application/json")
                .body(LOGIN_BODY)
                .when().post("/api/auth/login")
                .then()
                .statusCode(200)
                .body("token", not(emptyOrNullString()))
                .body("username", equalTo("admin"))
                .extract().path("token");

        given()
                .header("Authorization", "Bearer " + token)
                .when().get("/api/videos")
                .then()
                .statusCode(200)
                .body("total", equalTo(0))
                .body("items", hasSize(0));

        given()
                .header("Authorization", "Bearer " + token)
                .when().get("/api/admin/stats")
                .then()
                .statusCode(200)
                .body("videos", equalTo(0));

        given()
                .header("Authorization", "Bearer " + token)
                .when().get("/api/auth/me")
                .then()
                .statusCode(200)
                .body("username", equalTo("admin"));
    }

    @Test
    void anonymousMediaAccessIsBlocked() {
        given()
                .when().get("/media/1/stream")
                .then()
                .statusCode(401);
    }
}
