package dev.luma.tv;

import org.json.JSONObject;
import org.json.JSONException;
import org.junit.Test;
import static org.junit.Assert.*;

public class ConfigServerTest {
    private static final String STAMP = "012345678901234567890123";
    private JSONObject profile() throws Exception {
        return new JSONObject().put("version", 1).put("revision", STAMP)
                .put("accounts", new JSONObject().put("bugutv", new JSONObject()
                        .put("username", "demo").put("password", "fiction").put("revision", STAMP)))
                .put("metadata", new JSONObject().put("tmdb", "sample").put("api", "https://api.example"))
                .put("qr", new JSONObject().put("quark", true));
    }

    @Test public void urlAndSecret() {
        assertEquals("https://tv.example/", ConfigServer.base("TV.example"));
        assertEquals("https://tv.example:8443/luma/", ConfigServer.base("https://tv.example:8443/luma"));
        for (String bad : new String[]{"", "http://example", "ftp://tv.example", "https://a@b", "//other",
                "a?admin=tag", "example/a/../b", "example/#foo", "example/%2e", "a\\b", "a:99999/"})
            assertThrows(IllegalArgumentException.class, () -> ConfigServer.base(bad));
        ConfigServer a = ConfigServer.fresh("tv.example"), b = ConfigServer.fresh("tv.example");
        assertTrue(a.token.matches("[A-Za-z0-9_-]{43}"));
        assertNotEquals(a.token, b.token);
    }

    @Test public void rejectsPartialOrForeignDataBeforeApplying() throws Exception {
        ConfigServer.validate(profile());
        JSONObject broken = profile();
        broken.getJSONObject("accounts").getJSONObject("bugutv").remove("password");
        assertThrows(JSONException.class, () -> ConfigServer.validate(broken));
        JSONObject unsupported = profile();
        unsupported.getJSONObject("accounts").put("quark", new JSONObject().put("cookie", "x"));
        assertThrows(JSONException.class, () -> ConfigServer.validate(unsupported));
        JSONObject mirror = profile();
        mirror.getJSONObject("metadata").remove("tmdb");
        assertThrows(JSONException.class, () -> ConfigServer.validate(mirror));
        for (String addr : new String[]{"http://insecure.example", "https://x/y", "https://user@host", "https://host?x"}) {
            JSONObject p = profile();
            p.getJSONObject("metadata").put("image", addr);
            assertThrows(JSONException.class, () -> ConfigServer.validate(p));
        }
        JSONObject malformed = profile();
        malformed.getJSONObject("qr").put("quark", "true");
        assertThrows(JSONException.class, () -> ConfigServer.validate(malformed));
        assertThrows(JSONException.class, () -> ConfigServer.validate(profile().put("version", 2)));
    }

    @Test public void omittedKeysStayLocalAndMirrorsStayWithTheirOwnToken() throws Exception {
        PosterMetadata.Config old = new PosterMetadata.Config("local", "fan", "personal", "omdb",
                "https://local.example", "https://img.example");
        PosterMetadata.Config partial = ConfigServer.merge(old, new JSONObject().put("omdb", "new"));
        assertEquals("local", partial.tmdbToken);
        assertEquals("https://local.example", partial.apiOrigin);
        assertEquals("https://img.example", partial.imageOrigin);
        assertEquals("new", partial.omdbKey);
        PosterMetadata.Config next = ConfigServer.merge(old, profile().getJSONObject("metadata"));
        assertEquals("sample", next.tmdbToken);
        assertEquals("https://api.example", next.apiOrigin);
        assertEquals(PosterMetadata.Config.DEFAULT_IMAGE, next.imageOrigin);
        assertEquals("fan", next.fanartKey);
        assertEquals("personal", next.fanartPersonalKey);
    }
}
