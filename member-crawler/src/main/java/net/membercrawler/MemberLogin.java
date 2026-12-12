package net.membercrawler;

import net.membercrawler.MemberSite.Source;
import net.membercrawler.LoginDiagnostic.Stage;
import net.membercrawler.LoginDiagnostic.Reason;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Pattern;

/** The two supported first-party forms. No script execution or user-supplied destinations. */
public final class MemberLogin {
    private MemberLogin() {}

    public static final class Rejected extends IOException {
        private static final long serialVersionUID = 1L;
        public final Reason reason;
        private Rejected(Reason reason) { super(reason.label); this.reason = reason; }
    }

    private static final Pattern JY_ACTION = Pattern.compile(
            "handleAuth\\(\\s*['\"]loginForm['\"]\\s*,\\s*['\"]ajax_login_action['\"]");
    private static final Pattern SUCCESS = Pattern.compile("^\\s*\\{\\s*\"success\"\\s*:\\s*true\\s*[,}]");

    public interface Load<T> { T get() throws IOException; }
    public interface Renew { void verify() throws IOException; }

    public static boolean expired(IOException failure) {
        return failure instanceof MemberSite.LoginRequired || failure instanceof SiteHttpClient.HttpStatusException
                && ((SiteHttpClient.HttpStatusException) failure).status == 401;
    }

    /** Only retry an idempotent list/detail read, at most once, after explicit expiry. */
    public static <T> T read(Load<T> load, Renew renew) throws IOException {
        try {
            return load.get();
        } catch (IOException failure) {
            if (!expired(failure)) throw failure;
            renew.verify();
            return load.get();
        }
    }

    /** Called with a fresh private cookie jar, never a previous account's session. */
    public static void verify(Source site, SiteHttpClient client, String account, String password) throws IOException {
        verify(site, client, account, password, new LoginDiagnostic());
    }

    public static void verify(Source site, SiteHttpClient client, String account, String password,
                              LoginDiagnostic diagnostic) throws IOException {
        diagnostic.stage = Stage.FORM;
        boolean jy = site == Source.JYHUI;
        URI origin = URI.create("https://" + site.host + "/");
        URI page = origin.resolve(jy ? "login-gate/" : "wp-login.php");
        URI action = jy ? origin.resolve("wp-admin/admin-ajax.php") : page;
        SiteHttpClient.Response response = client.get(page);
        if (!page.equals(response.uri)) throw new Rejected(Reason.REDIRECT);
        Document doc = Jsoup.parse(new ByteArrayInputStream(response.body), null, page.toString());
        Element form = doc.selectFirst(jy ? "form#loginForm" : "form#loginform");
        if (needsChallenge(form == null ? doc : form)) throw new Rejected(Reason.CHALLENGE);
        if (form == null) throw new Rejected(Reason.FORM_CHANGED);
        String body;
        if (jy) {
            String html = new String(response.body, StandardCharsets.UTF_8);
            if (!html.contains(action.toString()) || !JY_ACTION.matcher(html).find()
                    || form.selectFirst("input[name=username]") == null
                    || form.selectFirst("input[type=password][name=password]") == null) throw new Rejected(Reason.FORM_CHANGED);
            body = "username=" + encode(account) + "&password=" + encode(password) + "&action=ajax_login_action";
        } else {
            if (!"post".equalsIgnoreCase(form.attr("method")) || !action.toString().equals(form.absUrl("action"))
                    || form.selectFirst("input[name=log]") == null
                    || form.selectFirst("input[type=password][name=pwd]") == null) throw new Rejected(Reason.FORM_CHANGED);
            body = "log=" + encode(account) + "&pwd=" + encode(password)
                    + "&rememberme=forever&wp-submit=" + encode("登录")
                    + "&redirect_to=" + encode(origin.toString()) + "&testcookie=1";
        }
        diagnostic.stage = Stage.POST;
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        try {
            response = client.signIn(action, page, data);
        } finally {
            Arrays.fill(data, (byte) 0);
        }
        String result = new String(response.body, StandardCharsets.UTF_8);
        if (jy && !SUCCESS.matcher(result).find()) {
            throw new Rejected(result.matches("(?s)\\s*\\{\\s*\"success\"\\s*:\\s*false.*") ? Reason.REJECTED : Reason.INVALID);
        }
        diagnostic.stage = Stage.SESSION;
        if (!client.hasMemberCookie(URI.create(site.firstPage))) {
            Document reply = Jsoup.parse(result);
            if (needsChallenge(reply)) throw new Rejected(Reason.CHALLENGE);
            Element error = reply.selectFirst("#login_error");
            if (error == null) throw new Rejected(Reason.NO_SESSION);
            String message = error.text().toLowerCase(java.util.Locale.ROOT);
            if (message.contains("cookie") && (message.contains("disabled") || message.contains("blocked")
                    || message.contains("not supported") || message.contains("浏览器") || message.contains("禁用"))) {
                throw new Rejected(Reason.SESSION_TEST);
            }
            throw new Rejected(Reason.REJECTED);
        }
        // A successful HTTP status alone (or a test cookie) is insufficient.
        diagnostic.stage = Stage.LIST;
        SiteHttpClient.Response listing = client.get(URI.create(site.firstPage));
        diagnostic.stage = Stage.PARSE;
        try {
            new MemberSite(site, client).readList(Jsoup.parse(new ByteArrayInputStream(listing.body),
                    null, listing.uri.toString()));
        } catch (MemberSite.LoginRequired denied) {
            throw new Rejected(Reason.MEMBERSHIP);
        }
    }

    private static String encode(String field) throws IOException {
        return URLEncoder.encode(field, "UTF-8");
    }

    private static boolean needsChallenge(Element form) {
        return form.selectFirst("[name*=captcha], [id*=captcha], [class*=captcha], [name*=otp], "
                + "[name*=turnstile], [class*=turnstile], input[autocomplete=one-time-code]") != null;
    }
}
