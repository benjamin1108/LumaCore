package net.membercrawler;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLException;

/** Whitelist only. Exception text, response text and connection details are never included. */
public final class LoginDiagnostic {
    public enum Stage { LOCAL, FORM, POST, SESSION, LIST, PARSE, RETRY, SAVE }
    public enum Reason {
        FORM_CHANGED("登录表单有变化"), CHALLENGE("站点要求额外验证"), REJECTED("登录被拒绝，请检查账号或密码"),
        NO_SESSION("未取得有效登录状态"), SESSION_TEST("站点未能建立会话"),
        MEMBERSHIP("站点仍要求登录"), UNREADABLE("无法识别影片列表"), REDIRECT("站点跳转异常"),
        DNS("无法解析站点"), TLS("安全连接失败"), TIMEOUT("连接超时"), CONNECT("无法连接站点"),
        IO("无法读取站点"), STORAGE("无法读写本机账号"), INVALID("站点响应异常");
        final String label;
        Reason(String label) { this.label = label; }
    }

    public Stage stage = Stage.LOCAL;

    public String describe(Exception failure) {
        String prefix = stage.name() + "-";
        if (failure instanceof SiteHttpClient.HttpStatusException) {
            int status = ((SiteHttpClient.HttpStatusException) failure).status;
            if (status >= 100 && status <= 599) {
                String label = status == 429 || status == 503 ? "站点繁忙，请稍后重试"
                        : status == 403 ? "站点拒绝访问" : status == 401 ? "站点要求验证身份" : "站点响应异常";
                return label + " · " + prefix + "HTTP" + status;
            }
        }
        Reason reason;
        if (failure instanceof MemberLogin.Rejected) reason = ((MemberLogin.Rejected) failure).reason;
        else if (failure instanceof MemberSite.LoginRequired) reason = Reason.MEMBERSHIP;
        else if (failure instanceof SiteHttpClient.RedirectException) reason = Reason.REDIRECT;
        else if (failure instanceof UnknownHostException) reason = Reason.DNS;
        else if (failure instanceof SSLException) reason = Reason.TLS;
        else if (failure instanceof SocketTimeoutException) reason = Reason.TIMEOUT;
        else if (failure instanceof ConnectException) reason = Reason.CONNECT;
        else if (stage == Stage.SAVE || stage == Stage.LOCAL) reason = Reason.STORAGE;
        else if (stage == Stage.PARSE) reason = Reason.UNREADABLE;
        else if (failure instanceof java.io.IOException) reason = Reason.IO;
        else reason = Reason.INVALID;
        return reason.label + " · " + prefix + reason.name();
    }
}
