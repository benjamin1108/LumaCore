package dev.luma.tv.drive;

import static org.junit.Assert.*;

import dev.luma.tv.drive.DriveTransfer.Receipt;
import dev.luma.tv.drive.DriveTransfer.Rejected;
import dev.luma.tv.drive.DriveTransfer.Resource;
import dev.luma.tv.drive.DriveTransfer.State;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;

public class DriveTransferTest {
    private static final String MAGNET = "magnet:?xt=urn:btih:0000000000000000000000000000000000000001&dn=Sample";
    private static final String SHARE = "https://pan.quark.cn/s/sample?pwd=ab12";
    private final List<Request> requests = new ArrayList<>();

    private DriveTransfer drive(boolean thunder, String... replies) {
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request request = chain.request();
            assertEquals(thunder ? "api-pan.xunlei.com" : "drive.quark.cn", request.url().host());
            assertTrue(request.url().isHttps());
            assertTrue(requests.size() < replies.length);
            String reply = replies[requests.size()];
            requests.add(request);
            if (reply == null) throw new IOException("reply lost");
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(ResponseBody.create(MediaType.parse("application/json"), reply)).build();
        }).build();
        return new DriveTransfer(client, thunder);
    }

    private JSONObject payload(int index) throws IOException, org.json.JSONException {
        Buffer buffer = new Buffer();
        requests.get(index).body().writeTo(buffer);
        return new JSONObject(buffer.readUtf8());
    }

    @Test public void validatesLinkBeforeChoosingProvider() {
        assertNull(Resource.parse("https://pan.quark.cn.example.org/s/test"));
        assertNull(Resource.parse("https://user@pan.quark.cn/s/test"));
        assertNull(Resource.parse("https://pan.quark.cn/s/test#/list/share/subfolder"));
        assertNull(Resource.parse("http://pan.quark.cn/s/test"));
        assertNull(Resource.parse("https://www.bugutv.vip/42.html"));
        assertNull(Resource.parse("magnet:?xt=urn:btih:123"));
        assertEquals(Resource.parse(MAGNET).id, Resource.parse(MAGNET + "&tr=sample").id);
        assertEquals(Resource.parse(SHARE).id, Resource.parse(SHARE).withCode("new").id);
    }

    @Test public void checksOnlyTheSubmittedThunderTask() throws Exception {
        DriveTransfer transfer = drive(true, "{\"task\":{\"id\":\"task1\",\"phase\":\"PHASE_TYPE_PENDING\"}}",
                "{\"tasks\":[{\"id\":\"other\",\"phase\":\"PHASE_TYPE_COMPLETE\"}]}",
                "{\"tasks\":[{\"id\":\"task1\",\"phase\":\"PHASE_TYPE_RUNNING\"}]}",
                "{\"tasks\":[{\"id\":\"task1\",\"phase\":\"PHASE_TYPE_COMPLETE\"}]}",
                "{\"tasks\":[{\"id\":\"task1\",\"phase\":\"PHASE_TYPE_ERROR\"}]}");
        Receipt task = transfer.submit(Resource.parse(MAGNET));
        assertEquals(State.SUBMITTED, task.state);
        assertEquals("/drive/v1/files", requests.get(0).url().encodedPath());
        assertEquals("UPLOAD_TYPE_URL", payload(0).getString("upload_type"));
        assertEquals(MAGNET, payload(0).getJSONObject("url").getString("url"));
        assertEquals("", payload(0).getString("parent_id"));
        assertEquals(State.UNKNOWN, transfer.check(task.id).state);
        assertEquals("/drive/v1/tasks", requests.get(1).url().encodedPath());
        assertEquals(State.SUBMITTED, transfer.check(task.id).state);
        assertEquals(State.COMPLETE, transfer.check(task.id).state);
        assertEquals(State.FAILED, transfer.check(task.id).state);
    }

    @Test public void savesEntireQuarkShareAndChecksReceipt() throws Exception {
        DriveTransfer transfer = drive(false, "{\"code\":0,\"data\":{\"stoken\":\"sample\"}}",
                detail("file", "a"), detail("folder", "b"), "{\"code\":0,\"data\":{\"task_id\":\"q1\"}}",
                "{\"code\":0,\"data\":{\"status\":2,\"task_id\":\"q1\"}}");
        Receipt task = transfer.submit(Resource.parse(SHARE));
        assertEquals(State.SUBMITTED, task.state);
        assertEquals("ab12", payload(0).getString("passcode"));
        assertEquals("2", requests.get(2).url().queryParameter("_page"));
        assertEquals("/1/clouddrive/share/sharepage/save", requests.get(3).url().encodedPath());
        assertEquals("[\"file\",\"folder\"]", payload(3).getJSONArray("fid_list").toString());
        assertEquals("[\"a\",\"b\"]", payload(3).getJSONArray("fid_token_list").toString());
        assertEquals("0", payload(3).getString("to_pdir_fid"));
        assertEquals(State.COMPLETE, transfer.check(task.id).state);
        assertEquals("q1", requests.get(4).url().queryParameter("task_id"));
    }

    private String detail(String fid, String token) {
        return "{\"code\":0,\"data\":{\"list\":[{\"fid\":\"" + fid + "\",\"share_fid_token\":\"" + token
                + "\"}]},\"metadata\":{\"_total\":2}}";
    }

    @Test public void refusesDuplicatePageBeforeSaving() {
        DriveTransfer transfer = drive(false, "{\"code\":0,\"data\":{\"stoken\":\"sample\"}}",
                detail("file", "a"), detail("file", "a"));
        assertThrows(Rejected.class, () -> transfer.submit(Resource.parse(SHARE)));
        assertEquals(3, requests.size());
    }

    @Test public void distinguishesExpiredLoginFromWrongPasscode() {
        DriveTransfer transfer = drive(false, "{\"code\":31001}", "{\"code\":41001}");
        assertTrue(assertThrows(Rejected.class, () -> transfer.submit(Resource.parse(SHARE))).login);
        assertTrue(assertThrows(Rejected.class, () -> transfer.submit(Resource.parse(SHARE))).needsCode);
        assertEquals(2, requests.size());
    }

    @Test public void lostWriteResponseIsNotAnInvitationToResubmit() {
        DriveTransfer transfer = drive(true, (String) null);
        IOException error = assertThrows(IOException.class, () -> transfer.submit(Resource.parse(MAGNET)));
        assertFalse(error instanceof Rejected);
        assertEquals(1, requests.size());
    }
}
