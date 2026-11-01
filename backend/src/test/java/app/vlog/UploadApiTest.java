package app.vlog;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.emptyOrNullString;

@QuarkusTest
class UploadApiTest {

    private static final String LOGIN_BODY = """
            {"username":"admin","password":"test-password"}""";

    @Test
    void uploadEndpointsRequireLogin() {
        given()
                .contentType("application/json")
                .body("""
                        {"fileName":"clip.mp4","sizeBytes":10}""")
                .when().post("/api/uploads")
                .then()
                .statusCode(401);
    }

    @Test
    void declaresTheFileAndRejectsUnsupportedFormats() {
        String token = login();

        given()
                .header("Authorization", "Bearer " + token)
                .contentType("application/json")
                .body("""
                        {"fileName":"notes.txt","sizeBytes":10}""")
                .when().post("/api/uploads")
                .then()
                .statusCode(415);

        given()
                .header("Authorization", "Bearer " + token)
                .contentType("application/json")
                .body("""
                        {"fileName":"clip.mp4","sizeBytes":0}""")
                .when().post("/api/uploads")
                .then()
                .statusCode(400);
    }

    @Test
    void chunksResumeAndComplete() {
        String token = login();
        byte[] first = "first-chunk-".getBytes(StandardCharsets.UTF_8);
        byte[] second = "second-chunk".getBytes(StandardCharsets.UTF_8);
        int total = first.length + second.length;
        Long videoId = null;

        try {
            String uploadId = given()
                    .header("Authorization", "Bearer " + token)
                    .contentType("application/json")
                    .body("""
                            {"fileName":"IMG_0001.MOV","sizeBytes":%d,"mimeType":"video/quicktime"}"""
                            .formatted(total))
                    .when().post("/api/uploads")
                    .then()
                    .statusCode(200)
                    .body("uploadId", not(emptyOrNullString()))
                    .body("fileName", equalTo("IMG_0001.MOV"))
                    .body("sizeBytes", equalTo(total))
                    .body("receivedBytes", equalTo(0))
                    .body("chunkSize", greaterThan(0))
                    .body("complete", equalTo(false))
                    .extract().path("uploadId");

            putChunk(token, uploadId, 0, first)
                    .statusCode(200)
                    .body("receivedBytes", equalTo(first.length));

            // Re-sending a chunk that already landed must not duplicate its bytes.
            putChunk(token, uploadId, 0, first)
                    .statusCode(200)
                    .body("receivedBytes", equalTo(first.length));

            given()
                    .header("Authorization", "Bearer " + token)
                    .when().get("/api/uploads/" + uploadId)
                    .then()
                    .statusCode(200)
                    .body("receivedBytes", equalTo(first.length))
                    .body("complete", equalTo(false));

            // A gap is a conflict: the client re-syncs and continues from the reported offset.
            putChunk(token, uploadId, total, second).statusCode(409);

            putChunk(token, uploadId, first.length, second)
                    .statusCode(200)
                    .body("receivedBytes", equalTo(total));

            ValidatableResponse completed = given()
                    .header("Authorization", "Bearer " + token)
                    .contentType("application/json")
                    .body("""
                            {"title":"Sunset test"}""")
                    .when().post("/api/uploads/" + uploadId + "/complete")
                    .then()
                    .statusCode(200)
                    .body("imported", equalTo(1))
                    .body("failed", equalTo(0))
                    .body("videos[0].title", equalTo("Sunset test"))
                    .body("videos[0].sizeBytes", equalTo(total));
            videoId = completed.extract().jsonPath().getLong("videos[0].id");

            // Completing twice (lost response, double tap) is idempotent.
            given()
                    .header("Authorization", "Bearer " + token)
                    .contentType("application/json")
                    .body("{}")
                    .when().post("/api/uploads/" + uploadId + "/complete")
                    .then()
                    .statusCode(200)
                    .body("imported", equalTo(1));

            given()
                    .header("Authorization", "Bearer " + token)
                    .when().get("/api/uploads/" + uploadId)
                    .then()
                    .statusCode(200)
                    .body("complete", equalTo(true))
                    .body("receivedBytes", equalTo(total));
        } finally {
            if (videoId != null) {
                // Keep the shared test database clean for the other test classes.
                given()
                        .header("Authorization", "Bearer " + token)
                        .when().delete("/api/videos/" + videoId + "?permanent=true")
                        .then().statusCode(204);
            }
        }
    }

    @Test
    void abortDiscardsTheSession() {
        String token = login();
        byte[] data = "abc".getBytes(StandardCharsets.UTF_8);

        String uploadId = given()
                .header("Authorization", "Bearer " + token)
                .contentType("application/json")
                .body("""
                        {"fileName":"clip.mp4","sizeBytes":3}""")
                .when().post("/api/uploads")
                .then()
                .statusCode(200)
                .extract().path("uploadId");

        putChunk(token, uploadId, 0, data).statusCode(200);

        given()
                .header("Authorization", "Bearer " + token)
                .when().delete("/api/uploads/" + uploadId)
                .then()
                .statusCode(204);

        given()
                .header("Authorization", "Bearer " + token)
                .when().get("/api/uploads/" + uploadId)
                .then()
                .statusCode(404);
    }

    private ValidatableResponse putChunk(String token, String uploadId, long offset, byte[] data) {
        return given()
                .header("Authorization", "Bearer " + token)
                .contentType("application/octet-stream")
                .body(data)
                .when().put("/api/uploads/" + uploadId + "/chunks?offset=" + offset)
                .then();
    }

    private String login() {
        return given()
                .contentType("application/json")
                .body(LOGIN_BODY)
                .when().post("/api/auth/login")
                .then()
                .statusCode(200)
                .extract().path("token");
    }
}
