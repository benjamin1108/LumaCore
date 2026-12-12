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
            Response.Builder response = new Response.Builder().request(request)
                    .protocol(Protocol.HTTP_1_1).code(200).message("OK");
            if (reply.startsWith("wg:")) {
                response.header("X-U-Content-Encoding", "wg");
                reply = reply.substring(3);
            }
            return response.body(ResponseBody.create(MediaType.parse("application/json"), reply)).build();
        }).build();
        return new DriveTransfer(client, thunder);
    }

    private JSONObject payload(int index) throws IOException, org.json.JSONException {
        Buffer buffer = new Buffer();
        requests.get(index).body().writeTo(buffer);
        String text = buffer.readUtf8();
        return new JSONObject("wg".equals(requests.get(index).header("X-U-Content-Encoding"))
                ? QuarkOffline.decode(text) : text);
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

    private static final String PARSED = "{\"code\":0,\"status\":200,\"data\":{\"token\":\"fixture-token\","
            + "\"finished\":true,\"files\":[{\"file_no\":0},{\"file_no\":\"7,12,7\"}]}}";

    @Test public void quarkOfflineWireFormatChecksTheVersion() throws Exception {
        assertEquals("NxTFGiL/qySwJSpexPNDuS1r", QuarkOffline.encode("hello"));
        assertEquals("三体 + 4K", QuarkOffline.decode(QuarkOffline.encode("三体 + 4K")));
        assertThrows(IOException.class, () -> QuarkOffline.decode("AATFGiL/qySwJSpexPNDuS1r"));
        assertThrows(IOException.class, () -> QuarkOffline.decode("wrong"));
    }

    @Test public void sameMagnetCanGoExclusivelyToQuark() throws Exception {
        DriveTransfer transfer = drive(false, "wg:" + QuarkOffline.encode(PARSED),
                "{\"code\":0,\"data\":{\"task_id\":\"cloud1\"}}",
                "{\"task_id\":\"cloud1\",\"status\":1}", "{\"code\":0,\"data\":{\"task_id\":\"cloud1\",\"status\":2}}");
        Receipt receipt = transfer.submit(Resource.parse(MAGNET));
        assertEquals(State.SUBMITTED, receipt.state);
        assertEquals("cloud1", receipt.id);
        assertEquals(2, requests.size());
        assertEquals("/1/clouddrive/offline/download/parse", requests.get(0).url().encodedPath());
        assertEquals("2", requests.get(0).url().queryParameter("api_ver"));
        assertEquals("wg", requests.get(0).header("X-U-Content-Encoding"));
        assertEquals(MAGNET, payload(0).getString("url"));
        assertFalse(payload(0).getBoolean("auto_download"));
        assertEquals("/1/clouddrive/offline/download/submit", requests.get(1).url().encodedPath());
        assertEquals("fixture-token", payload(1).getString("token"));
        assertEquals("[0,7,12]", payload(1).getJSONArray("selected_files").toString());
        assertEquals("0", payload(1).getString("pdir_fid"));
        assertEquals(State.SUBMITTED, transfer.check(receipt.id).state);
        assertEquals(State.COMPLETE, transfer.check(receipt.id).state);
        assertEquals("cloud1", requests.get(2).url().queryParameter("task_id"));
    }

    @Test public void refusesIncompleteManifestWithoutCreatingTasks() {
        for (String broken : new String[]{PARSED.replace("7,12,7", "7,,4"), PARSED.replace("fixture-token", ""),
                PARSED.replace("file_no", "index"), PARSED.replace("7,12,7", "4294967297"), "{\"code\":0}"}) {
            requests.clear();
            DriveTransfer transfer = drive(false, broken);
            assertThrows(Rejected.class, () -> transfer.submit(Resource.parse(MAGNET)));
            assertEquals(1, requests.size());
        }
        requests.clear();
        assertThrows(Rejected.class, () -> drive(true).submit(Resource.parse(SHARE)));
        assertTrue(requests.isEmpty());
    }

    @Test public void checksPendingParseAndNeverRepostsAnUncertainWrite() {
        DriveTransfer transfer = drive(false, "{\"code\":0,\"data\":{\"finished\":false}}", PARSED, null);
        IOException failure = assertThrows(IOException.class, () -> transfer.submit(Resource.parse(MAGNET)));
        assertFalse(failure instanceof Rejected);
        assertEquals(3, requests.size());
        assertEquals(requests.get(0).url(), requests.get(1).url());
    }

    @Test public void expiredAndFailedQuarkTasksAreNotSuccess() throws Exception {
        DriveTransfer transfer = drive(false, "{\"code\":31004}",
                "{\"code\":0,\"data\":{\"task_id\":\"other\",\"status\":2}}",
                "{\"task_id\":\"same\",\"status\":3}", "{\"task_id\":\"same\",\"status\":4}");
        assertTrue(assertThrows(Rejected.class, () -> transfer.submit(Resource.parse(MAGNET))).login);
        assertThrows(IOException.class, () -> transfer.check("same"));
        assertEquals(State.FAILED, transfer.check("same").state);
        assertEquals(State.FAILED, transfer.check("same").state);
    }
}
