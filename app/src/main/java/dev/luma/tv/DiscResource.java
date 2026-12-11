package dev.luma.tv;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.CancellationSignal;
import dev.luma.tv.drive.QuarkDrive;
import dev.luma.tv.drive.XunleiAuth;
import dev.luma.tv.drive.XunleiCatalog;
import java.io.Closeable;
import java.io.EOFException;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Seekable original bytes. Never substitutes a cloud transcode for a disc or playlist. */
final class DiscResource implements DiscImage.Reader, Closeable {
    private final long length;
    private final CancellationSignal cancel;
    private AssetFileDescriptor asset;
    private FileInputStream local;
    private long localStart;
    private OkHttpClient http;
    private String url, userAgent;
    private Response response;
    private InputStream body;
    private long cursor = -1, limit;
    private final int readAhead;

    DiscResource(Context context, String mode, FolderMediaHelper.SiblingItem file,
                 CancellationSignal cancel, boolean playing) throws IOException {
        this.cancel = cancel;
        this.readAhead = playing ? 8 * 1024 * 1024 : 32 * 1024;
        long size = file.size;
        Uri uri = Uri.parse(file.directUri);
        if ("content".equals(uri.getScheme())) {
            asset = context.getContentResolver().openAssetFileDescriptor(uri, "r", cancel);
            if (asset == null) throw new IOException("无法读取授权目录中的光盘文件");
            try {
                local = asset.createInputStream();
                localStart = asset.getStartOffset();
                if (size <= 0) size = asset.getLength();
                if (size <= 0 && localStart == 0) size = asset.getParcelFileDescriptor().getStatSize();
            } catch (IOException e) { asset.close(); throw e; }
        } else if ("file".equals(uri.getScheme())) {
            local = new FileInputStream(uri.getPath());
            size = local.getChannel().size();
        } else {
            userAgent = "LumaCore/1.0";
            if (CoreBridge.DRIVE_XUNLEI.equals(mode)) {
                XunleiCatalog catalog = XunleiAuth.restoreCatalog(context);
                if (catalog == null) throw new IOException("迅雷云盘未登录");
                url = catalog.originalFileUrl(file.id, file.space);
                userAgent = XunleiAuth.DOWNLOAD_USER_AGENT;
            } else if (CoreBridge.DRIVE_QUARK.equals(mode)) {
                url = QuarkDrive.resolveOriginalUrl(context, file.id);
                userAgent = QuarkDrive.USER_AGENT;
            } else if ("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())) {
                url = uri.toString();
            } else throw new IOException("此来源无法随机读取光盘文件");
            http = MediaHttp.create(context, mode);
        }
        length = size;
        if (size <= 0) { close(); throw new IOException("无法确定光盘文件的长度"); }
    }
    @Override public long size() { return length; }
    @Override public byte[] read(long offset, int length) throws IOException {
        if (length < 0 || length > 8 * 1024 * 1024) throw new IOException("光盘元数据过大");
        byte[] data = new byte[length];
        readFully(offset, data, 0, length);
        return data;
    }

    void readFully(long offset, byte[] target, int start, int count) throws IOException {
        if (cancel != null) cancel.throwIfCanceled();
        if (offset < 0 || offset > length - count) throw new EOFException("光盘文件已截断");
        if (local != null) {
            FileChannel channel = local.getChannel();
            ByteBuffer out = ByteBuffer.wrap(target, start, count);
            while (out.hasRemaining()) {
                int n = channel.read(out, localStart + offset);
                if (n <= 0) throw new EOFException();
                offset += n;
            }
            return;
        }
        while (count > 0) {
            if (offset != cursor || offset >= limit || body == null) openHttp(offset, count);
            int n = body.read(target, start, (int) Math.min(count, limit - offset));
            if (n < 0) throw new EOFException("网盘返回了不完整的光盘数据");
            offset += n;
            cursor += n;
            start += n;
            count -= n;
        }
    }

    private void openHttp(long offset, int count) throws IOException {
        closeResponse();
        long end = offset + Math.min(length - offset, Math.max(readAhead, count)) - 1;
        Request req = new Request.Builder().url(url).header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity").header("Range", "bytes=" + offset + "-" + end).build();
        response = http.newCall(req).execute();
        String expected = "bytes " + offset + "-" + end + "/" + length;
        boolean full = response.code() == 200 && offset == 0 && end == length - 1;
        if ((!full && (response.code() != 206 || !expected.equalsIgnoreCase(response.header("Content-Range"))))
                || response.body() == null) {
            int code = response.code();
            closeResponse();
            throw new IOException("来源未提供所需的光盘字节范围 (HTTP " + code + ")");
        }
        body = response.body().byteStream();
        cursor = offset;
        limit = end + 1;
    }
    private void closeResponse() {
        if (response != null) response.close();
        response = null;
        body = null;
    }
    @Override public void close() throws IOException {
        closeResponse();
        try { if (local != null) local.close(); }
        finally { if (asset != null) asset.close(); }
    }
}
