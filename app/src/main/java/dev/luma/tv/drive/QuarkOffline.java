package dev.luma.tv.drive;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.LinkedHashSet;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import okio.ByteString;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Quark BT request format. Account authorization is supplied separately by QuarkDrive. */
final class QuarkOffline {
    private QuarkOffline() {}

    // Version 14100 of the provider's wire format, not a session or a local storage key.
    // https://github.com/TabNahida/QuarkPlusPlus/blob/d651379d3b348b47d57e546252426ef0ec23ea9d/docs/protocol.md
    private static final int VERSION = 14100;
    private static final byte[] FORMAT_KEY = "e21247a68938d36f".getBytes(StandardCharsets.US_ASCII);

    static String encode(String text) throws IOException {
        byte[] input = text.getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = transform(Cipher.ENCRYPT_MODE, input, 0);
        byte[] framed = new byte[2 + encrypted.length];
        framed[0] = (byte) (VERSION >>> 8);
        framed[1] = (byte) VERSION;
        System.arraycopy(encrypted, 0, framed, 2, encrypted.length);
        return ByteString.of(framed).base64();
    }

    static String decode(String text) throws IOException {
        ByteString raw = ByteString.decodeBase64(text);
        if (raw == null || raw.size() < 18 || (raw.size() - 2) % 16 != 0
                || raw.getByte(0) != (byte) (VERSION >>> 8) || raw.getByte(1) != (byte) VERSION)
            throw new IOException("夸克离线响应格式不匹配");
        return new String(transform(Cipher.DECRYPT_MODE, raw.toByteArray(), 2), StandardCharsets.UTF_8);
    }

    private static byte[] transform(int operation, byte[] input, int offset) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
            cipher.init(operation, new SecretKeySpec(FORMAT_KEY, "AES"), new IvParameterSpec(FORMAT_KEY));
            return cipher.doFinal(input, offset, input.length - offset);
        } catch (GeneralSecurityException error) {
            throw new IOException("无法处理夸克离线数据");
        }
    }

    static JSONObject parseBody(String uri) throws JSONException {
        JSONObject request = new JSONObject().put("method", "").put("body", "").put("is_multipart", false);
        return new JSONObject().put("url", uri).put("fid", "").put("title", "").put("parse_mode", 0)
                .put("cookie", "").put("referer", "").put("page_url", "").put("entry", "download")
                .put("req_info", request).put("conflict_mode", 4).put("auto_download", false)
                .put("support_v2_play", true);
    }

    static JSONObject submitBody(JSONObject parsed) throws JSONException, IOException {
        Object token = parsed.opt("token");
        if (!parsed.optBoolean("finished") || !(token instanceof String) || ((String) token).trim().isEmpty())
            throw new IOException("夸克没有返回解析结果");
        JSONArray files = parsed.getJSONArray("files");
        Set<Integer> numbers = new LinkedHashSet<>();
        for (int i = 0; i < files.length(); i++) {
            // A folder may expose several file numbers. Never substitute the array index.
            String field = String.valueOf(files.getJSONObject(i).get("file_no"));
            for (String part : field.split(",", -1)) {
                String id = part.trim();
                if (!id.matches("[0-9]{1,10}") || Long.parseLong(id) > Integer.MAX_VALUE)
                    throw new IOException("夸克返回的文件编号无效");
                numbers.add(Integer.parseInt(id));
            }
        }
        if (numbers.isEmpty()) throw new IOException("夸克没有返回文件");
        return new JSONObject().put("token", token).put("entry", "download").put("parse_mode", 0)
                .put("pdir_fid", "0").put("auto_select", false).put("selected_files", new JSONArray(numbers))
                .put("title", "");
    }
}
