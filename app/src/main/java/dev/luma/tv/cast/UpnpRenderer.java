package dev.luma.tv.cast;

import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;
import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.IOException;
import java.io.StringReader;
import java.net.URLDecoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** UPnP AV MediaRenderer:1 with AVTransport, RenderingControl and ConnectionManager services. */
final class UpnpRenderer implements CastSession.Listener {
    static final String SERVER =
            "Android/" + Build.VERSION.RELEASE + " UPnP/1.0 LumaTV/1.0";
    static final String DEVICE = "urn:schemas-upnp-org:device:MediaRenderer:1";
    static final String AVT = "urn:schemas-upnp-org:service:AVTransport:1";
    static final String RCS = "urn:schemas-upnp-org:service:RenderingControl:1";
    static final String CMS = "urn:schemas-upnp-org:service:ConnectionManager:1";
    static final String[] SERVICES = {AVT, RCS, CMS};
    private static final String[] NAMES = {"AVTransport", "RenderingControl", "ConnectionManager"};
    private static final String SOAP = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final Pattern TIME =
            Pattern.compile("(\\d+):(\\d{1,2}):(\\d{1,2})(?:\\.(\\d+)(?:/(\\d+))?)?");
    private static final Pattern CALLBACK = Pattern.compile("<([^>]+)>");
    private static final MediaType XML = MediaType.parse("text/xml; charset=\"utf-8\"");
    private static final String SINK_PROTOCOLS = TextUtils.join(",", new String[] {
            "http-get:*:video/mp4:*", "http-get:*:video/x-matroska:*", "http-get:*:video/webm:*",
            "http-get:*:video/quicktime:*", "http-get:*:video/x-msvideo:*", "http-get:*:video/avi:*",
            "http-get:*:video/mpeg:*", "http-get:*:video/mp2t:*", "http-get:*:video/vnd.dlna.mpeg-tts:*",
            "http-get:*:video/x-flv:*", "http-get:*:video/3gpp:*", "http-get:*:video/x-ms-wmv:*",
            "http-get:*:application/vnd.apple.mpegurl:*", "http-get:*:application/x-mpegurl:*",
            "http-get:*:application/dash+xml:*", "http-get:*:audio/mpeg:*", "http-get:*:audio/mp4:*",
            "http-get:*:audio/aac:*", "http-get:*:audio/flac:*", "http-get:*:audio/x-flac:*",
            "http-get:*:audio/wav:*", "http-get:*:audio/ogg:*", "http-get:*:video/*:*",
            "http-get:*:audio/*:*", "http-get:*:*:*"});

    interface Volume {
        int get();

        void set(int percent);

        boolean muted();

        void mute(boolean on);
    }

    private static final class Subscription {
        final int service;
        final List<String> callbacks;
        volatile long expires;
        int seq;

        Subscription(int service, List<String> callbacks, long expires) {
            this.service = service;
            this.callbacks = callbacks;
            this.expires = expires;
        }
    }

    private static final class Fault extends Exception {
        final int code;

        Fault(int code, String text) {
            super(text);
            this.code = code;
        }
    }

    private final String uuid, name;
    private final Volume volume;
    private final CastSession session = CastSession.get();
    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();
    private final ExecutorService events = Executors.newSingleThreadExecutor();
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS).readTimeout(3, TimeUnit.SECONDS)
            .followRedirects(false).build();
    private String lastAvtEvent = "";

    UpnpRenderer(String uuid, String name, Volume volume) {
        this.uuid = uuid;
        this.name = name;
        this.volume = volume;
        session.addListener(this);
    }

    String uuid() {
        return uuid;
    }

    void close() {
        session.removeListener(this);
        subscriptions.clear();
        events.shutdownNow();
    }

    // ---------------------------------------------------------------- HTTP routing

    MiniHttp.Response handle(MiniHttp.Request r) throws IOException {
        String p = r.path;
        if ("GET".equals(r.method) || "HEAD".equals(r.method)) {
            if ("/description.xml".equals(p)) return MiniHttp.Response.xml(200, "OK", description());
            for (int i = 0; i < NAMES.length; i++)
                if (("/scpd/" + NAMES[i] + ".xml").equals(p))
                    return MiniHttp.Response.xml(200, "OK", scpd(i));
            return null;
        }
        int service = -1;
        for (int i = 0; i < NAMES.length; i++)
            if (p.equals("/control/" + NAMES[i]) || p.equals("/event/" + NAMES[i])) service = i;
        if (service < 0) return null;
        boolean control = p.startsWith("/control/");
        if ("POST".equals(r.method) && control) return control(service, r);
        if ("SUBSCRIBE".equals(r.method) && !control) return subscribe(service, r);
        if ("UNSUBSCRIBE".equals(r.method) && !control) {
            String sid = r.header("sid");
            return new MiniHttp.Response(sid != null && subscriptions.remove(sid) != null ? 200 : 412,
                    "OK");
        }
        return new MiniHttp.Response(405, "Method Not Allowed");
    }

    // ---------------------------------------------------------------- Descriptions

    private String description() {
        StringBuilder s = new StringBuilder();
        s.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
                .append("<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">")
                .append("<specVersion><major>1</major><minor>0</minor></specVersion><device>")
                .append("<deviceType>").append(DEVICE).append("</deviceType>")
                .append("<friendlyName>").append(esc(name)).append("</friendlyName>")
                .append("<manufacturer>LUMA</manufacturer>")
                .append("<manufacturerURL>https://github.com/</manufacturerURL>")
                .append("<modelDescription>流光影院 DLNA 投屏接收</modelDescription>")
                .append("<modelName>LumaTV</modelName><modelNumber>1</modelNumber>")
                .append("<serialNumber>").append(uuid.substring(0, 8)).append("</serialNumber>")
                .append("<UDN>uuid:").append(uuid).append("</UDN>")
                .append("<dlna:X_DLNADOC xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">DMR-1.50</dlna:X_DLNADOC>")
                .append("<serviceList>");
        for (int i = 0; i < SERVICES.length; i++) {
            s.append("<service><serviceType>").append(SERVICES[i]).append("</serviceType>")
                    .append("<serviceId>urn:upnp-org:serviceId:").append(NAMES[i]).append("</serviceId>")
                    .append("<SCPDURL>/scpd/").append(NAMES[i]).append(".xml</SCPDURL>")
                    .append("<controlURL>/control/").append(NAMES[i]).append("</controlURL>")
                    .append("<eventSubURL>/event/").append(NAMES[i]).append("</eventSubURL></service>");
        }
        return s.append("</serviceList></device></root>").toString();
    }

    /** Actions: {name, "in|out:Arg:StateVariable", ...}. Variables: {name, type, events, allowed}. */
    private static String scpd(int service) {
        String[][] actions, vars;
        if (service == 0) {
            actions = new String[][] {
                    {"SetAVTransportURI", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:CurrentURI:AVTransportURI",
                            "in:CurrentURIMetaData:AVTransportURIMetaData"},
                    {"SetNextAVTransportURI", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:NextURI:NextAVTransportURI",
                            "in:NextURIMetaData:NextAVTransportURIMetaData"},
                    {"GetMediaInfo", "in:InstanceID:A_ARG_TYPE_InstanceID", "out:NrTracks:NumberOfTracks",
                            "out:MediaDuration:CurrentMediaDuration", "out:CurrentURI:AVTransportURI",
                            "out:CurrentURIMetaData:AVTransportURIMetaData", "out:NextURI:NextAVTransportURI",
                            "out:NextURIMetaData:NextAVTransportURIMetaData", "out:PlayMedium:PlaybackStorageMedium",
                            "out:RecordMedium:RecordStorageMedium", "out:WriteStatus:RecordMediumWriteStatus"},
                    {"GetTransportInfo", "in:InstanceID:A_ARG_TYPE_InstanceID",
                            "out:CurrentTransportState:TransportState", "out:CurrentTransportStatus:TransportStatus",
                            "out:CurrentSpeed:TransportPlaySpeed"},
                    {"GetPositionInfo", "in:InstanceID:A_ARG_TYPE_InstanceID", "out:Track:CurrentTrack",
                            "out:TrackDuration:CurrentTrackDuration", "out:TrackMetaData:CurrentTrackMetaData",
                            "out:TrackURI:CurrentTrackURI", "out:RelTime:RelativeTimePosition",
                            "out:AbsTime:AbsoluteTimePosition", "out:RelCount:RelativeCounterPosition",
                            "out:AbsCount:AbsoluteCounterPosition"},
                    {"GetDeviceCapabilities", "in:InstanceID:A_ARG_TYPE_InstanceID",
                            "out:PlayMedia:PossiblePlaybackStorageMedia", "out:RecMedia:PossibleRecordStorageMedia",
                            "out:RecQualityModes:PossibleRecordQualityModes"},
                    {"GetTransportSettings", "in:InstanceID:A_ARG_TYPE_InstanceID", "out:PlayMode:CurrentPlayMode",
                            "out:RecQualityMode:CurrentRecordQualityMode"},
                    {"Stop", "in:InstanceID:A_ARG_TYPE_InstanceID"},
                    {"Play", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:Speed:TransportPlaySpeed"},
                    {"Pause", "in:InstanceID:A_ARG_TYPE_InstanceID"},
                    {"Seek", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:Unit:A_ARG_TYPE_SeekMode",
                            "in:Target:A_ARG_TYPE_SeekTarget"},
                    {"Next", "in:InstanceID:A_ARG_TYPE_InstanceID"},
                    {"Previous", "in:InstanceID:A_ARG_TYPE_InstanceID"},
                    {"SetPlayMode", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:NewPlayMode:CurrentPlayMode"},
                    {"GetCurrentTransportActions", "in:InstanceID:A_ARG_TYPE_InstanceID",
                            "out:Actions:CurrentTransportActions"}};
            vars = new String[][] {
                    {"TransportState", "string", "no",
                            "STOPPED,PLAYING,PAUSED_PLAYBACK,TRANSITIONING,NO_MEDIA_PRESENT"},
                    {"TransportStatus", "string", "no", "OK,ERROR_OCCURRED"},
                    {"PlaybackStorageMedium", "string", "no", "NONE,NETWORK"},
                    {"RecordStorageMedium", "string", "no", "NOT_IMPLEMENTED"},
                    {"PossiblePlaybackStorageMedia", "string", "no", null},
                    {"PossibleRecordStorageMedia", "string", "no", null},
                    {"CurrentPlayMode", "string", "no", "NORMAL,REPEAT_ONE,REPEAT_ALL,SHUFFLE,DIRECT_1,INTRO"},
                    {"TransportPlaySpeed", "string", "no", "1"},
                    {"RecordMediumWriteStatus", "string", "no", "NOT_IMPLEMENTED"},
                    {"CurrentRecordQualityMode", "string", "no", "NOT_IMPLEMENTED"},
                    {"PossibleRecordQualityModes", "string", "no", null},
                    {"NumberOfTracks", "ui4", "no", null},
                    {"CurrentTrack", "ui4", "no", null},
                    {"CurrentTrackDuration", "string", "no", null},
                    {"CurrentMediaDuration", "string", "no", null},
                    {"CurrentTrackMetaData", "string", "no", null},
                    {"CurrentTrackURI", "string", "no", null},
                    {"AVTransportURI", "string", "no", null},
                    {"AVTransportURIMetaData", "string", "no", null},
                    {"NextAVTransportURI", "string", "no", null},
                    {"NextAVTransportURIMetaData", "string", "no", null},
                    {"RelativeTimePosition", "string", "no", null},
                    {"AbsoluteTimePosition", "string", "no", null},
                    {"RelativeCounterPosition", "i4", "no", null},
                    {"AbsoluteCounterPosition", "i4", "no", null},
                    {"CurrentTransportActions", "string", "no", null},
                    {"LastChange", "string", "yes", null},
                    {"A_ARG_TYPE_SeekMode", "string", "no", "TRACK_NR,REL_TIME,ABS_TIME,ABS_COUNT,REL_COUNT"},
                    {"A_ARG_TYPE_SeekTarget", "string", "no", null},
                    {"A_ARG_TYPE_InstanceID", "ui4", "no", null}};
        } else if (service == 1) {
            actions = new String[][] {
                    {"ListPresets", "in:InstanceID:A_ARG_TYPE_InstanceID", "out:CurrentPresetNameList:PresetNameList"},
                    {"SelectPreset", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:PresetName:A_ARG_TYPE_PresetName"},
                    {"GetMute", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:Channel:A_ARG_TYPE_Channel",
                            "out:CurrentMute:Mute"},
                    {"SetMute", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:Channel:A_ARG_TYPE_Channel",
                            "in:DesiredMute:Mute"},
                    {"GetVolume", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:Channel:A_ARG_TYPE_Channel",
                            "out:CurrentVolume:Volume"},
                    {"SetVolume", "in:InstanceID:A_ARG_TYPE_InstanceID", "in:Channel:A_ARG_TYPE_Channel",
                            "in:DesiredVolume:Volume"}};
            vars = new String[][] {
                    {"PresetNameList", "string", "no", null},
                    {"LastChange", "string", "yes", null},
                    {"Mute", "boolean", "no", null},
                    {"Volume", "ui2", "no", "range:0:100:1"},
                    {"A_ARG_TYPE_Channel", "string", "no", "Master"},
                    {"A_ARG_TYPE_InstanceID", "ui4", "no", null},
                    {"A_ARG_TYPE_PresetName", "string", "no", "FactoryDefaults"}};
        } else {
            actions = new String[][] {
                    {"GetProtocolInfo", "out:Source:SourceProtocolInfo", "out:Sink:SinkProtocolInfo"},
                    {"GetCurrentConnectionIDs", "out:ConnectionIDs:CurrentConnectionIDs"},
                    {"GetCurrentConnectionInfo", "in:ConnectionID:A_ARG_TYPE_ConnectionID",
                            "out:RcsID:A_ARG_TYPE_RcsID", "out:AVTransportID:A_ARG_TYPE_AVTransportID",
                            "out:ProtocolInfo:A_ARG_TYPE_ProtocolInfo",
                            "out:PeerConnectionManager:A_ARG_TYPE_ConnectionManager",
                            "out:PeerConnectionID:A_ARG_TYPE_ConnectionID", "out:Direction:A_ARG_TYPE_Direction",
                            "out:Status:A_ARG_TYPE_ConnectionStatus"}};
            vars = new String[][] {
                    {"SourceProtocolInfo", "string", "yes", null},
                    {"SinkProtocolInfo", "string", "yes", null},
                    {"CurrentConnectionIDs", "string", "yes", null},
                    {"A_ARG_TYPE_ConnectionStatus", "string", "no",
                            "OK,ContentFormatMismatch,InsufficientBandwidth,UnreliableChannel,Unknown"},
                    {"A_ARG_TYPE_ConnectionManager", "string", "no", null},
                    {"A_ARG_TYPE_Direction", "string", "no", "Input,Output"},
                    {"A_ARG_TYPE_ProtocolInfo", "string", "no", null},
                    {"A_ARG_TYPE_ConnectionID", "i4", "no", null},
                    {"A_ARG_TYPE_AVTransportID", "i4", "no", null},
                    {"A_ARG_TYPE_RcsID", "i4", "no", null}};
        }
        StringBuilder s = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
                .append("<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">")
                .append("<specVersion><major>1</major><minor>0</minor></specVersion><actionList>");
        for (String[] a : actions) {
            s.append("<action><name>").append(a[0]).append("</name>");
            if (a.length > 1) {
                s.append("<argumentList>");
                for (int i = 1; i < a.length; i++) {
                    String[] arg = a[i].split(":");
                    s.append("<argument><name>").append(arg[1]).append("</name><direction>")
                            .append(arg[0]).append("</direction><relatedStateVariable>").append(arg[2])
                            .append("</relatedStateVariable></argument>");
                }
                s.append("</argumentList>");
            }
            s.append("</action>");
        }
        s.append("</actionList><serviceStateTable>");
        for (String[] v : vars) {
            s.append("<stateVariable sendEvents=\"").append(v[2]).append("\"><name>").append(v[0])
                    .append("</name><dataType>").append(v[1]).append("</dataType>");
            if (v[3] != null && v[3].startsWith("range:")) {
                String[] r = v[3].split(":");
                s.append("<allowedValueRange><minimum>").append(r[1]).append("</minimum><maximum>")
                        .append(r[2]).append("</maximum><step>").append(r[3]).append("</step></allowedValueRange>");
            } else if (v[3] != null) {
                s.append("<allowedValueList>");
                for (String value : v[3].split(","))
                    s.append("<allowedValue>").append(value).append("</allowedValue>");
                s.append("</allowedValueList>");
            }
            s.append("</stateVariable>");
        }
        return s.append("</serviceStateTable></scpd>").toString();
    }

    // ---------------------------------------------------------------- SOAP control

    private MiniHttp.Response control(int service, MiniHttp.Request r) {
        String action = null;
        Map<String, String> args = new LinkedHashMap<>();
        try {
            XmlPullParser xml = Xml.newPullParser();
            xml.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            xml.setInput(new StringReader(r.text()));
            int depth = -1;
            for (int e = xml.getEventType(); e != XmlPullParser.END_DOCUMENT; e = xml.next()) {
                if (e == XmlPullParser.START_TAG) {
                    if (action == null && depth < 0 && "Body".equals(xml.getName())) {
                        depth = xml.getDepth();
                    } else if (depth > 0 && action == null && xml.getDepth() == depth + 1) {
                        action = xml.getName();
                    } else if (action != null && xml.getDepth() == depth + 2) {
                        String key = xml.getName();
                        args.put(key, xml.nextText());
                    }
                }
            }
        } catch (Exception e) {
            return fault(new Fault(402, "Invalid Args"));
        }
        if (action == null) {
            // Fall back to the SOAPACTION header ("urn:...:1#Action").
            String header = r.header("soapaction");
            if (header != null && header.contains("#"))
                action = header.replace("\"", "").substring(header.replace("\"", "").indexOf('#') + 1);
        }
        if (action == null) return fault(new Fault(401, "Invalid Action"));
        try {
            String[] out = service == 0 ? avTransport(action, args)
                    : service == 1 ? rendering(action, args) : connection(action, args);
            StringBuilder s = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
                    .append("<s:Envelope xmlns:s=\"").append(SOAP)
                    .append("\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>")
                    .append("<u:").append(action).append("Response xmlns:u=\"").append(SERVICES[service]).append("\">");
            for (int i = 0; i + 1 < out.length; i += 2)
                s.append('<').append(out[i]).append('>').append(esc(out[i + 1])).append("</").append(out[i]).append('>');
            s.append("</u:").append(action).append("Response></s:Body></s:Envelope>");
            MiniHttp.Response response = MiniHttp.Response.xml(200, "OK", s.toString());
            response.headers.put("EXT", "");
            return response;
        } catch (Fault f) {
            return fault(f);
        }
    }

    private static MiniHttp.Response fault(Fault f) {
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"" + SOAP
                + "\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><s:Fault>"
                + "<faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>"
                + "<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>" + f.code
                + "</errorCode><errorDescription>" + esc(f.getMessage()) + "</errorDescription></UPnPError>"
                + "</detail></s:Fault></s:Body></s:Envelope>";
        return MiniHttp.Response.xml(500, "Internal Server Error", body);
    }

    private String[] avTransport(String action, Map<String, String> a) throws Fault {
        CastSession.Media media = session.media();
        String state = session.state();
        switch (action) {
            case "SetAVTransportURI": {
                CastSession.Media m = media(a.get("CurrentURI"), a.get("CurrentURIMetaData"));
                session.setUri(m);
                return new String[0];
            }
            case "SetNextAVTransportURI": {
                String uri = a.get("NextURI");
                session.setNext(TextUtils.isEmpty(uri) ? null : media(uri, a.get("NextURIMetaData")));
                return new String[0];
            }
            case "Play":
                if (!session.play()) throw new Fault(701, "Transition not available");
                return new String[0];
            case "Pause":
                if (!session.pause()) throw new Fault(701, "Transition not available");
                return new String[0];
            case "Stop":
                session.stop();
                return new String[0];
            case "Seek": {
                String unit = String.valueOf(a.get("Unit"));
                String target = String.valueOf(a.get("Target")).trim();
                long ms;
                if ("REL_TIME".equals(unit) || "ABS_TIME".equals(unit)) ms = parseTime(target);
                else if ("TRACK_NR".equals(unit)) ms = 0;
                else throw new Fault(710, "Seek mode not supported");
                if (ms < 0) throw new Fault(711, "Illegal seek target");
                if (!session.seek(ms)) throw new Fault(701, "Transition not available");
                return new String[0];
            }
            case "Next":
            case "Previous":
                throw new Fault(701, "Transition not available");
            case "SetPlayMode":
                if (!"NORMAL".equals(a.get("NewPlayMode"))) throw new Fault(712, "Play mode not supported");
                return new String[0];
            case "GetTransportInfo":
                return new String[] {"CurrentTransportState", state, "CurrentTransportStatus", "OK",
                        "CurrentSpeed", "1"};
            case "GetPositionInfo": {
                long pos = session.position(), dur = session.duration();
                return new String[] {"Track", media == null ? "0" : "1",
                        "TrackDuration", time(dur), "TrackMetaData", media == null ? "" : media.metadata,
                        "TrackURI", media == null ? "" : media.uri, "RelTime", time(pos), "AbsTime", time(pos),
                        "RelCount", "2147483647", "AbsCount", "2147483647"};
            }
            case "GetMediaInfo": {
                CastSession.Media next = session.next();
                return new String[] {"NrTracks", media == null ? "0" : "1",
                        "MediaDuration", time(session.duration()),
                        "CurrentURI", media == null ? "" : media.uri,
                        "CurrentURIMetaData", media == null ? "" : media.metadata,
                        "NextURI", next == null ? "" : next.uri,
                        "NextURIMetaData", next == null ? "" : next.metadata,
                        "PlayMedium", media == null ? "NONE" : "NETWORK",
                        "RecordMedium", "NOT_IMPLEMENTED", "WriteStatus", "NOT_IMPLEMENTED"};
            }
            case "GetDeviceCapabilities":
                return new String[] {"PlayMedia", "NETWORK", "RecMedia", "NOT_IMPLEMENTED",
                        "RecQualityModes", "NOT_IMPLEMENTED"};
            case "GetTransportSettings":
                return new String[] {"PlayMode", "NORMAL", "RecQualityMode", "NOT_IMPLEMENTED"};
            case "GetCurrentTransportActions":
                return new String[] {"Actions", actions(state, media)};
            default:
                throw new Fault(401, "Invalid Action");
        }
    }

    private String[] rendering(String action, Map<String, String> a) throws Fault {
        switch (action) {
            case "GetVolume":
                return new String[] {"CurrentVolume", Integer.toString(volume.get())};
            case "SetVolume": {
                int v;
                try {
                    v = Integer.parseInt(String.valueOf(a.get("DesiredVolume")).trim());
                } catch (NumberFormatException e) {
                    throw new Fault(402, "Invalid Args");
                }
                volume.set(Math.max(0, Math.min(100, v)));
                notifyRendering();
                return new String[0];
            }
            case "GetMute":
                return new String[] {"CurrentMute", volume.muted() ? "1" : "0"};
            case "SetMute": {
                String v = String.valueOf(a.get("DesiredMute")).trim();
                volume.mute("1".equals(v) || "true".equalsIgnoreCase(v));
                notifyRendering();
                return new String[0];
            }
            case "ListPresets":
                return new String[] {"CurrentPresetNameList", "FactoryDefaults"};
            case "SelectPreset":
                return new String[0];
            default:
                throw new Fault(401, "Invalid Action");
        }
    }

    private String[] connection(String action, Map<String, String> a) throws Fault {
        switch (action) {
            case "GetProtocolInfo":
                return new String[] {"Source", "", "Sink", SINK_PROTOCOLS};
            case "GetCurrentConnectionIDs":
                return new String[] {"ConnectionIDs", "0"};
            case "GetCurrentConnectionInfo":
                if (!"0".equals(String.valueOf(a.get("ConnectionID")).trim()))
                    throw new Fault(706, "Invalid connection reference");
                return new String[] {"RcsID", "0", "AVTransportID", "0", "ProtocolInfo", "",
                        "PeerConnectionManager", "", "PeerConnectionID", "-1", "Direction", "Input",
                        "Status", "OK"};
            default:
                throw new Fault(401, "Invalid Action");
        }
    }

    private static String actions(String state, CastSession.Media media) {
        if (media == null) return "";
        switch (state) {
            case CastSession.PLAYING:
                return "Pause,Stop,Seek";
            case CastSession.PAUSED:
                return "Play,Stop,Seek";
            case CastSession.TRANSITIONING:
                return "Stop";
            default:
                return "Play";
        }
    }

    /** Only network media are accepted; the TV never opens controller-supplied local files. */
    private static CastSession.Media media(String uri, String metadata) throws Fault {
        if (uri == null) throw new Fault(402, "Invalid Args");
        uri = uri.trim();
        Uri parsed = Uri.parse(uri);
        String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
        if ((!"http".equals(scheme) && !"https".equals(scheme)) || TextUtils.isEmpty(parsed.getHost()))
            throw new Fault(716, "Resource not found");
        String title = null, mime = null, upnpClass = null;
        if (!TextUtils.isEmpty(metadata) && metadata.contains("<")) {
            try {
                XmlPullParser xml = Xml.newPullParser();
                xml.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
                xml.setInput(new StringReader(metadata));
                for (int e = xml.getEventType(); e != XmlPullParser.END_DOCUMENT; e = xml.next()) {
                    if (e != XmlPullParser.START_TAG) continue;
                    String tag = xml.getName();
                    if ("title".equals(tag) && title == null) title = xml.nextText();
                    else if ("class".equals(tag) && upnpClass == null) upnpClass = xml.nextText();
                    else if ("res".equals(tag) && mime == null) {
                        String info = xml.getAttributeValue(null, "protocolInfo");
                        String[] parts = info == null ? new String[0] : info.split(":");
                        if (parts.length >= 3 && parts[2].contains("/")) mime = parts[2].trim();
                    }
                }
            } catch (Exception ignored) {
                // Some controllers send malformed DIDL-Lite; the URI alone is enough to play.
            }
        }
        if (upnpClass != null && upnpClass.startsWith("object.item.imageItem"))
            throw new Fault(714, "Illegal MIME-type");
        if (title != null) title = title.trim();
        if (TextUtils.isEmpty(title)) {
            String segment = parsed.getLastPathSegment();
            try {
                title = segment == null ? null : URLDecoder.decode(segment, "UTF-8");
            } catch (Exception e) {
                title = segment;
            }
            if (TextUtils.isEmpty(title) || title.length() > 120) title = "手机投屏";
        }
        return new CastSession.Media(uri, metadata, title, mime);
    }

    static long parseTime(String value) {
        Matcher m = TIME.matcher(value);
        if (!m.matches()) return -1;
        long ms = (Long.parseLong(m.group(1)) * 3600 + Long.parseLong(m.group(2)) * 60
                + Long.parseLong(m.group(3))) * 1000;
        String fraction = m.group(4);
        if (fraction != null) {
            if (m.group(5) != null) {
                long den = Long.parseLong(m.group(5));
                if (den > 0) ms += Long.parseLong(fraction) * 1000 / den;
            } else {
                ms += Math.round(Double.parseDouble("0." + fraction) * 1000);
            }
        }
        return ms;
    }

    static String time(long ms) {
        long s = Math.max(0, ms) / 1000;
        return String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60);
    }

    static String esc(String v) {
        if (v == null) return "";
        StringBuilder s = new StringBuilder(v.length() + 16);
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '<': s.append("&lt;"); break;
                case '>': s.append("&gt;"); break;
                case '&': s.append("&amp;"); break;
                case '"': s.append("&quot;"); break;
                case '\'': s.append("&apos;"); break;
                default:
                    if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') continue;
                    s.append(c);
            }
        }
        return s.toString();
    }

    // ---------------------------------------------------------------- GENA eventing

    private MiniHttp.Response subscribe(int service, MiniHttp.Request r) {
        long seconds = 1800;
        String timeout = r.header("timeout");
        if (timeout != null && timeout.startsWith("Second-")) {
            try {
                seconds = Math.max(60, Math.min(7200, Long.parseLong(timeout.substring(7).trim())));
            } catch (NumberFormatException ignored) {
            }
        }
        long expires = System.currentTimeMillis() + seconds * 1000;
        String sid = r.header("sid");
        Subscription sub;
        if (sid != null) {
            sub = subscriptions.get(sid);
            if (sub == null || sub.service != service) return new MiniHttp.Response(412, "Precondition Failed");
            sub.expires = expires;
        } else {
            String callback = r.header("callback");
            List<String> urls = new ArrayList<>();
            if (callback != null) {
                Matcher m = CALLBACK.matcher(callback);
                while (m.find()) {
                    String url = m.group(1).trim();
                    if (url.startsWith("http://")) urls.add(url);
                }
            }
            if (urls.isEmpty() || !"upnp:event".equalsIgnoreCase(String.valueOf(r.header("nt"))))
                return new MiniHttp.Response(412, "Precondition Failed");
            sid = "uuid:" + UUID.randomUUID();
            sub = new Subscription(service, urls, expires);
            subscriptions.put(sid, sub);
        }
        MiniHttp.Response response = new MiniHttp.Response(200, "OK");
        response.headers.put("DATE", httpDate());
        response.headers.put("SID", sid);
        response.headers.put("TIMEOUT", "Second-" + seconds);
        if (r.header("sid") == null) {
            String id = sid;
            Subscription initial = sub;
            response.after = () -> events.execute(() -> send(id, initial, initialEvent(service)));
        }
        return response;
    }

    private String initialEvent(int service) {
        if (service == 0) return property("LastChange", avtLastChange(true));
        if (service == 1) return property("LastChange", rcsLastChange());
        return property("SourceProtocolInfo", "") + property("SinkProtocolInfo", SINK_PROTOCOLS)
                + property("CurrentConnectionIDs", "0");
    }

    private static String property(String name, String value) {
        return "<e:property><" + name + ">" + esc(value) + "</" + name + "></e:property>";
    }

    private String avtLastChange(boolean full) {
        CastSession.Media media = session.media();
        String state = session.state();
        StringBuilder s = new StringBuilder("<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/AVT/\"><InstanceID val=\"0\">");
        attr(s, "TransportState", state);
        attr(s, "TransportStatus", "OK");
        attr(s, "CurrentTransportActions", actions(state, media));
        attr(s, "CurrentMediaDuration", time(session.duration()));
        attr(s, "CurrentTrackDuration", time(session.duration()));
        attr(s, "NumberOfTracks", media == null ? "0" : "1");
        attr(s, "CurrentTrack", media == null ? "0" : "1");
        attr(s, "AVTransportURI", media == null ? "" : media.uri);
        attr(s, "CurrentTrackURI", media == null ? "" : media.uri);
        if (full) {
            attr(s, "AVTransportURIMetaData", media == null ? "" : media.metadata);
            attr(s, "CurrentTrackMetaData", media == null ? "" : media.metadata);
            attr(s, "PlaybackStorageMedium", media == null ? "NONE" : "NETWORK");
            attr(s, "CurrentPlayMode", "NORMAL");
            attr(s, "TransportPlaySpeed", "1");
        }
        return s.append("</InstanceID></Event>").toString();
    }

    private String rcsLastChange() {
        return "<Event xmlns=\"urn:schemas-upnp-org:metadata-1-0/RCS/\"><InstanceID val=\"0\">"
                + "<Volume channel=\"Master\" val=\"" + volume.get() + "\"/>"
                + "<Mute channel=\"Master\" val=\"" + (volume.muted() ? 1 : 0) + "\"/>"
                + "<PresetNameList val=\"FactoryDefaults\"/></InstanceID></Event>";
    }

    private static void attr(StringBuilder s, String name, String value) {
        s.append('<').append(name).append(" val=\"").append(esc(value)).append("\"/>");
    }

    @Override
    public void changed() {
        String event = avtLastChange(false);
        synchronized (this) {
            if (event.equals(lastAvtEvent)) return;
            lastAvtEvent = event;
        }
        broadcast(0, property("LastChange", event));
    }

    private void notifyRendering() {
        broadcast(1, property("LastChange", rcsLastChange()));
    }

    private void broadcast(int service, String properties) {
        long now = System.currentTimeMillis();
        for (Iterator<Map.Entry<String, Subscription>> it = subscriptions.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Subscription> e = it.next();
            if (e.getValue().expires < now) {
                it.remove();
                continue;
            }
            if (e.getValue().service != service) continue;
            String sid = e.getKey();
            Subscription sub = e.getValue();
            try {
                events.execute(() -> send(sid, sub, properties));
            } catch (RuntimeException shutDown) {
                return;
            }
        }
    }

    private void send(String sid, Subscription sub, String properties) {
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<e:propertyset xmlns:e=\"urn:schemas-upnp-org:event-1-0\">" + properties + "</e:propertyset>";
        int seq;
        synchronized (sub) {
            seq = sub.seq;
            sub.seq = sub.seq == Integer.MAX_VALUE ? 1 : sub.seq + 1;
        }
        for (String url : sub.callbacks) {
            Request request = new Request.Builder().url(url)
                    .method("NOTIFY", RequestBody.create(XML, body))
                    .header("NT", "upnp:event").header("NTS", "upnp:propchange")
                    .header("SID", sid).header("SEQ", Integer.toString(seq))
                    .header("User-Agent", SERVER).build();
            try (Response response = http.newCall(request).execute()) {
                if (response.isSuccessful()) return;
                android.util.Log.w("LumaCast", "Event rejected by controller: HTTP " + response.code());
            } catch (IOException | IllegalArgumentException e) {
                android.util.Log.w("LumaCast", "Event delivery failed: " + e);
            }
        }
    }

    private static String httpDate() {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date());
    }

    static String date() {
        return httpDate();
    }
}
