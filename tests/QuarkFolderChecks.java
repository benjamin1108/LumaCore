package dev.luma.tv.drive;

import java.io.IOException;
import okhttp3.MediaType;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline JVM fixtures using OkHttp responses and Android-compatible org.json. */
public final class QuarkFolderChecks {
    static int count;

    static void check(boolean ok, String scenario) {
        if (!ok) throw new AssertionError(scenario);
        count++;
    }

    static JSONObject page(int items, int total, boolean valid) throws Exception {
        JSONArray rows = new JSONArray();
        for (int i = 0; i < items; i++) {
            JSONObject row = new JSONObject();
            if (valid) row.put("fid", "id" + i).put("file_name", "video" + i + ".mp4");
            rows.put(row);
        }
        JSONObject result = new JSONObject().put("data", new JSONObject().put("list", rows));
        if (total >= 0) result.put("metadata", new JSONObject().put("_total", total));
        return result;
    }

    static void reply(int http, String body, Class<?> expected, String scenario) throws Exception {
        reply(http, body, expected, scenario, false);
    }

    static void reply(int http, String body, Class<?> expected, String scenario, boolean singleFile) throws Exception {
        try (Response response = new Response.Builder()
                .request(new Request.Builder().url("https://fixture.invalid").build())
                .code(http).message("fixture").protocol(Protocol.HTTP_1_1)
                .body(ResponseBody.create(MediaType.get("application/json"), body)).build()) {
            try {
                QuarkDrive.readDriveReply(response, "test", singleFile);
                check(expected == null, scenario);
            } catch (IOException e) {
                check(expected != null && expected == e.getClass(), scenario);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        QuarkDrive.Page first = QuarkDrive.parsePage(page(50, 51, true), 1);
        check(first.entries.size() == 50 && first.hasMore, "known total first page");
        check(!QuarkDrive.parsePage(page(1, 51, true), 2).hasMore, "known total last page");
        check(!QuarkDrive.parsePage(page(50, 50, true), 1).hasMore, "exact total");
        check(QuarkDrive.parsePage(page(50, -1, true), 1).hasMore, "missing total full page");
        check(!QuarkDrive.parsePage(page(3, -1, true), 2).hasMore, "missing total terminal page");
        QuarkDrive.Page filtered = QuarkDrive.parsePage(page(50, 51, false), 1);
        check(filtered.entries.isEmpty() && filtered.hasMore, "invalid entries precede good page");
        QuarkDrive.Page incomplete = QuarkDrive.parsePage(page(0, 150, true), 2);
        check(!incomplete.hasMore && incomplete.incomplete, "an unexpectedly empty page ends browsing but cannot authorize deletion");
        JSONObject dated = page(2, 2, true);
        JSONArray items = dated.getJSONObject("data").getJSONArray("list");
        items.getJSONObject(0).put("created_at", 1700000000L).put("updated_at", 1800000000L);
        items.getJSONObject(1).put("trashed", true);
        QuarkDrive.Page active = QuarkDrive.parsePage(dated, 1);
        check(active.entries.size() == 1 && active.entries.get(0).addedAt == 1700000000000L,
                "use the creation timestamp and exclude a trashed entry");
        check(XunleiCatalog.timestamp("2025-01-02T08:00:00.123456+08:00") == 1735776000123L
                && XunleiCatalog.timestamp(1735776000123L) == 1735776000123L, "provider dates normalize to epoch milliseconds");
        check(XunleiCatalog.creationTime(new JSONObject().put("createdTime", 1735776000L)) == 1735776000000L
                && XunleiCatalog.creationTime(new JSONObject().put("created_time", "2025-01-02T08:00:00.123+08:00")
                        .put("modified_time", "2026-01-02T08:00:00+08:00")) == 1735776000123L,
                "Xunlei folder and file creation dates preserve the source date across encodings");
        try {
            QuarkDrive.parsePage(new JSONObject(), 1);
            throw new AssertionError("invalid directory silently empty");
        } catch (IOException expected) { count++; }
        check(XunleiAuth.refreshRejected(400, new JSONObject().put("error_description", "Invalid refresh token"))
                && XunleiAuth.refreshRejected(400, new JSONObject().put("error", "invalid_grant"))
                && XunleiAuth.refreshRejected(401, null), "refresh credentials rejected");
        check(!XunleiAuth.refreshRejected(503, null) && !XunleiAuth.refreshRejected(429, null)
                && !XunleiAuth.refreshRejected(400, new JSONObject().put("error", "space_token_required")),
                "temporary service failure and space errors do not expire login");
        reply(401, "", QuarkDrive.AuthExpiredException.class, "HTTP session expired");
        reply(403, "", QuarkDrive.AuthExpiredException.class, "HTTP unauthorized");
        reply(403, "", IOException.class, "a denied file does not expire Quark", true);
        reply(403, "{\"code\":31001}", QuarkDrive.AuthExpiredException.class, "explicit expiry on download", true);
        reply(503, "{\"code\":31001}", IOException.class, "provider outage cannot expire Quark", true);
        reply(200, "{\"code\":31001}", QuarkDrive.AuthExpiredException.class, "JSON session expired");
        reply(200, "{\"code\":7,\"status\":401}", QuarkDrive.AuthExpiredException.class, "JSON unauthorized");
        reply(503, "", IOException.class, "service temporarily unavailable");
        reply(200, "not-json", IOException.class, "malformed JSON");
        reply(200, "{\"code\":14,\"message\":\"quota\"}", IOException.class, "provider error");
        reply(200, "{\"code\":0}", null, "success");
        System.out.println("PASS " + count + " offline Quark catalog and session-response cases");
    }
}
