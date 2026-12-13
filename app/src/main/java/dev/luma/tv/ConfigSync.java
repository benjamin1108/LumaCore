package dev.luma.tv;

import android.content.Context;
import android.os.SystemClock;
import dev.luma.tv.drive.DeviceVault;
import dev.luma.tv.drive.XunleiAuth;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import net.membercrawler.MemberSite.Source;
import org.json.JSONException;
import org.json.JSONObject;

/** Worker-thread coordinator. Serialize application, unlinking and foreground refreshes. */
final class ConfigSync {
    private static final String VAULT = "config.server.v1";
    private static long nextCheck;
    private ConfigSync() {}

    static final class Status {
        final String origin, message;
        final boolean xunlei, quark;
        Status(JSONObject state, String message) {
            origin = state.optString("origin");
            this.message = message.isEmpty() ? state.optString("message") : message;
            xunlei = state.optBoolean("xunleiQr");
            quark = state.optBoolean("quarkQr");
        }
    }

    private static JSONObject load(Context c) throws IOException, JSONException {
        String json = DeviceVault.read(c, VAULT);
        return json == null ? new JSONObject() : new JSONObject(json);
    }

    static synchronized Status status(Context c) {
        try { return new Status(load(c), ""); }
        catch (Exception e) { return new Status(new JSONObject(), "无法读取配对，请重新连接"); }
    }

    static void foreground(Context c) {
        LumaApp.runIo(() -> {
            synchronized (ConfigSync.class) {
                if (SystemClock.elapsedRealtime() < nextCheck) return;
                nextCheck = SystemClock.elapsedRealtime() + 10 * 60_000L;
                sync(c, false);
            }
        });
    }

    static synchronized Status connect(Context c, ConfigServer server, JSONObject profile) {
        try {
            JSONObject state = new JSONObject().put("origin", server.origin).put("token", server.token)
                    .put("message", "配对成功，请同步配置");
            DeviceVault.write(c, VAULT, state.toString());
            return apply(c, state, profile, true);
        } catch (Exception ignored) {
            return error(c, "未能完整保存，请检查设备存储后重试");
        }
    }

    private static Status error(Context c, String message) {
        try { return new Status(load(c), message); }
        catch (Exception e) { return new Status(new JSONObject(), message); }
    }

    private static ConfigServer client(JSONObject state) throws JSONException {
        return new ConfigServer(state.getString("origin"), state.getString("token"));
    }

    static synchronized Status sync(Context c, boolean manual) {
        try {
            JSONObject state = load(c);
            if (!state.has("token")) return new Status(state, "");
            JSONObject profile = client(state).sync(manual ? null : state.optString("revision", null));
            if (profile == null) return new Status(state, "");
            return apply(c, state, profile, manual);
        } catch (ConfigServer.Unauthorized e) {
            try {
                JSONObject state = new JSONObject().put("message", "配对已失效，本机账号已保留，请重新连接");
                DeviceVault.write(c, VAULT, state.toString());
                return new Status(state, "");
            } catch (Exception ignored) { return error(c, "配对已失效"); }
        } catch (JSONException | IllegalArgumentException e) {
            return error(c, "无法识别服务器配置，请检查版本和地址");
        } catch (Exception e) {
            return error(c, "同步未完成，本机设置仍可用，请稍后重试");
        }
    }

    static synchronized Status leave(Context c) {
        boolean confirmed = true;
        try {
            JSONObject state = load(c);
            if (state.has("token")) client(state).leave();
        } catch (Exception e) { confirmed = false; }
        try {
            DeviceVault.write(c, VAULT, null);
            return new Status(new JSONObject(), confirmed ? "已解除配对，本机设置已保留"
                    : "本机已断开，请在配置中心撤销这台电视");
        } catch (IOException e) { return error(c, "请检查设备存储后重试"); }
    }

    private static Status apply(Context c, JSONObject state, JSONObject profile, boolean manual)
            throws IOException, JSONException {
        List<String> results = new ArrayList<>();
        JSONObject keys = profile.getJSONObject("metadata");
        if (keys.length() > 0) {
            PosterMetadata.Config local = PosterMetadata.Config.load(c);
            PosterMetadata.Config update = ConfigServer.merge(local, keys);
            if (!update.tmdbToken.equals(local.tmdbToken) || !update.omdbKey.equals(local.omdbKey)
                    || !update.fanartKey.equals(local.fanartKey) || !update.fanartPersonalKey.equals(local.fanartPersonalKey)
                    || !update.apiOrigin.equals(local.apiOrigin) || !update.imageOrigin.equals(local.imageOrigin))
                update.save(c);
            results.add("影片资料已同步");
        }
        JSONObject accounts = profile.getJSONObject("accounts");
        for (Source site : Source.values()) {
            JSONObject account = accounts.optJSONObject(site.id);
            if (account == null) { state.remove(site.id); continue; }
            String name = site == Source.JYHUI ? "极影会" : "布谷 TV";
            String stamp = account.getString("revision");
            if (stamp.equals(state.optString(site.id)) && SiteAccounts.configured(c, site)) {
                results.add(name + (SiteAccounts.needsVerification(c, site) ? "待验证" : "已配置"));
                continue;
            }
            if (!manual && (stamp.equals(state.optString("attempt." + site.id))
                    || !SiteAccounts.enabled(c) && state.optBoolean("discoverySetup"))) {
                results.add(name + "待手动同步");
                continue;
            }
            state.put("attempt." + site.id, stamp);
            try {
                SiteAccounts.save(c, site, account.getString("username"), account.getString("password"), true);
                state.put(site.id, stamp).put("discoverySetup", true);
                results.add(name + "已连接");
            } catch (IOException | RuntimeException ignored) { results.add(name + "验证失败，请检查账号后重试"); }
        }
        JSONObject qr = profile.getJSONObject("qr");
        state.put("xunleiQr", qr.optBoolean("xunlei")).put("quarkQr", qr.optBoolean("quark"));
        JSONObject thunder = accounts.optJSONObject("xunlei");
        if (thunder != null) {
            if (XunleiAuth.hasSession(c)) results.add("已保留迅雷登录");
            else if (!manual) results.add("选择立即同步以登录迅雷");
            else {
                try {
                    XunleiAuth.loginWithPassword(c, thunder.getString("username"), thunder.getString("password"));
                    LumaApp.runMain(() -> {
                        CloudLogin.connected(CoreBridge.DRIVE_XUNLEI);
                        PosterAutoSync.manualSync(c);
                    });
                    results.add("迅雷已登录");
                } catch (IOException | RuntimeException ignored) {
                    state.put("xunleiQr", true);
                    results.add("迅雷需扫码验证");
                }
            }
        }
        if (results.isEmpty() && (state.optBoolean("quarkQr") || state.optBoolean("xunleiQr"))) {
            results.add("网盘扫码设置已同步");
        }
        state.put("revision", profile.getString("revision")).put("message", results.isEmpty()
                ? "已连接，等待在配置中心填写密钥和账号" : android.text.TextUtils.join("   ·   ", results));
        DeviceVault.write(c, VAULT, state.toString());
        nextCheck = SystemClock.elapsedRealtime() + 10 * 60_000L;
        return new Status(state, "");
    }
}
