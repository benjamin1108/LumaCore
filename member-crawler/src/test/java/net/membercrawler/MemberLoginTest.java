package net.membercrawler;

import net.membercrawler.MemberSite.Source;
import net.membercrawler.SiteHttpClientTest.Queue;
import net.membercrawler.SiteHttpClientTest.Stub;
import org.junit.Test;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class MemberLoginTest {
    private static final String JY_FORM = "<form id=loginForm><input name=username><input type=password name=password></form>"
            + "<script>const url='https://www.jyhui.net/wp-admin/admin-ajax.php';"
            + "handleAuth('loginForm', 'ajax_login_action', 'submitBtn', 'authError');</script>";
    private static final String BG_FORM = "<form id=loginform method=post action='/wp-login.php'>"
            + "<input name=log><input type=password name=pwd></form>";
    private static final String JY_LIST = "<div id=movie-grid><div class=movie-card>"
            + "<a href=/movie/1>First</a></div></div>";
    private static final String BG_LIST = "<div class=archive><div class=posts-wrapper><article class=post-grid>"
            + "<h2 class=entry-title><a href='/2.html'>Second</a></h2></article></div></div>";

    private static Stub page(String text) throws Exception {
        Stub stub = new Stub(200);
        stub.body = text.getBytes(StandardCharsets.UTF_8);
        return stub;
    }

    private static void signIn(Source source, Queue queue) throws IOException {
        signIn(source, queue, new LoginDiagnostic());
    }

    private static void signIn(Source source, Queue queue, LoginDiagnostic diagnostic) throws IOException {
        SiteHttpClient.CookieProvider jar = new SiteHttpClient.CookieProvider() {
            private String cookie;
            public String cookieFor(URI uri) {
                assertEquals(source.host, uri.getHost());
                assertFalse(uri.toString().contains("fixture"));
                return cookie;
            }
            public void acceptCookie(URI uri, String value) { cookie = value.split(";", 2)[0]; }
        };
        SiteHttpClient client = new SiteHttpClient(source.host, jar, "test", 0, 100, 100, 4096, queue);
        MemberLogin.verify(source, client, "fixture@local", "a +&=", diagnostic);
    }

    @Test public void jyRequiresPositiveResponseAndMemberListing() throws Exception {
        Stub receipt = page("{\"success\":true}");
        receipt.header("Set-Cookie", "wordpress_logged_in_fixture=fake; Path=/");
        Stub list = page(JY_LIST);
        signIn(Source.JYHUI, new Queue(page(JY_FORM), receipt, list));
        assertEquals("POST", receipt.getRequestMethod());
        assertEquals("username=fixture%40local&password=a+%2B%26%3D&action=ajax_login_action",
                receipt.output.toString("UTF-8"));
        assertEquals("wordpress_logged_in_fixture=fake", list.getRequestProperty("Cookie"));
        assertEquals("GET", list.getRequestMethod());
        assertThrows(MemberLogin.Rejected.class, () -> signIn(Source.JYHUI,
                new Queue(page(JY_FORM), receipt, page("<form id=join-form>"))));
        assertThrows(MemberLogin.Rejected.class, () -> signIn(Source.JYHUI,
                new Queue(page(JY_FORM), page("{\"success\":false}"))));
    }

    @Test public void buguUsesSessionAndNeverRepostsOnRedirect() throws Exception {
        Stub form = page(BG_FORM);
        form.header("Set-Cookie", "wordpress_test_cookie=test; Path=/");
        Stub receipt = new Stub(302);
        receipt.header("Location", "/");
        receipt.header("Set-Cookie", "wordpress_logged_in_fixture=fake; Path=/");
        Stub home = page("Welcome");
        signIn(Source.BUGUTV, new Queue(form, receipt, home, page(BG_LIST)));
        assertEquals("wordpress_test_cookie=test", receipt.getRequestProperty("Cookie"));
        assertTrue(receipt.output.toString("UTF-8").startsWith("log=fixture%40local&pwd=a+%2B%26%3D&"));
        assertEquals("GET", home.getRequestMethod());
        assertEquals(0, home.output.size());
        for (int status : new int[]{307, 308}) {
            Stub redirect = new Stub(status);
            redirect.header("Location", "/new");
            assertThrows(IOException.class, () -> signIn(Source.BUGUTV, new Queue(page(BG_FORM), redirect)));
        }
    }

    @Test public void unrecognizedAndChallengeFormsDoNotSubmit() throws Exception {
        for (String html : new String[]{
                BG_FORM.replace("/wp-login.php", "https://outside.invalid/wp-login.php"),
                BG_FORM.replace("</form>", "<input name=otp></form>"),
                BG_FORM.replace("</form>", "<div class=g-recaptcha></div></form>"),
                "<form>unknown</form>"}) {
            Queue queue = new Queue(page(html));
            assertThrows(MemberLogin.Rejected.class, () -> signIn(Source.BUGUTV, queue));
            assertEquals(1, queue.calls);
        }
        assertThrows(MemberLogin.Rejected.class, () -> signIn(Source.BUGUTV,
                new Queue(page(BG_FORM), page("200 without session"))));
    }

    @Test public void renewOnlyOnExplicitExpiryAndOnlyOnce() throws Exception {
        AtomicInteger renewed = new AtomicInteger();
        assertEquals("ok", MemberLogin.read(() -> {
            if (renewed.get() == 0) throw new MemberSite.LoginRequired();
            return "ok";
        }, renewed::incrementAndGet));
        assertEquals(1, renewed.get());
        assertThrows(MemberSite.LoginRequired.class, () -> MemberLogin.read(
                () -> { throw new MemberSite.LoginRequired(); }, renewed::incrementAndGet));
        assertEquals(2, renewed.get());
        assertThrows(IOException.class, () -> MemberLogin.read(
                () -> { throw new IOException("temporary failure"); }, renewed::incrementAndGet));
        assertEquals(2, renewed.get());
        for (int status : new int[]{403, 429, 503}) {
            Stub denied = new Stub(status);
            Queue queue = new Queue(denied);
            assertThrows(SiteHttpClient.HttpStatusException.class, () -> MemberLogin.read(
                    () -> { signIn(Source.JYHUI, queue); return ""; }, renewed::incrementAndGet));
            assertEquals(2, renewed.get());
        }
    }

    private static String failure(Stub... responses) {
        LoginDiagnostic diagnostic = new LoginDiagnostic();
        IOException failure = assertThrows(IOException.class,
                () -> signIn(Source.BUGUTV, new Queue(responses), diagnostic));
        return diagnostic.describe(failure);
    }

    @Test public void diagnosticsSeparateLoginFromReadingTheCatalog() throws Exception {
        assertTrue(failure(new Stub(403)).endsWith("FORM-HTTP403"));
        assertTrue(failure(page(BG_FORM), new Stub(429)).endsWith("POST-HTTP429"));
        assertTrue(failure(page("<form>unknown</form>")).endsWith("FORM-FORM_CHANGED"));
        assertTrue(failure(page(BG_FORM.replace("</form>", "<input name=otp></form>")))
                .endsWith("FORM-CHALLENGE"));
        assertTrue(failure(page(BG_FORM), page("<div id=login_error>Cookie disabled</div>"))
                .endsWith("SESSION-SESSION_TEST"));
        assertTrue(failure(page(BG_FORM), page("no session")).endsWith("SESSION-NO_SESSION"));
        Stub signedIn = page("ok");
        signedIn.header("Set-Cookie", "wordpress_logged_in_fixture=fake; Path=/");
        assertTrue(failure(page(BG_FORM), signedIn, new Stub(503)).endsWith("LIST-HTTP503"));
        assertTrue(failure(page(BG_FORM), signedIn, page("<form id=loginform>"))
                .endsWith("PARSE-MEMBERSHIP"));
        assertTrue(failure(page(BG_FORM), signedIn, page("unknown")).endsWith("PARSE-UNREADABLE"));
    }

    @Test public void diagnosticsNeverEchoServerTextOrExceptionMessage() throws Exception {
        String secret = "fixture@local a +&= https://test.invalid/private?token=sample Cookie: sample";
        assertEquals("登录被拒绝，请检查账号或密码 · SESSION-REJECTED",
                failure(page(BG_FORM), page("<div id=login_error>" + secret + "</div>")));
        LoginDiagnostic diagnostic = new LoginDiagnostic();
        diagnostic.stage = LoginDiagnostic.Stage.RETRY;
        assertEquals("无法解析站点 · RETRY-DNS", diagnostic.describe(new java.net.UnknownHostException(secret)));
        assertEquals("安全连接失败 · RETRY-TLS", diagnostic.describe(new javax.net.ssl.SSLException(secret)));
        assertEquals("连接超时 · RETRY-TIMEOUT", diagnostic.describe(new java.net.SocketTimeoutException(secret)));
        assertEquals("无法读取站点 · RETRY-IO", diagnostic.describe(new IOException(secret)));
        diagnostic.stage = LoginDiagnostic.Stage.SAVE;
        assertEquals("无法读写本机账号 · SAVE-STORAGE", diagnostic.describe(new IllegalArgumentException(secret)));
    }
}
