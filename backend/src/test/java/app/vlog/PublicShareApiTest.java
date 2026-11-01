package app.vlog;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.ValidatableResponse;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * A folder published by the owner is readable by anyone with the link, while
 * the rest of the library stays private; revoking the link closes both the API
 * and the media URLs.
 */
@QuarkusTest
class PublicShareApiTest {

    private static final String LOGIN_BODY = """
            {"username":"admin","password":"test-password"}""";

    @Test
    void sharedFolderIsPublicAndCanBeRevoked() {
        String session = login();
        Long folderId = null;
        Long privateVideoId = null;
        Long sharedVideoId = null;

        try {
            folderId = createFolder(session, "Shared " + System.nanoTime());

            // Unknown tokens are indistinguishable from revoked ones.
            given().when().get("/api/public/folders/" + "0".repeat(32))
                    .then().statusCode(404);

            String shareToken = share(session, folderId, false)
                    .extract().path("shareToken");
            // Sharing is idempotent.
            assertEquals(shareToken, share(session, folderId, false).extract().path("shareToken"));

            // Two videos: one in the shared folder, one private.
            sharedVideoId = uploadVideo(session, "shared clip.mp4", folderId, "Shared clip");
            privateVideoId = uploadVideo(session, "private clip.mp4", null, "Private clip");

            given().when().get("/api/public/folders/" + shareToken)
                    .then()
                    .statusCode(200)
                    .body("name", not(emptyOrNullString()))
                    .body("videoCount", equalTo(1))
                    .body("videos.total", equalTo(1))
                    .body("videos.items[0].title", equalTo("Shared clip"))
                    .body("videos.items[0].streamUrl", not(emptyOrNullString()));

            String streamUrl = given().when().get("/api/public/folders/" + shareToken)
                    .then().statusCode(200)
                    .extract().path("videos.items[0].streamUrl");
            given().when().get(streamUrl)
                    .then()
                    .statusCode(200)
                    .header("Accept-Ranges", "bytes");

            // The thumbnail URL, when present, is public too.
            String thumbnailUrl = given().when().get("/api/public/folders/" + shareToken)
                    .then().statusCode(200)
                    .extract().path("videos.items[0].thumbnailUrl");
            if (thumbnailUrl != null) {
                given().when().get(thumbnailUrl).then().statusCode(200);
            }

            // A guest view is counted.
            given().when()
                    .post("/api/public/folders/" + shareToken + "/videos/" + sharedVideoId + "/view")
                    .then().statusCode(204);
            given().when().get("/api/public/folders/" + shareToken + "/videos")
                    .then().statusCode(200)
                    .body("items[0].viewCount", equalTo(1));

            // Rotating invalidates the old link immediately.
            String rotated = share(session, folderId, true).extract().path("shareToken");
            assertNotEquals(shareToken, rotated);
            given().when().get("/api/public/folders/" + shareToken).then().statusCode(404);
            given().when().get("/api/public/folders/" + rotated)
                    .then().statusCode(200)
                    .body("videos.total", equalTo(1));

            // The private video is not reachable through the shared token.
            given().when().get("/media/share/" + rotated + "/" + privateVideoId + "/stream")
                    .then().statusCode(404);

            // Revoking closes the API and the media route.
            given().header("Authorization", "Bearer " + session)
                    .when().delete("/api/folders/" + folderId + "/share")
                    .then().statusCode(200)
                    .body("shareToken", nullValue());
            given().when().get("/api/public/folders/" + rotated).then().statusCode(404);
            given().when().get("/media/share/" + rotated + "/" + sharedVideoId + "/stream")
                    .then().statusCode(404);
        } finally {
            if (sharedVideoId != null) {
                deleteVideo(session, sharedVideoId);
            }
            if (privateVideoId != null) {
                deleteVideo(session, privateVideoId);
            }
            if (folderId != null) {
                given().header("Authorization", "Bearer " + session)
                        .when().delete("/api/folders/" + folderId)
                        .then().statusCode(204);
            }
        }
    }

    @Test
    void anUnsharedFolderHasNoPublicEndpoint() {
        String session = login();
        Long folderId = createFolder(session, "Private " + System.nanoTime());
        try {
            given().when().get("/api/public/folders/" + "f".repeat(32)).then().statusCode(404);
            given().when().get("/api/public/folders/" + folderId).then().statusCode(404);
        } finally {
            given().header("Authorization", "Bearer " + session)
                    .when().delete("/api/folders/" + folderId)
                    .then().statusCode(204);
        }
    }

    // ------------------------------------------------------------------ helpers

    private String login() {
        return given()
                .contentType("application/json")
                .body(LOGIN_BODY)
                .when().post("/api/auth/login")
                .then().statusCode(200)
                .extract().path("token");
    }

    private Long createFolder(String session, String name) {
        return given().header("Authorization", "Bearer " + session)
                .contentType("application/json")
                .body("{\"name\":\"" + name + "\",\"description\":\"Shared with guests\"}")
                .when().post("/api/folders")
                .then().statusCode(201)
                .extract().jsonPath().getLong("id");
    }

    private ValidatableResponse share(String session, Long folderId, boolean rotate) {
        return given().header("Authorization", "Bearer " + session)
                .when().post("/api/folders/" + folderId + "/share?rotate=" + rotate)
                .then().statusCode(200)
                .body("shareToken", not(emptyOrNullString()));
    }

    /** Uploads a tiny "video" through the resumable endpoint and returns its id. */
    private Long uploadVideo(String session, String fileName, Long folderId, String title) {
        byte[] data = ("shared-public-test-" + fileName).getBytes(StandardCharsets.UTF_8);
        String uploadId = given().header("Authorization", "Bearer " + session)
                .contentType("application/json")
                .body("{\"fileName\":\"" + fileName + "\",\"sizeBytes\":" + data.length
                        + ",\"mimeType\":\"video/mp4\"}")
                .when().post("/api/uploads")
                .then().statusCode(200)
                .extract().path("uploadId");

        given().header("Authorization", "Bearer " + session)
                .contentType("application/octet-stream")
                .body(data)
                .when().put("/api/uploads/" + uploadId + "/chunks?offset=0")
                .then().statusCode(200);

        String folder = folderId == null ? "null" : folderId.toString();
        return given().header("Authorization", "Bearer " + session)
                .contentType("application/json")
                .body("{\"title\":\"" + title + "\",\"folderId\":" + folder + "}")
                .when().post("/api/uploads/" + uploadId + "/complete")
                .then().statusCode(200)
                .body("imported", equalTo(1))
                .extract().jsonPath().getLong("videos[0].id");
    }

    private void deleteVideo(String session, Long id) {
        given().header("Authorization", "Bearer " + session)
                .when().delete("/api/videos/" + id + "?permanent=true")
                .then().statusCode(204);
    }
}
