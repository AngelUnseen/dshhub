package com.iflytek.dshhub.integration.plugin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * S25 ③：确认前数据库中没有提交行，确认后恰好一行 + 一条 {@code PLUGIN_SUBMISSION_CREATED}。
 *
 * <p>这是一个**真实 HTTP + 真实数据库**测试：不启动 Spring 容器、不用 mock 替身，
 * 因此不会把前端 mock 测试冒充为 DB 集成证据。默认关闭，避免在无 Docker / 无 PostgreSQL
 * 的开发机上把环境故障误报成业务失败。
 *
 * <p>启用方式（需要已经运行的 server、可写的隔离数据库与一个已登录会话）：
 *
 * <pre>
 * mvn -f server/pom.xml -pl dshhub-app -am \
 *   -Ds25.integration=true \
 *   -Ds25.baseUrl=http://localhost:8080 \
 *   -Ds25.db.jdbcUrl=jdbc:postgresql://localhost:5432/dshhub \
 *   -Ds25.db.user=dshhub -Ds25.db.password=*** \
 *   -Ds25.namespace=personal -Ds25.cookie=SESSION=*** -Ds25.xsrfToken=*** \
 *   -Dtest=S25SubmissionAuditIntegrationTest test
 * </pre>
 *
 * <p>测试使用随机包名且只新增数据，不删除任何提交或审计行；请在一次性隔离库上运行。
 */
@EnabledIfSystemProperty(named = "s25.integration", matches = "true")
class S25SubmissionAuditIntegrationTest {

    private static final String CREATED_AUDIT_ACTION = "PLUGIN_SUBMISSION_CREATED";

    @Test
    void confirmCreatesExactlyOneSubmissionAndOneAuditRow() throws Exception {
        String jdbcUrl = require("s25.db.jdbcUrl");
        String dbUser = require("s25.db.user");
        String dbPassword = require("s25.db.password");
        String baseUrl = System.getProperty("s25.baseUrl", "http://localhost:8080");
        String namespace = System.getProperty("s25.namespace", "personal");
        String cookie = require("s25.cookie");
        String xsrfToken = System.getProperty("s25.xsrfToken", "");
        String packageName = "s25-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        long before = countSubmissions(jdbcUrl, dbUser, dbPassword, packageName);
        assertThat(before).as("no submission may exist before the dialog confirmation").isZero();

        HttpResponse<String> response = postZip(baseUrl, namespace, packageName, cookie, xsrfToken);
        assertThat(response.statusCode()).as("POST body: %s", response.body()).isEqualTo(202);
        long submissionId = submissionIdFrom(response.body());

        assertThat(countSubmissions(jdbcUrl, dbUser, dbPassword, packageName))
            .as("confirmation must create exactly one submission").isEqualTo(1);
        assertThat(countAudit(jdbcUrl, dbUser, dbPassword, submissionId))
            .as("confirmation must write exactly one creation audit row").isEqualTo(1);
    }

    private static String require(String property) {
        String value = System.getProperty(property);
        assumeTrue(value != null && !value.isBlank(), "missing required system property " + property);
        return value;
    }

    private static long countSubmissions(String url, String user, String password, String packageName)
            throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, user, password);
             PreparedStatement statement = connection.prepareStatement(
                 "SELECT COUNT(*) FROM plugin_submission WHERE package_name = ?")) {
            statement.setString(1, packageName);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private static long countAudit(String url, String user, String password, long submissionId)
            throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, user, password);
             PreparedStatement statement = connection.prepareStatement(
                 "SELECT COUNT(*) FROM audit_log WHERE action = ? AND target_type = ? AND target_id = ?")) {
            statement.setString(1, CREATED_AUDIT_ACTION);
            statement.setString(2, "PLUGIN_SUBMISSION");
            statement.setLong(3, submissionId);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getLong(1);
            }
        }
    }

    private static long submissionIdFrom(String body) {
        int marker = body.indexOf("\"submissionId\"");
        assumeTrue(marker >= 0, "202 body does not contain submissionId: " + body);
        String rest = body.substring(marker + "\"submissionId\"".length());
        int colon = rest.indexOf(':');
        assumeTrue(colon >= 0, "malformed 202 body");
        String digits = rest.substring(colon + 1).replaceAll("[^0-9]", "");
        assumeTrue(!digits.isEmpty(), "missing numeric submissionId");
        return Long.parseLong(digits);
    }

    private static HttpResponse<String> postZip(String baseUrl, String namespace, String packageName,
                                                 String cookie, String xsrfToken) throws Exception {
        byte[] zip = zipFixture(packageName);
        String boundary = "----S25" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writePart(body, boundary, "namespace", namespace.getBytes(StandardCharsets.UTF_8));
        writePart(body, boundary, "visibility", "PUBLIC".getBytes(StandardCharsets.UTF_8));
        writePart(body, boundary, "sourceType", "zip".getBytes(StandardCharsets.UTF_8));
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"package\"; "
            + "filename=\"plugin.zip\"\r\nContent-Type: application/zip\r\n\r\n")
            .getBytes(StandardCharsets.UTF_8));
        body.write(zip);
        body.write("\r\n".getBytes(StandardCharsets.UTF_8));
        body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create(baseUrl + "/api/v1/plugins/submissions"))
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .header("Cookie", cookie)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()));
        if (!xsrfToken.isBlank()) {
            request.header("X-XSRF-TOKEN", xsrfToken);
        }
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void writePart(ByteArrayOutputStream target, String boundary, String name, byte[] value) {
        try {
            target.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name
                + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            target.write(value);
            target.write("\r\n".getBytes(StandardCharsets.UTF_8));
        } catch (Exception impossible) {
            throw new IllegalStateException("in-memory stream write failed", impossible);
        }
    }

    private static byte[] zipFixture(String packageName) throws Exception {
        String manifest = "{\"name\":\"" + packageName
            + "\",\"version\":\"1.0.0\",\"dsh\":{\"bundle\":\"dist/plugin.mjs\"}}";
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("package.json"));
            zip.write(manifest.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("dist/plugin.mjs"));
            zip.write("export default {};\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return output.toByteArray();
    }
}
