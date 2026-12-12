package dev.luma.tv.drive;

import android.content.Context;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Only fixed provider endpoints receive drive credentials. Site URLs are never requested here. */
public final class DriveTransfer {
    private static final Pattern TOPIC = Pattern.compile(
            "(?:^|&)(?:xt=urn(?::|%3a))(btih(?::|%3a)(?:[a-f0-9]{40}|[a-z2-7]{32})|btmh(?::|%3a)1220[a-f0-9]{64})(?:&|$)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SHARE = Pattern.compile("/s/([a-zA-Z0-9_-]{1,128})/?");
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final int MAX_RESPONSE = 4 * 1024 * 1024;

    public enum State { SUBMITTED, COMPLETE, FAILED, UNKNOWN }

    public static final class Receipt {
        public final String id;
        public final State state;

        Receipt(String id, State state) {
            this.id = id;
            this.state = state;
        }
    }

    /** A definite refusal can be corrected and retried. A lost write response is ambiguous. */
    public static final class Rejected extends IOException {
        public final boolean login;
        public final boolean needsCode;

        Rejected(String message, boolean login, boolean needsCode) {
            super(message);
            this.login = login;
            this.needsCode = needsCode;
        }
    }

    public static final class Resource {
        public final boolean magnet;
        public final String id;
        private final String value;

        private Resource(boolean magnet, String id, String value) {
            this.magnet = magnet;
            this.id = id;
            this.value = value;
        }

        public static Resource parse(String link) {
            if (link == null || link.length() > 16384 || link.indexOf('\n') >= 0 || link.indexOf('\r') >= 0) return null;
            if (link.regionMatches(true, 0, "magnet:?", 0, 8)) {
                Matcher hash = TOPIC.matcher(link.substring(8));
                if (!hash.find()) return null;
                String topic = hash.group(1).toLowerCase(java.util.Locale.ROOT).replace("%3a", ":");
                return new Resource(true, topic, link);
            }
            HttpUrl url = HttpUrl.parse(link);
            if (url == null || !url.isHttps() || !url.host().equals("pan.quark.cn") || url.port() != 443
                    || !url.username().isEmpty() || !url.password().isEmpty() || url.fragment() != null) return null;
            Matcher share = SHARE.matcher(url.encodedPath());
            if (!share.matches() || url.queryParameter("pdir_fid") != null) return null;
            String code = url.queryParameter("pwd");
            return new Resource(false, share.group(1), code == null ? "" : code);
        }

        public Resource withCode(String code) {
            if (magnet) throw new IllegalArgumentException();
            return new Resource(false, id, code.trim());
        }
    }

    private final OkHttpClient client;
    private final boolean xunlei;

    public static DriveTransfer connect(Context context, boolean xunlei, String scope) throws Rejected {
        Context app = context.getApplicationContext();
        OkHttpClient client = xunlei ? XunleiAuth.createAuthorizedClient(app, scope) : QuarkDrive.shareClient(app, scope);
        if (client == null || scope.isEmpty()) throw new Rejected("请先登录网盘", true, false);
        return new DriveTransfer(client, xunlei);
    }

    DriveTransfer(OkHttpClient client, boolean xunlei) {
        this.client = client.newBuilder().followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).build();
        this.xunlei = xunlei;
    }

    public Receipt submit(Resource resource) throws IOException {
        if (resource.magnet != xunlei) throw new IllegalArgumentException("资源与目标网盘不匹配");
        try {
            if (!xunlei) return saveShare(resource);
            JSONObject payload = new JSONObject().put("kind", "drive#file").put("name", "")
                    .put("parent_id", "").put("space", "").put("upload_type", "UPLOAD_TYPE_URL")
                    .put("url", new JSONObject().put("url", resource.value));
            JSONObject result = request(HttpUrl.get(XunleiAuth.FILES_ENDPOINT), payload, true);
            JSONObject task = result.getJSONObject("task");
            return thunderReceipt(task);
        } catch (JSONException malformed) {
            throw new IOException("网盘未返回有效回执");
        }
    }

    private Receipt saveShare(Resource resource) throws IOException, JSONException {
        JSONObject payload;
        try {
            payload = sharePayload(resource);
        } catch (Rejected refusal) {
            throw refusal;
        } catch (JSONException | IOException incomplete) {
            throw new Rejected("分享内容不完整，请重新读取原分享", false, false);
        }
        JSONObject result = request(quark("share/sharepage/save").addQueryParameter("app", "clouddrive").build(),
                payload, true);
        return new Receipt(taskId(result.getJSONObject("data"), "task_id"), State.SUBMITTED);
    }

    private JSONObject sharePayload(Resource resource) throws IOException, JSONException {
        JSONObject token = request(quark("share/sharepage/token").build(),
                new JSONObject().put("pwd_id", resource.id).put("passcode", resource.value), false);
        String stoken = requiredText(token.getJSONObject("data"), "stoken");
        JSONArray ids = new JSONArray();
        JSONArray tokens = new JSONArray();
        Set<String> seen = new HashSet<>();
        // Save one complete share or ask the user to handle it in Quark. Never silently truncate.
        for (int page = 1; ; page++) {
            HttpUrl url = quark("share/sharepage/detail").addQueryParameter("pwd_id", resource.id)
                    .addQueryParameter("stoken", stoken).addQueryParameter("pdir_fid", "0")
                    .addQueryParameter("_fetch_total", "1").addQueryParameter("_size", "50")
                    .addQueryParameter("_page", Integer.toString(page)).addQueryParameter("ver", "2").build();
            JSONObject response = request(url, null, false);
            JSONArray files = response.getJSONObject("data").getJSONArray("list");
            int total = response.getJSONObject("metadata").getInt("_total");
            if (total > 100) throw new Rejected("分享超过 100 项，请在夸克中选择文件", false, false);
            if (files.length() == 0) throw new Rejected("分享为空或已失效", false, false);
            for (int i = 0; i < files.length(); i++) {
                JSONObject file = files.getJSONObject(i);
                String fid = requiredText(file, "fid");
                String grant = requiredText(file, "share_fid_token");
                if (!seen.add(fid)) throw new IOException("分享内容不完整");
                ids.put(fid);
                tokens.put(grant);
            }
            if (ids.length() == total) break;
            if (ids.length() > total) throw new IOException("分享内容已变化");
        }
        return new JSONObject().put("pwd_id", resource.id).put("stoken", stoken)
                .put("fid_list", ids).put("fid_token_list", tokens).put("pdir_fid", "0")
                .put("to_pdir_fid", "0").put("scene", "link");
    }

    public Receipt check(String id) throws IOException {
        if (id.isEmpty()) return new Receipt("", State.UNKNOWN);
        try {
            if (!xunlei) {
                HttpUrl url = quark("task").addQueryParameter("task_id", id).addQueryParameter("retry_index", "0").build();
                JSONObject task = request(url, null, false).getJSONObject("data");
                if (!id.equals(task.optString("task_id", id))) throw new IOException("夸克任务不匹配");
                int status = task.getInt("status");
                if (status == 2) return new Receipt(id, State.COMPLETE);
                if (status == 0 || status == 1) return new Receipt(id, State.SUBMITTED);
                return new Receipt(id, State.UNKNOWN);
            }
            HttpUrl url = HttpUrl.get(XunleiAuth.FILES_ENDPOINT).newBuilder("tasks")
                    .addQueryParameter("type", "offline")
                    .addQueryParameter("limit", "100").addQueryParameter("space", "").build();
            JSONArray tasks = request(url, null, false).getJSONArray("tasks");
            for (int i = 0; i < tasks.length(); i++) {
                JSONObject task = tasks.getJSONObject(i);
                if (id.equals(task.optString("id"))) return thunderReceipt(task);
            }
            return new Receipt(id, State.UNKNOWN);
        } catch (JSONException invalid) {
            throw new IOException("网盘未返回任务状态");
        }
    }

    private static String requiredText(JSONObject data, String field) throws IOException {
        Object raw = data.opt(field);
        if (!(raw instanceof String) || ((String) raw).trim().isEmpty()) throw new IOException("网盘返回的数据不完整");
        return (String) raw;
    }

    private static String taskId(JSONObject task, String field) throws IOException {
        String id = requiredText(task, field);
        if (id.length() > 512) throw new IOException("网盘回执中的任务编号无效");
        return id;
    }

    private static Receipt thunderReceipt(JSONObject task) throws IOException {
        String id = taskId(task, "id");
        switch (task.optString("phase")) {
            case "PHASE_TYPE_COMPLETE": return new Receipt(id, State.COMPLETE);
            case "PHASE_TYPE_ERROR": return new Receipt(id, State.FAILED);
            case "PHASE_TYPE_RUNNING":
            case "PHASE_TYPE_PENDING": return new Receipt(id, State.SUBMITTED);
            default: return new Receipt(id, State.UNKNOWN);
        }
    }

    private static HttpUrl.Builder quark(String path) {
        return HttpUrl.get(QuarkDrive.DRIVE_API + "/" + path).newBuilder()
                .addQueryParameter("pr", "ucpro").addQueryParameter("fr", "pc");
    }

    private JSONObject request(HttpUrl url, JSONObject payload, boolean write) throws IOException, JSONException {
        Request.Builder request = new Request.Builder().url(url).header("Accept", "application/json")
                .header("Cache-Control", "no-store");
        if (payload != null) request.post(RequestBody.create(JSON, payload.toString()));
        try (Response response = client.newCall(request.build()).execute()) {
            int http = response.code();
            if (http == 401) throw new Rejected("网盘登录已失效", true, false);
            if (http == 403) throw new Rejected("当前账号没有此操作的权限", false, false);
            if (http == 429) throw new Rejected("请求过于频繁，请稍后再试", false, false);
            if (http >= 400 && http < 500 && http != 408)
                throw new Rejected("网盘拒绝了请求，请核对链接和账号权限", false, false);
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null || body.source().request(MAX_RESPONSE + 1L))
                throw new IOException("网盘响应异常");
            JSONObject reply = new JSONObject(body.string());
            if (reply.optInt("code") == 31001 || reply.optInt("status") == 401)
                throw new Rejected("网盘登录已失效", true, false);
            if (!xunlei && reply.isNull("code")) throw new IOException("夸克返回的数据不完整");
            if (xunlei ? !reply.isNull("error") : reply.optInt("code", -1) != 0) {
                if (!xunlei && url.encodedPath().endsWith("/token"))
                    throw new Rejected("请检查夸克提取码或分享有效期", false, true);
                throw new Rejected("网盘拒绝了请求，请检查账号权限或剩余空间", false, false);
            }
            return reply;
        } catch (XunleiAuth.LoginExpired | QuarkDrive.AuthExpiredException expired) {
            throw new Rejected("请重新登录网盘", true, false);
        } catch (Rejected failure) {
            throw failure;
        } catch (IOException | JSONException error) {
            if (write) throw new IOException("网盘写入结果待确认");
            throw new Rejected("无法读取网盘数据，请稍后重试", false, false);
        }
    }
}
