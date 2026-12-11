package com.christian.servidortablet;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.wifi.WifiManager;
import android.os.Environment;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// NVR simples: ate 10 canais ONVIF/RTSP (ex.: Yoosee), H.264/H.265 via
// RTP/UDP, gravando MP4 em segmentos de 5 minutos, sem re-encodar.
public class CamRecorder {
    public static final int MAX_CHANNELS = 10;

    public static class Session {
        public volatile boolean running = false;
        public volatile boolean starting = false;
        volatile boolean stopFlag = false;
        public volatile String currentFile = "";
        public volatile boolean liveOnly = false;
        public volatile String status = "";
        public volatile boolean motionOnly = false;
        int channel = 0;
        boolean cfgHevc;
        byte[] cfgVps, cfgSps, cfgPps;
        int cfgW, cfgH;
        boolean hasConfig = false;
        final StringBuilder logBuf = new StringBuilder();
    }

    private static final Session[] SESSIONS = new Session[MAX_CHANNELS];
    static {
        for (int i = 0; i < MAX_CHANNELS; i++) SESSIONS[i] = new Session();
    }

    public static Session session(int channel) {
        return SESSIONS[Math.max(0, Math.min(MAX_CHANNELS - 1, channel))];
    }

    public static String log(int channel) {
        Session session = session(channel);
        synchronized (session.logBuf) { return session.logBuf.toString(); }
    }

    private static void log(Session session, String line) {
        synchronized (session.logBuf) {
            session.logBuf.append(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()))
                    .append("  ").append(line).append("\n");
            if (session.logBuf.length() > 12000)
                session.logBuf.delete(0, session.logBuf.length() - 12000);
        }
    }

    public static void start(final Context ctx, final int channel, final String name,
                             final String ip, final String user, final String pass,
                             final String stream, final String baseDir) {
        final Session session = session(channel);
        session.channel = channel;
        if (session.running || session.starting) return;
        session.starting = true;
        session.stopFlag = false;
        if (baseDir != null && !baseDir.isEmpty()) session.liveOnly = false;
        new Thread(new Runnable() {
            @Override public void run() {
                String currentIp = ip;
                int failCount = 0;
                while (!session.stopFlag) {
                    if (currentIp == null || currentIp.trim().isEmpty()) {
                        // BUG (foto 11/12/2026 12:06): o canal comecava
                        // com o IP vazio e o record() tentava http://:5000
                        // e rtsp://:554 ("Invalid host", "ip-localhost/:1").
                        // Sem IP nao ha o que tentar: vai direto a varredura.
                        log(session, "IP do canal vazio — indo direto para a varredura...");
                    } else {
                        try {
                            record(session, ctx, name, currentIp, user, pass, stream, baseDir);
                            failCount = 0;
                        } catch (Exception e) {
                            log(session, "Conexao caiu: " + e.getMessage());
                            failCount++;
                        }
                    }
                    session.running = false;
                    session.currentFile = "";
                    if (session.stopFlag) break;
                    log(session, "Procurando a camera na rede para reconectar...");
                    String found = findCameraIp(ctx, session, channel, currentIp, user, pass);
                    if (found != null && !found.isEmpty()) {
                        if (!found.equals(currentIp)) {
                            log(session, "Camera encontrada em novo IP: " + found);
                            currentIp = found;
                            ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                                    .putString("cam_ch" + channel + "_ip", found).apply();
                        }
                        failCount = 0;
                    }
                    // Backoff: nao martela a camera a cada 13s para sempre.
                    int waitSec = Math.min(60, 5 * (1 << Math.min(failCount, 3)));
                    log(session, "Proxima tentativa em " + waitSec + "s...");
                    session.status = "reconectando em " + waitSec + "s";
                    for (int i = 0; i < waitSec * 2 && !session.stopFlag; i++) {
                        try { Thread.sleep(500); } catch (InterruptedException ignored) {}
                    }
                }
                session.running = false;
                session.starting = false;
                session.currentFile = "";
                session.status = "";
                log(session, "Gravacao parada pelo usuario.");
            }
        }).start();
    }

    public interface FrameListener {
        void onConfig(boolean hevc, byte[] vps, byte[] sps, byte[] pps, int width, int height);
        void onFrame(byte[] frame, boolean keyFrame, long ptsUs);
    }

    private static final FrameListener[] LISTENERS = new FrameListener[MAX_CHANNELS];

    public static void setListener(int channel, FrameListener listener) {
        int ch = Math.max(0, Math.min(MAX_CHANNELS - 1, channel));
        LISTENERS[ch] = listener;
        Session session = session(ch);
        if (listener != null && session.hasConfig) {
            listener.onConfig(session.cfgHevc, session.cfgVps, session.cfgSps,
                    session.cfgPps, session.cfgW, session.cfgH);
        }
    }

    public static void startLive(Context ctx, int channel, String name, String ip,
                                 String user, String pass, String stream) {
        Session session = session(channel);
        if (session.running || session.starting) return;
        session.liveOnly = true;
        start(ctx, channel, name, ip, user, pass, stream, "");
    }

    public static void stop(int channel) {
        Session session = session(channel);
        session.stopFlag = true;
        session.starting = false;
        session.running = false;
    }

    // "Fixar senha": o canal fica vinculado a senha da camera, nao ao IP.
    // Quando o IP muda, varre a rede, testa a senha fixada em cada camera
    // (DESCRIBE RTSP com Digest) e adota o IP da camera que aceita a
    // senha. Cada camera tem sua propria senha, entao a senha aceita JA
    // identifica a camera — mas a identidade OFICIAL do canal e o MAC
    // (ver §5a do relatorio de pesquisa): o IP guardado e so o ultimo
    // IP visto (lastSeenIp), mutavel a cada reconcile.
    static boolean pinPasswordOn(Context ctx, int channel) {
        return ctx.getSharedPreferences("nas", Context.MODE_PRIVATE)
                .getBoolean("cam_ch" + channel + "_pin_password", false);
    }

    // ---------- Identidade do canal: MAC e a chave primaria ----------
    // GARANTIA DE SEGURANCA (exigencia do Christian, 11/12/2026): um
    // canal SO grava uma camera depois de identifica-la positivamente
    // como sendo a sua — MAC igual ao registrado E prova de senha por
    // DESCRIBE RTSP 200. Sem isso o canal fica OFFLINE; um canal vazio
    // e sempre melhor que um canal trocado (camera 1 gravando no 4).
    // Excecao unica: primeira vinculacao (nenhum MAC registrado ainda)
    // — a prova de senha sozinha estabelece a vinculo e o MAC da camera
    // provada e capturado como identidade. Depois que um MAC esta
    // registrado, um MAC diferente significa OUTRA camera: nao grava,
    // nao sobrescreve o MAC registrado, fica offline e registra
    // "camera encontrada não é a deste canal (MAC diferente do registrado)".
    static final String MAC_MISMATCH_MSG =
            "camera encontrada não é a deste canal (MAC diferente do registrado)";

    // Normaliza um MAC para minusculas com dois pontos (aa:bb:cc:dd:ee:ff).
    // Aceita com/sem separadores; qualquer outra coisa volta "" (ausente).
    static String normalizeMac(String raw) {
        if (raw == null) return "";
        String hex = raw.replaceAll("[^0-9A-Fa-f]", "");
        if (hex.length() != 12) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 12; i += 2) {
            if (i > 0) sb.append(':');
            sb.append(Character.toLowerCase(hex.charAt(i)));
            sb.append(Character.toLowerCase(hex.charAt(i + 1)));
        }
        return sb.toString();
    }

    // Serial "0000000"/vazio (comum nestas Yoosee) nao e identidade:
    // trata como ausente. Serial so serve de exibicao/desempate.
    static boolean isUselessSerial(String serial) {
        if (serial == null) return true;
        String s = serial.trim();
        if (s.isEmpty()) return true;
        for (int i = 0; i < s.length(); i++)
            if (s.charAt(i) != '0') return false;
        return true;
    }

    static String storedMac(Context ctx, int channel) {
        if (ctx == null) return "";
        return normalizeMac(ctx.getSharedPreferences("nas", Context.MODE_PRIVATE)
                .getString("cam_ch" + channel + "_mac", ""));
    }

    static void storeMac(Context ctx, int channel, String mac) {
        String norm = normalizeMac(mac);
        if (ctx == null || norm.isEmpty()) return;
        ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                .putString("cam_ch" + channel + "_mac", norm).apply();
    }

    static String storedSerial(Context ctx, int channel) {
        if (ctx == null) return "";
        String s = ctx.getSharedPreferences("nas", Context.MODE_PRIVATE)
                .getString("cam_ch" + channel + "_serial", "");
        return isUselessSerial(s) ? "" : s.trim();
    }

    // Outro canal ja reivindica este MAC? Nunca adotar uma camera que
    // outro canal ja declarou como sua — evita a troca entre canais.
    static int otherChannelClaimsMac(Context ctx, int channel, String mac) {
        String norm = normalizeMac(mac);
        if (ctx == null || norm.isEmpty()) return -1;
        for (int j = 0; j < MAX_CHANNELS; j++) {
            if (j == channel) continue;
            if (norm.equals(storedMac(ctx, j))) return j;
        }
        return -1;
    }

    // Impressao digital de uma camera candidata (so leitura ONVIF — o
    // firmware responde sem autenticacao, entao isto e IDENTIFICACAO,
    // nunca prova de senha; a prova e o DESCRIBE RTSP).
    static class Fingerprint {
        String mac = "";       // HwAddress da interface habilitada
        String serial = "";    // "" quando "0000000"/ausente
        String manufacturer = "";
        String model = "";
        String firmware = "";
        String rawIdentity() {
            String id = mac;
            if (!serial.isEmpty()) id = (id.isEmpty() ? "" : id + "|") + serial;
            return id;
        }
    }

    // Le MAC/serial/modelo via ONVIF GetNetworkInterfaces (interface
    // habilitada primeiro) + GetDeviceInformation. Nunca envia operacao
    // de escrita ONVIF (documentado: trava o firmware ate o power-cycle).
    static Fingerprint fingerprintCamera(String ip, String user, String pass) {
        Fingerprint fp = new Fingerprint();
        try {
            String net = onvifCall(ip, user, pass,
                    "<GetNetworkInterfaces xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>");
            if (net != null) fp.mac = extractEnabledMac(net);
        } catch (Exception ignored) {
        }
        try {
            String info = onvifCall(ip, user, pass,
                    "<GetDeviceInformation xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>");
            if (info != null) {
                String serial = extractTag(info, "SerialNumber");
                if (serial.isEmpty()) serial = extractTag(info, "HardwareId");
                if (!isUselessSerial(serial)) fp.serial = serial.trim();
                fp.manufacturer = extractTag(info, "Manufacturer");
                fp.model = extractTag(info, "Model");
                fp.firmware = extractTag(info, "FirmwareVersion");
            }
        } catch (Exception ignored) {
        }
        return fp;
    }

    // Extrai o HwAddress da interface de rede HABILITADA; se nenhuma
    // trouxer o flag Enabled, usa o primeiro HwAddress encontrado.
    // (Algumas cameras expoem dois MACs — AP vs cliente Wi-Fi; o da
    // interface habilitada e o que vale, como no Home Assistant.)
    private static String extractEnabledMac(String xml) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?s)<[^>]*:?HwAddress[^>]*>([^<]+)<").matcher(xml);
        String first = "";
        while (m.find()) {
            String mac = normalizeMac(m.group(1));
            if (mac.isEmpty()) continue;
            if (first.isEmpty()) first = mac;
            int start = Math.max(0, m.start() - 1200);
            String before = xml.substring(start, m.start());
            int en = before.lastIndexOf("Enabled");
            if (en >= 0) {
                String tail = before.substring(en);
                if (tail.contains(">true<") || tail.contains(">1<")) return mac;
            }
        }
        return first;
    }

    // ATENCAO (v1.7 / v6.86): GetDeviceInformation NAO prova a senha
    // nestas cameras. O firmware Yoosee/Gwelltimes (38.x) aceita TODAS
    // as consultas ONVIF na porta 5000 sem validar o WS-Security:
    // GetDeviceInformation, GetCapabilities, GetProfiles, GetStreamUri
    // e GetNetworkInterfaces respondem para qualquer um, com senha
    // certa, errada ou sem senha nenhuma. Prova nos logs do Christian:
    // a 192.168.10.30 "aceitou" uma senha que pertence a 192.168.10.33.
    // Por isso este metodo serve SO como sinal de "o ONVIF respondeu"
    // (diagnostico). A prova de senha e o DESCRIBE RTSP com Digest
    // (probeRtspAuth): so a senha certa devolve 200.
    static boolean onvifInfoOk(String ip, String user, String pass) {
        try {
            String info = onvifCall(ip, user, pass,
                    "<GetDeviceInformation xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>");
            if (info == null || info.isEmpty()) return false;
            if (info.contains("Fault") || info.contains("NotAuthorized")) return false;
            return info.contains("GetDeviceInformationResponse")
                    || info.contains("SerialNumber") || info.contains("HardwareId")
                    || info.contains("Manufacturer");
        } catch (Exception e) {
            return false;
        }
    }

    // Varre a sub-rede procurando a camera (porta ONVIF 5000) e confirma
    // a identidade pelo numero de serie ONVIF salvo do canal.
    //
    // CORRECAO v1.5 / v6.84 — por que so a 192.168.10.30 era testada,
    // e por que o MAC/serial nao pode ser o juiz: a v1.3, sem serial
    // registrado, adotava a PRIMEIRA camera que respondia e registrava
    // A IDENTIDADE DELA como sendo a do canal. Com varias Yoosee
    // trocando de IP, o serial guardado podia ser de outra camera — e
    // dai todo check de identidade rejeitava a camera 1 de verdade, e
    // o record() ainda se recusava a gravar dela. Agora a senha fixada
    // (unica por camera) e a UNICA identidade que decide; MAC/serial
    // e so diagnostico no console e o registro e atualizado, nunca
    // usado como bloqueio.
    // a versao anterior testava as cameras em sequencia e DESCARTAVA EM
    // SILENCIO (continue, sem nenhuma linha no console) toda camera cuja
    // identidade viesse vazia E cuja senha fosse recusada. Mas
    // cameraIdentity() e onvifInfoOk() usam a senha SALVA NO CANAL: para
    // qualquer camera que nao seja a deste canal, a senha esta errada e a
    // identidade volta vazia — entao so a camera que ja aceitava a senha
    // aparecia no console e as demais pareciam nem existir. Alem disso a
    // varredura sequencial (254 x 250 ms + ate ~36 s de chamadas ONVIF por
    // camera) demorava minutos. Agora a varredura e paralela, registra
    // TODA camera que responde na porta 5000 (inclusive as que recusam a
    // senha) e usa o DESCRIBE RTSP como prova da senha.
    // CORRECAO v1.7 / v6.86 — a "senha aceita" da v1.5 era falsa: o
    // probe usava GetDeviceInformation, e o firmware Yoosee/Gwelltimes
    // responde ONVIF sem validar senha nenhuma (GetDeviceInformation,
    // GetProfiles, GetStreamUri, GetNetworkInterfaces — tudo sem
    // autenticacao). A .30 "aceitou" uma senha que pertence a .33. A
    // UNICA prova de senha agora e o DESCRIBE RTSP com Digest (200 =
    // senha certa; 401 apos o Digest = senha errada). O GetStreamUri
    // continua sendo registrado, mas so como diagnostico.
    // Um registro estruturado por camera candidata por varredura
    // (relatorio §5c). NUNCA contem senha, Authorization, nonce ou
    // resposta Digest, nem URL com credenciais.
    private static class ScanHit {
        String ip; String identity;
        boolean infoOk; boolean streamOk; boolean rtspOk;
        String streamNote; String rtspNote;
        // Identidade (ONVIF: impressao digital, nunca prova de senha)
        String mac = ""; String serial = "";
        String manufacturer = ""; String model = ""; String firmware = "";
        boolean identityWeak = false; // sem MAC legivel
        // Alcance / descoberta
        boolean tcp5000 = false; long tcp5000Ms = -1;
        boolean tcp554 = false;
        boolean wsSeen = false; String wsXAddr = ""; String wsScopeMac = "";
        // Prova RTSP (a UNICA prova de senha)
        String rtspAuth = "unknown"; // enforced | absent | unknown
        String anonDescribe = "";    // status do DESCRIBE anonimo (controle)
        String describeVariant = ""; // forma+estilo que deu 200
        boolean sdpPresent = false;
        String matchBasis = "none";  // mac+rtsp-proof | mac-only | password-only | none
        ScanHit(String ip) {
            this.ip = ip; this.identity = "";
            this.streamNote = ""; this.rtspNote = "";
        }
        // A UNICA prova de senha: DESCRIBE RTSP 200 com Digest.
        // GetDeviceInformation e GetStreamUri respondem sem senha neste
        // firmware Yoosee/Gwelltimes e nunca contam como prova.
        boolean proofOk() { return rtspOk; }

        // Uma linha estruturada por candidata por varredura (§5c).
        String recordLine(String runId) {
            return "registro[" + runId + "] ip=" + ip
                    + " tcp5000=" + (tcp5000 ? "open(" + tcp5000Ms + "ms)" : "closed")
                    + " tcp554=" + (tcp554 ? "open" : "closed")
                    + " wsDiscovery=" + (wsSeen ? "seen(" + wsXAddr + ")" : "not-seen")
                    + " onvif={mac=" + (mac.isEmpty() ? "-" : mac)
                    + ",serial=" + (serial.isEmpty() ? "-" : serial)
                    + ",model=" + (model.isEmpty() ? "-" : model)
                    + ",fw=" + (firmware.isEmpty() ? "-" : firmware) + "}"
                    + " rtsp={options=na,describeAnonimo=" + (anonDescribe.isEmpty() ? "-" : anonDescribe)
                    + ",auth=" + rtspAuth
                    + ",variante=" + (describeVariant.isEmpty() ? "-" : describeVariant)
                    + ",comSenha=" + rtspNote
                    + ",sdp=" + (sdpPresent ? "sim" : "nao") + "}"
                    + " match=" + matchBasis;
        }
    }

    private static String subnetPrefix(Context ctx, String knownIp) {
        try {
            String local = ServerService.localAddress();
            if (local != null && local.lastIndexOf('.') > 0)
                return local.substring(0, local.lastIndexOf('.') + 1);
        } catch (Exception ignored) {
        }
        return knownIp.substring(0, knownIp.lastIndexOf('.') + 1);
    }

    // Prova de senha via ONVIF GetStreamUri (GetProfiles + GetStreamUri).
    // NESTE firmware NAO prova nada: o servico ONVIF responde sem
    // validar senha, entao uma camera errada tambem "responde o endereco
    // do stream". Registra-se o resultado so como diagnostico; a decisao
    // usa apenas o RTSP (proofOk).
    static void probeStreamAuth(ScanHit hit, String ip, String user, String pass) {
        try {
            String uri = onvifStreamUri(ip, user, pass, false);
            if (uri != null && uri.startsWith("rtsp://")) {
                hit.streamOk = true;
                hit.streamNote = "respondeu o endereco do stream (nao prova senha neste firmware)";
            } else {
                hit.streamNote = "resposta sem endereco de stream";
            }
        } catch (Exception e) {
            String m = e.getMessage() == null ? "" : e.getMessage();
            if (m.equals("sem perfis") || m.equals("sem Uri"))
                hit.streamNote = "senha recusada no ONVIF (Fault/sem Uri)";
            else
                hit.streamNote = "erro no ONVIF (" + m + ")";
        }
    }

    // OPTIONS silencioso (sem log de sessao), igual ao optionsHandshake:
    // alguns servidores RTSP devolvem 400 para um DESCRIBE que chega
    // sem um OPTIONS antes na mesma conexao.
    private static void rtspOptionsQuiet(Rtsp rtsp, String uri, String user, String pass) throws Exception {
        String resp = rtsp.request("OPTIONS", uri, null);
        if (resp.contains("401")) {
            String realm = grab(resp, "realm=\"", "\"");
            String nonce = grab(resp, "nonce=\"", "\"");
            if (realm != null && nonce != null) {
                String ha1 = md5(user + ":" + realm + ":" + pass);
                String ha2 = md5("OPTIONS:" + uri);
                String response = md5(ha1 + ":" + nonce + ":" + ha2);
                rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                        + "\", nonce=\"" + nonce + "\", uri=\"" + uri
                        + "\", response=\"" + response + "\"";
            } else {
                rtsp.authHeader = "Basic " + Base64.encodeToString(
                        (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
            }
            resp = rtsp.request("OPTIONS", uri, null);
        }
        rtsp.authHeader = "";
        rtsp.session = "";
    }

    // A PROVA de senha: DESCRIBE RTSP com Digest (OPTIONS antes, como
    // no describeWithFallbacks). So a senha certa devolve 200: 401 apos
    // o Digest = senha recusada; 400 = pedido recusado pelo servidor
    // (URI/caminho malformado — NUNCA "senha errada", tenta variantes).
    // Uma conexao TCP reutilizada por URI para OPTIONS->DESCRIBE (nunca
    // um storm de conexoes); TEARDOWN/fechamento sempre no finally.
    // Antes da escada de estilos, um DESCRIBE ANONIMO de controle
    // classifica o RTSP: 200 anonimo = auth ausente (a camera nao impoe
    // autenticacao neste caminho — a senha nao pode ser provada nele);
    // 401 anonimo = auth imposta. O 200 anonimo NUNCA conta como prova.
    static void probeRtspAuth(Context ctx, int channel, ScanHit hit, String ip, String user, String pass) {
        probeRtspAuth(ctx, channel, hit, ip, user, pass, false);
    }

    static void probeRtspAuth(Context ctx, int channel, ScanHit hit, String ip, String user, String pass,
                              boolean quick) {
        String[] uris = new String[]{
            "rtsp://" + ip + ":554/onvif1",
            "rtsp:/" + ip + "/onvif1",
            "rtsp://" + ip + ":554/onvif2",
        };
        // Mesmos estilos do record(): Basic preventivo e sem Accept sao
        // tentados aqui tambem — sem eles o probe nao provaria a senha
        // nesta camera (o DESCRIBE padrao devolve 400 mesmo com a senha
        // certa). O estilo vencedor fica guardado para o record().
        java.util.List<Integer> styles = describeStyleOrder(ctx, channel);
        if (quick) {
            // Caminho rapido (IP guardado): so /onvif1, estilo preferido
            // + padrao, timeout curto. Se falhar, a varredura completa decide.
            uris = new String[]{uris[0]};
            java.util.List<Integer> q = new java.util.ArrayList<>();
            if (!styles.isEmpty()) q.add(styles.get(0));
            if (!q.contains(DSTYLE_PLAIN)) q.add(DSTYLE_PLAIN);
            styles = q;
        }
        String lastNote = "sem resposta";
        for (int i = 0; i < uris.length; i++) {
            Rtsp rtsp = null;
            try {
                rtsp = openRtspTimeout(ip, 554, quick ? 4000 : 6000);
                try { rtspOptionsQuiet(rtsp, uris[0], user, pass); } catch (Exception ignored) {}
                // DESCRIBE anonimo de controle (mesma conexao): classifica
                // se este caminho impoe autenticacao. 200 aqui = auth
                // ausente; nunca e prova de senha.
                if (i == 0) {
                    try {
                        rtsp.authHeader = "";
                        String anon = rtsp.request("DESCRIBE", uris[i],
                                "Accept: application/sdp\r\n");
                        hit.anonDescribe = anonStatus(anon);
                        if (anon.contains("200")) {
                            hit.rtspAuth = "absent";
                            hit.sdpPresent = anon.contains("application/sdp");
                        } else if (anon.contains("401")) {
                            hit.rtspAuth = "enforced";
                        }
                    } catch (Exception ignored) {
                    }
                }
                for (int si = 0; si < styles.size(); si++) {
                    int style = styles.get(si);
                    try {
                        String resp = describeWithStyle(rtsp, uris[i], user, pass, style);
                        if (resp != null && resp.contains("200")) {
                            hit.rtspOk = true;
                            hit.sdpPresent = resp.contains("application/sdp");
                            hit.describeVariant = (i == 1 ? "rtsp:/ip/onvif1"
                                    : (i == 2 ? "absoluta /onvif2" : "absoluta /onvif1"))
                                    + " + " + describeStyleLabel(style);
                            hit.rtspNote = "DESCRIBE 200 (senha ACEITA, estilo: "
                                    + describeStyleLabel(style) + ")";
                            if (ctx != null) ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                                    .putInt("cam_ch" + channel + "_describe_style", style).apply();
                            return;
                        }
                        if (resp == null) lastNote = "sem resposta";
                        else if (resp.contains("401")) lastNote = "senha recusada (401)";
                        else if (resp.contains("400")) lastNote = "pedido recusado (400 — URI/caminho, nao senha)";
                        else {
                            String s = sanitizeResp(resp);
                            lastNote = "recusado: " + (s.length() > 120 ? s.substring(0, 120) : s);
                        }
                        lastNote += " [" + describeStyleLabel(style) + "]";
                    } catch (Exception e) {
                        String m = e.getMessage() == null ? "" : e.getMessage();
                        lastNote = "erro (" + (m.length() > 120 ? m.substring(0, 120) : m) + ")"
                                + " [" + describeStyleLabel(style) + "]";
                        try { rtsp.socket.close(); } catch (Exception ignored) {}
                        rtsp = openRtspTimeout(ip, 554, quick ? 4000 : 6000);
                        try { rtspOptionsQuiet(rtsp, uris[0], user, pass); } catch (Exception ignored) {}
                    }
                }
            } catch (Exception e) {
                String m = e.getMessage() == null ? "" : e.getMessage();
                lastNote = "erro (" + (m.length() > 120 ? m.substring(0, 120) : m) + ")";
            } finally {
                if (rtsp != null) {
                    try { rtsp.request("TEARDOWN", uris[i], null); } catch (Exception ignored) {}
                    try { rtsp.socket.close(); } catch (Exception ignored) {}
                }
            }
        }
        hit.rtspNote = lastNote;
    }

    private static String anonStatus(String resp) {
        if (resp == null) return "sem-resposta";
        if (resp.contains("200")) return "200";
        if (resp.contains("401")) return "401";
        if (resp.contains("400")) return "400";
        if (resp.contains("404")) return "404";
        String first = resp.split("\n")[0].trim();
        return first.length() > 40 ? first.substring(0, 40) : first;
    }

    // Descoberta + vinculo do canal a camera (relatorio §5b, com a
    // garantia de seguranca: MAC + prova DESCRIBE, ou offline).
    // Ordem: (0) ultimo IP visto, caminho rapido; (1) WS-Discovery
    // multicast; (2) varredura suave (5000, depois 554 nos que
    // responderam); (3) impressao digital ONVIF + prova RTSP por
    // candidata. Nunca adota "a primeira camera que respondeu", nunca
    // grava de um IP so porque ele responde, nunca adota uma camera
    // que outro canal ja reivindica.
    private static String findCameraIp(Context ctx, Session session, int channel, String knownIp,
                                       String user, String pass) {
        String runId = new SimpleDateFormat("HHmmss", Locale.US).format(new Date());
        try {
            String storedMac = storedMac(ctx, channel);
            boolean pin = pinPasswordOn(ctx, channel);
            String prefix;
            try {
                prefix = subnetPrefix(ctx, knownIp == null ? "" : knownIp);
            } catch (Exception e) {
                log(session, "Sem rede local para a varredura (IP local desconhecido).");
                session.status = "sem rede local";
                return null;
            }
            log(session, "Descoberta canal " + (channel + 1) + " [run " + runId + "]: "
                    + (storedMac.isEmpty()
                            ? "sem MAC registrado — primeira vinculacao sera pela senha"
                            : "MAC registrado " + storedMac)
                    + (pin ? " | senha fixada" : " | senha do canal") + ".");

            // ---- Passo 0: caminho rapido no ultimo IP visto ----
            // So vale se o MAC conferir E a senha for provada; um IP
            // pode ter sido reatribuido a outra camera.
            if (knownIp != null && !knownIp.isEmpty()) {
                log(session, "Passo 0: tentando o ultimo IP visto " + knownIp
                        + " (so vale se o MAC conferir E a senha for provada)...");
                ScanHit fast = tryCandidate(ctx, channel, knownIp, user, pass, null, true);
                log(session, fast.recordLine(runId));
                String verdict = adoptionVerdict(ctx, channel, storedMac, fast);
                if (verdict.equals("adopt") || verdict.equals("adopt-weak")) {
                    return adoptCandidate(ctx, session, channel, storedMac, fast);
                }
                log(session, "Passo 0 falhou em " + knownIp + ": " + verdictText(verdict, fast));
            }

            // ---- Passo 1: WS-Discovery (multicast ONVIF) ----
            WsResult ws = wsDiscovery(ctx, session, prefix);
            if (ws == null) ws = new WsResult();

            // ---- Passo 2: varredura suave na porta ONVIF 5000 ----
            // Concorrencia limitada (12) e timeout 600 ms: varredura
            // pesada trava estas cameras baratas e gera falsos 400.
            if (pin) log(session, "Senha fixada: varrendo " + prefix + "1-254 atras da camera, testando a senha IP por IP...");
            else log(session, "Varrendo " + prefix + "1-254 atras da camera (varredura suave)...");
            final java.util.List<String> responding = java.util.Collections.synchronizedList(
                    new java.util.ArrayList<String>());
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(12);
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(254);
            for (int i = 1; i < 255; i++) {
                final String candidate = prefix + i;
                pool.execute(new Runnable() {
                    @Override public void run() {
                        long ms = tcpProbeMs(candidate, 5000, 600);
                        if (ms >= 0) responding.add(candidate);
                        latch.countDown();
                    }
                });
            }
            pool.shutdown();
            while (!latch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (session.stopFlag) { pool.shutdownNow(); return null; }
            }
            if (session.stopFlag) return null;
            // Candidatas: quem respondeu 5000 + quem o WS-Discovery viu
            // (mesmo sem responder 5000 — o RTSP ainda pode provar).
            java.util.Set<String> candSet = new java.util.HashSet<>();
            candSet.addAll(responding);
            for (String wip : ws.ips)
                if (wip != null && wip.startsWith(prefix)) candSet.add(wip);
            if (knownIp != null && !knownIp.isEmpty()) candSet.remove(knownIp);
            final java.util.List<String> candidates = new java.util.ArrayList<>(candSet);
            java.util.Collections.sort(candidates, new java.util.Comparator<String>() {
                @Override public int compare(String a, String b) {
                    int la = Integer.parseInt(a.substring(a.lastIndexOf('.') + 1));
                    int lb = Integer.parseInt(b.substring(b.lastIndexOf('.') + 1));
                    return la - lb;
                }
            });
            if (candidates.isEmpty()) {
                log(session, "Varredura concluida: nenhuma camera respondeu na porta 5000 em "
                        + prefix + "1-254 e o WS-Discovery nao viu nenhuma. Confira se as cameras estao ligadas e no mesmo Wi-Fi.");
                session.status = "nenhuma camera na rede";
                return null;
            }
            log(session, "Varredura: " + candidates.size() + " candidata(s): " + joinIps(candidates)
                    + (ws.ips.isEmpty() ? "" : " (WS-Discovery viu: " + joinIps(ws.ips) + ")"));

            // ---- Passo 3: impressao digital + prova por candidata ----
            // 8 fios, com pequena pausa entre candidatas; sem SETUP/PLAY
            // na descoberta e sem nenhuma escrita ONVIF.
            final java.util.List<ScanHit> hits = java.util.Collections.synchronizedList(
                    new java.util.ArrayList<ScanHit>());
            java.util.concurrent.ExecutorService pool2 =
                    java.util.concurrent.Executors.newFixedThreadPool(8);
            final java.util.concurrent.CountDownLatch latch2 =
                    new java.util.concurrent.CountDownLatch(candidates.size());
            final WsResult wsFinal = ws;
            for (int k = 0; k < candidates.size(); k++) {
                final String candidate = candidates.get(k);
                final int stagger = k;
                pool2.execute(new Runnable() {
                    @Override public void run() {
                        try { Thread.sleep(50L * (stagger % 8)); } catch (InterruptedException ignored) {}
                        ScanHit hit = tryCandidate(ctx, channel, candidate, user, pass, wsFinal, false);
                        hits.add(hit);
                        latch2.countDown();
                    }
                });
            }
            pool2.shutdown();
            while (!latch2.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (session.stopFlag) { pool2.shutdownNow(); return null; }
            }
            if (session.stopFlag) return null;
            java.util.Collections.sort(hits, new java.util.Comparator<ScanHit>() {
                @Override public int compare(ScanHit a, ScanHit b) {
                    int la = Integer.parseInt(a.ip.substring(a.ip.lastIndexOf('.') + 1));
                    int lb = Integer.parseInt(b.ip.substring(b.ip.lastIndexOf('.') + 1));
                    return la - lb;
                }
            });

            // ---- Decisao (garantia de seguranca) ----
            java.util.List<ScanHit> adoptable = new java.util.ArrayList<>();
            for (ScanHit hit : hits) {
                String verdict = adoptionVerdict(ctx, channel, storedMac, hit);
                hit.matchBasis = verdict.equals("adopt")
                        ? (hit.rtspAuth.equals("absent") ? "mac-only" : "mac+rtsp-proof")
                        : verdict.equals("adopt-weak") ? "password-only" : "none";
                log(session, hit.recordLine(runId));
                if (verdict.equals("adopt") || verdict.equals("adopt-weak")) {
                    adoptable.add(hit);
                } else {
                    log(session, "Candidata " + hit.ip + " descartada: " + verdictText(verdict, hit));
                }
            }
            if (adoptable.size() == 1) {
                return adoptCandidate(ctx, session, channel, storedMac, adoptable.get(0));
            }
            if (adoptable.size() > 1) {
                // Desempate pelo MAC registrado (so um pode ser a camera do canal).
                for (ScanHit hit : adoptable)
                    if (!storedMac.isEmpty() && storedMac.equalsIgnoreCase(hit.mac))
                        return adoptCandidate(ctx, session, channel, storedMac, hit);
                StringBuilder sb = new StringBuilder();
                for (ScanHit h : adoptable) sb.append(h.ip).append(" ");
                log(session, "Varias cameras provaram a senha (" + sb.toString().trim()
                        + ") e nenhuma confere com o MAC registrado — nenhuma foi adotada. "
                        + "Cada camera precisa da sua propria senha no app Yoosee.");
                session.status = "varias cameras com a mesma senha";
                return null;
            }
            log(session, "Nenhuma camera na rede foi identificada como a deste canal "
                    + "(MAC registrado " + (storedMac.isEmpty() ? "ausente" : storedMac)
                    + " + prova DESCRIBE). O canal fica OFFLINE — vazio e melhor que trocado. "
                    + "Confira a senha do canal e se a camera esta ligada.");
            session.status = "camera nao encontrada; canal offline";
            return null;
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String joinIps(java.util.List<String> ips) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ips.size(); i++) {
            if (i > 0) sb.append(" ");
            sb.append(ips.get(i));
        }
        return sb.toString();
    }

    // Sonda TCP com timeout; devolve os ms ou -1 (fechado/timeout).
    private static long tcpProbeMs(String ip, int port, int timeoutMs) {
        Socket probe = new Socket();
        long start = System.currentTimeMillis();
        try {
            probe.connect(new java.net.InetSocketAddress(ip, port), timeoutMs);
            return System.currentTimeMillis() - start;
        } catch (Exception ignored) {
            return -1;
        } finally {
            try { probe.close(); } catch (Exception ignored) {}
        }
    }

    // Uma candidata: TCP 5000/554, impressao digital ONVIF e prova RTSP.
    // Nunca registra senha, Authorization, nonce ou URL com credenciais.
    private static ScanHit tryCandidate(Context ctx, int channel, String ip, String user, String pass,
                                        WsResult ws, boolean quick) {
        ScanHit hit = new ScanHit(ip);
        if (ws != null && ws.ips.contains(ip)) {
            hit.wsSeen = true;
            hit.wsXAddr = ws.xaddrByIp.get(ip) == null ? "" : ws.xaddrByIp.get(ip);
            hit.wsScopeMac = ws.scopeMacByIp.get(ip) == null ? "" : ws.scopeMacByIp.get(ip);
        }
        long ms5000 = tcpProbeMs(ip, 5000, quick ? 400 : 600);
        hit.tcp5000 = ms5000 >= 0;
        hit.tcp5000Ms = ms5000;
        hit.tcp554 = tcpProbeMs(ip, 554, quick ? 400 : 600) >= 0;
        try {
            Fingerprint fp = fingerprintCamera(ip, user, pass);
            hit.mac = fp.mac;
            hit.serial = fp.serial;
            hit.manufacturer = fp.manufacturer;
            hit.model = fp.model;
            hit.firmware = fp.firmware;
            hit.identity = fp.rawIdentity();
            hit.identityWeak = fp.mac.isEmpty();
        } catch (Exception ignored) {
        }
        try {
            hit.infoOk = onvifInfoOk(ip, user, pass);
            if (!quick) probeStreamAuth(hit, ip, user, pass);
        } catch (Exception ignored) {
        }
        try {
            probeRtspAuth(ctx, channel, hit, ip, user, pass, quick);
        } catch (Exception ignored) {
        }
        return hit;
    }

    // Veredito de adocao de uma candidata — a garantia de seguranca:
    // "adopt" = MAC confere com o registrado (ou nao ha MAC registrado
    // ainda, e a prova de senha estabelece a primeira vinculacao) E
    // DESCRIBE 200 com a senha do canal, E nenhum outro canal reivindica
    // esse MAC. Qualquer outra coisa = nao adota, canal fica offline.
    static String adoptionVerdict(Context ctx, int channel, String storedMac, ScanHit hit) {
        if (!hit.proofOk()) return "no-proof";
        if (!storedMac.isEmpty()) {
            if (hit.mac.isEmpty()) return "mac-unreadable";
            if (!hit.mac.equalsIgnoreCase(storedMac)) return "mac-mismatch";
            return "adopt";
        }
        // Sem MAC registrado: primeira vinculacao pela prova de senha.
        if (!hit.mac.isEmpty()) {
            int claimedBy = otherChannelClaimsMac(ctx, channel, hit.mac);
            if (claimedBy >= 0) return "claimed-by-other";
            return "adopt";
        }
        return "adopt-weak"; // prova de senha, mas sem MAC para capturar
    }

    static String verdictText(String verdict, ScanHit hit) {
        if (verdict.equals("mac-mismatch"))
            return MAC_MISMATCH_MSG + " (MAC encontrado: "
                    + (hit.mac.isEmpty() ? "nao lido" : hit.mac) + ") — canal fica OFFLINE.";
        if (verdict.equals("mac-unreadable"))
            return "MAC da camera nao pode ser lido neste IP — sem confirmar a identidade, o canal fica OFFLINE.";
        if (verdict.equals("no-proof"))
            return "senha nao provada (RTSP DESCRIBE: " + hit.rtspNote + ").";
        if (verdict.equals("claimed-by-other"))
            return "esta camera (MAC " + hit.mac + ") ja pertence a outro canal — nao adotada.";
        return verdict;
    }

    // Adota a candidata vencedora: registra o MAC na primeira vinculacao
    // (nunca sobrescreve um MAC ja registrado) e atualiza o ultimo IP
    // visto. O IP guardado e so lastSeenIp — a identidade e o MAC.
    static String adoptCandidate(Context ctx, Session session, int channel, String storedMac, ScanHit hit) {
        if (storedMac.isEmpty() && !hit.mac.isEmpty()) {
            storeMac(ctx, channel, hit.mac);
            log(session, "MAC " + hit.mac + " registrado para este canal (primeira vinculacao pela senha). "
                    + "Daqui em diante so esta camera (este MAC) vale para o canal.");
        }
        if (!hit.serial.isEmpty()) {
            ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                    .putString("cam_ch" + channel + "_serial", hit.serial).apply();
        }
        if (!hit.mac.isEmpty() && hit.rtspAuth.equals("absent")) {
            log(session, "Aviso: a camera em " + hit.ip + " NAO impoe autenticacao RTSP (DESCRIBE anonimo 200) — "
                    + "a senha nao pode ser provada nela; o vinculo vale pelo MAC " + hit.mac + ".");
        }
        if (hit.identityWeak)
            log(session, "Aviso: identidade fraca em " + hit.ip + " (MAC nao lido) — vinculo pela senha apenas; "
                    + "o MAC sera capturado na proxima reconexao.");
        ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                .putString("cam_ch" + channel + "_ip", hit.ip).apply();
        log(session, "Camera confirmada para o canal " + (channel + 1) + " em " + hit.ip
                + " (MAC " + (hit.mac.isEmpty() ? "nao lido" : hit.mac)
                + " + DESCRIBE 200, " + hit.describeVariant + ").");
        return hit.ip;
    }

    private static class WsResult {
        java.util.List<String> ips = new java.util.ArrayList<>();
        Map<String, String> xaddrByIp = new HashMap<>();
        Map<String, String> scopeMacByIp = new HashMap<>();
    }

    // Passo 1 — WS-Discovery: Probe multicast ONVIF (239.255.255.250:3702,
    // tipo NetworkVideoTransmitter). Precisa do MulticastLock, senao o
    // Android descarta o multicast em silencio. 3 probes em ~4s; coleta
    // XAddrs + MAC de scopes. Nem toda Yoosee responde — por isso a
    // varredura suave continua existindo como retaguarda.
    private static WsResult wsDiscovery(Context ctx, Session session, String prefix) {
        WsResult result = new WsResult();
        WifiManager.MulticastLock lock = null;
        MulticastSocket sock = null;
        try {
            if (ctx != null) {
                try {
                    WifiManager wm = (WifiManager) ctx.getApplicationContext()
                            .getSystemService(Context.WIFI_SERVICE);
                    if (wm != null) {
                        lock = wm.createMulticastLock("cam-ws-discovery");
                        lock.setReferenceCounted(true);
                        lock.acquire();
                    }
                } catch (Exception ignored) {
                }
            }
            sock = new MulticastSocket();
            sock.setSoTimeout(1300);
            InetAddress group = InetAddress.getByName("239.255.255.250");
            try { sock.joinGroup(group); } catch (Exception ignored) {}
            long deadline = System.currentTimeMillis() + 4200;
            for (int probe = 0; probe < 3; probe++) {
                String id = UUID.randomUUID().toString();
                String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                        + "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\" "
                        + "xmlns:a=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" "
                        + "xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\">"
                        + "<s:Header><a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action>"
                        + "<a:MessageID>urn:uuid:" + id + "</a:MessageID>"
                        + "<a:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To></s:Header>"
                        + "<s:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></s:Body></s:Envelope>";
                byte[] data = xml.getBytes("UTF-8");
                sock.send(new DatagramPacket(data, data.length, group, 3702));
                while (System.currentTimeMillis() < deadline) {
                    byte[] buf = new byte[8192];
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    try {
                        sock.receive(pkt);
                    } catch (java.net.SocketTimeoutException e) {
                        break;
                    }
                    String resp = new String(pkt.getData(), 0, pkt.getLength(), "UTF-8");
                    java.util.regex.Matcher xm = java.util.regex.Pattern
                            .compile("http://(\\d+\\.\\d+\\.\\d+\\.\\d+):(\\d+)").matcher(resp);
                    String foundIp = null;
                    while (xm.find()) {
                        foundIp = xm.group(1);
                        if (!result.ips.contains(foundIp)) result.ips.add(foundIp);
                        if (!result.xaddrByIp.containsKey(foundIp))
                            result.xaddrByIp.put(foundIp, "http://" + foundIp + ":" + xm.group(2));
                    }
                    java.util.regex.Matcher sm = java.util.regex.Pattern
                            .compile("onvif://www\\.onvif\\.org/mac/([0-9A-Fa-f:]{17})").matcher(resp);
                    if (foundIp != null && sm.find()) {
                        String scopeMac = normalizeMac(sm.group(1));
                        if (!scopeMac.isEmpty() && !result.scopeMacByIp.containsKey(foundIp))
                            result.scopeMacByIp.put(foundIp, scopeMac);
                    }
                }
                if (System.currentTimeMillis() >= deadline) break;
            }
            if (result.ips.isEmpty()) {
                log(session, "WS-Discovery: nenhuma camera respondeu ao multicast "
                        + "(algumas Yoosee nao respondem — a varredura cobre).");
            } else {
                log(session, "WS-Discovery: " + result.ips.size() + " camera(s) responderam: "
                        + joinIps(result.ips));
            }
        } catch (Exception e) {
            log(session, "WS-Discovery falhou (" + (e.getMessage() == null ? "" : e.getMessage())
                    + ") — seguindo para a varredura.");
        } finally {
            if (sock != null) {
                try { sock.leaveGroup(InetAddress.getByName("239.255.255.250")); } catch (Exception ignored) {}
                try { sock.close(); } catch (Exception ignored) {}
            }
            if (lock != null) {
                try { if (lock.isHeld()) lock.release(); } catch (Exception ignored) {}
            }
        }
        return result;
    }

    // Compara identidades "MAC|serial": so declara "camera diferente"
    // quando um campo presente dos dois lados discorda. Se um lado nao
    // informou MAC ou serial (Yoosee as vezes devolve serial vazio), a
    // comparacao e inconclusiva e nao bloqueia.
    static boolean identityMatches(String saved, String found) {
        if (saved == null || saved.isEmpty() || found == null || found.isEmpty()) return true;
        String savedMac = macPart(saved), foundMac = macPart(found);
        if (!savedMac.isEmpty() && !foundMac.isEmpty()
                && !savedMac.equalsIgnoreCase(foundMac)) return false;
        String savedSerial = serialPart(saved), foundSerial = serialPart(found);
        if (!savedSerial.isEmpty() && !foundSerial.isEmpty()
                && !savedSerial.equals(foundSerial)) return false;
        return true;
    }

    private static String macPart(String identity) {
        for (String part : identity.split("\\|"))
            if (part.contains(":")) return part.trim();
        return "";
    }

    private static String serialPart(String identity) {
        String[] parts = identity.split("\\|");
        return parts.length > 1 ? parts[parts.length - 1].trim() : "";
    }

    private static String cameraIdentity(String ip, String user, String pass) {
        return fingerprintCamera(ip, user, pass).rawIdentity();
    }

    private static String extractTag(String xml, String tag) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("<[^>]*" + tag + "[^>]*>([^<]+)<").matcher(xml);
        return m.find() ? m.group(1).trim() : "";
    }

    // ---------- DESCRIBE robusto (Yoosee / RtspServer barato) ----------
    static class Variant {
        int kind; String uri; String label;
        Variant(int kind, String uri, String label) { this.kind = kind; this.uri = uri; this.label = label; }
    }

    static class DescribeResult {
        Rtsp rtsp; String resp; String uri; String label;
        DescribeResult(Rtsp rtsp, String resp, String uri, String label) {
            this.rtsp = rtsp; this.resp = resp; this.uri = uri; this.label = label;
        }
    }

    static String sanitizeUrl(String url) {
        if (url == null) return "";
        return url.replaceAll("://[^@/]+@", "://");
    }

    // Percent-encode de usuario/senha para embutir numa URL (RFC 3986):
    // tudo que nao for "unreserved" vira %XX, em UTF-8. Sem isso, uma
    // senha com @ : / # ? quebra o parse da URI e o servidor devolve 400.
    static String encodeUserinfo(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        try {
            for (byte b : s.getBytes("UTF-8")) {
                int c = b & 0xFF;
                if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '-' || c == '_' || c == '.' || c == '~') sb.append((char) c);
                else sb.append(String.format("%%%02X", c));
            }
        } catch (Exception ignored) {}
        return sb.toString();
    }

    // Devolve a URL com o userinfo (se houver) percent-encoded; sem
    // userinfo, devolve a URL como esta. Nunca se envia usuario/senha
    // crus numa linha de requisicao RTSP.
    static String encodeUserinfoInUrl(String url) {
        if (url == null) return "";
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return url;
        int slashAfter = url.indexOf('/', schemeEnd + 3);
        int at = url.lastIndexOf('@', slashAfter < 0 ? url.length() : slashAfter);
        if (at <= schemeEnd) return url;
        String userinfo = url.substring(schemeEnd + 3, at);
        int colon = userinfo.indexOf(':');
        String enc = colon < 0 ? encodeUserinfo(userinfo)
                : encodeUserinfo(userinfo.substring(0, colon)) + ":"
                        + encodeUserinfo(userinfo.substring(colon + 1));
        return url.substring(0, schemeEnd + 3) + enc + url.substring(at);
    }

    // Extrai host e caminho de uma URL RTSP, ignorando qualquer
    // userinfo embutido (que pode conter @ na senha e confundir regex).
    // Retorna {host, path}; usa o IP do canal se a URL nao trouxer host.
    static String[] parseRtspHostPath(String url, String ip) {
        String clean = url == null ? "" : url.trim();
        int schemeEnd = clean.indexOf("://");
        if (schemeEnd >= 0) {
            int slashAfter = clean.indexOf('/', schemeEnd + 3);
            int at = clean.lastIndexOf('@', slashAfter < 0 ? clean.length() : slashAfter);
            if (at > schemeEnd) clean = clean.substring(0, schemeEnd + 3) + clean.substring(at + 1);
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^rtsp://([^:/]+)(?::(\\d+))?(/.*)?$").matcher(clean);
        String host = ip;
        String path = "/onvif1";
        if (m.find()) {
            if (m.group(1) != null && !m.group(1).isEmpty()) host = m.group(1);
            if (m.group(3) != null && !m.group(3).isEmpty()) path = m.group(3);
        }
        return new String[]{host, path};
    }

    // A forma padrao absoluta COM porta e SEM usuario: a URI usada no
    // OPTIONS e a primeira tentativa de DESCRIBE.
    static String absoluteNoUserinfoUri(String url, String ip) {
        String[] hp = parseRtspHostPath(url, ip);
        return "rtsp://" + hp[0] + ":554" + hp[1];
    }

    private static String sanitizeResp(String resp) {
        if (resp == null) return "";
        String r = sanitizeUrl(resp).replace("\n", " / ").replace("\r", "");
        return r.length() > 600 ? r.substring(0, 600) + "..." : r;
    }

    private static Rtsp openRtsp(String ip, int port) throws Exception {
        return openRtspTimeout(ip, port, 10000);
    }

    private static Rtsp openRtspTimeout(String ip, int port, int timeoutMs) throws Exception {
        Rtsp rtsp = new Rtsp();
        rtsp.socket = new Socket();
        rtsp.socket.connect(new java.net.InetSocketAddress(ip, port), timeoutMs);
        rtsp.socket.setSoTimeout(timeoutMs);
        rtsp.reader = new BufferedReader(new InputStreamReader(rtsp.socket.getInputStream(), "UTF-8"));
        rtsp.out = rtsp.socket.getOutputStream();
        return rtsp;
    }

    // Formas de DESCRIBE, em ordem. 7=absoluta COM porta e SEM usuario
    // (rtsp://ip:554/onvif1) — a forma padrao, tentada PRIMEIRO agora:
    // ela nunca tinha sido tentada, e e a que o servidor Yoosee mais
    // provavelmente aceita. O servidor devolve 400 para a URL com
    // usuario/senha embutidos (pior se a senha tiver caracteres
    // especiais como @ : / # ?, que quebram o parse da URI) e fecha a
    // conexao para a forma sem porta. A autenticacao vai SEMPRE pelo
    // cabecalho Authorization (Digest apos 401), nunca crua na URL.
    // 0=URL original absoluta (userinfo percent-encoded), 1=somente o
    // caminho, 2="rtsp:/ip/caminho" (estilo BlueIris/Yoosee),
    // 3=absoluta sem porta/usuario, 4=absoluta com usuario/senha
    // (percent-encoded), 5/6=mesmas formas no /onvif2, 8=absoluta com
    // porta e sem usuario no /onvif2.
    static java.util.List<Variant> buildDescribeVariants(String url, String ip,
            String user, String pass, int prefKind) {
        String[] hp = parseRtspHostPath(url, ip);
        String host = hp[0];
        String path = hp[1];
        String path2 = path.startsWith("/onvif1") ? "/onvif2" + path.substring(7) : null;
        java.util.List<Variant> out = new java.util.ArrayList<>();
        addVariant(out, 7, "rtsp://" + host + ":554" + path, "absoluta com porta e sem usuario");
        addVariant(out, 0, encodeUserinfoInUrl(url), "URL original (absoluta)");
        addVariant(out, 1, path, "somente o caminho (" + path + ")");
        addVariant(out, 2, "rtsp:/" + host + path, "rtsp:/ip/caminho (estilo BlueIris/Yoosee)");
        addVariant(out, 3, "rtsp://" + host + path, "absoluta sem porta e sem usuario");
        if (user != null && !user.isEmpty())
            addVariant(out, 4, "rtsp://" + encodeUserinfo(user) + ":"
                    + encodeUserinfo(pass == null ? "" : pass)
                    + "@" + host + ":554" + path, "absoluta com usuario e senha");
        if (path2 != null) {
            addVariant(out, 5, path2, "somente o caminho (" + path2 + ")");
            addVariant(out, 6, "rtsp:/" + host + path2, "rtsp:/ip/onvif2");
            addVariant(out, 8, "rtsp://" + host + ":554" + path2,
                    "absoluta com porta e sem usuario (/onvif2)");
        }
        if (prefKind >= 0) {
            java.util.List<Variant> first = new java.util.ArrayList<>();
            java.util.List<Variant> rest = new java.util.ArrayList<>();
            for (Variant v : out) (v.kind == prefKind ? first : rest).add(v);
            first.addAll(rest);
            return first;
        }
        return out;
    }

    private static void addVariant(java.util.List<Variant> out, int kind, String uri, String label) {
        if (uri == null || uri.isEmpty()) return;
        for (Variant v : out) if (v.uri.equals(uri)) return;
        out.add(new Variant(kind, uri, label));
    }

    // Estilos de DESCRIBE (foto do console 11/12/2026 12:06): o OPTIONS
    // na mesma URI/conexao devolve 200, mas TODO DESCRIBE devolve 400 —
    // entao a forma da URI NAO era a causa. O que muda entre o OPTIONS
    // (200) e o DESCRIBE (400): o DESCRIBE vai sem Authorization e COM
    // o cabecalho "Accept: application/sdp". Hipoteses: (a) este servidor
    // exige autenticacao no DESCRIBE mas devolve 400 em vez de 401 quando
    // ela falta — nosso codigo so autenticava apos um 401, entao nunca
    // mandava a senha; (b) o cabecalho Accept e rejeitado por ele. Por
    // isso o DESCRIBE agora tenta, para cada forma de URI: sem auth +
    // com Accept (0), Basic preventivo + com Accept (1), sem auth + sem
    // Accept (2), Basic preventivo + sem Accept (3). O estilo que
    // funcionar fica guardado por canal (cam_ch<i>_describe_style) e e
    // tentado primeiro da proxima vez.
    static final int DSTYLE_PLAIN = 0;
    static final int DSTYLE_BASIC = 1;
    static final int DSTYLE_NO_ACCEPT = 2;
    static final int DSTYLE_BASIC_NO_ACCEPT = 3;

    static String describeStyleLabel(int style) {
        switch (style) {
            case DSTYLE_BASIC: return "Basic preventivo";
            case DSTYLE_NO_ACCEPT: return "sem Accept";
            case DSTYLE_BASIC_NO_ACCEPT: return "Basic preventivo sem Accept";
            default: return "padrao";
        }
    }

    static java.util.List<Integer> describeStyleOrder(Context ctx, int channel) {
        int pref = ctx == null ? -1 : ctx.getSharedPreferences("nas", Context.MODE_PRIVATE)
                .getInt("cam_ch" + channel + "_describe_style", -1);
        java.util.List<Integer> order = new java.util.ArrayList<>();
        if (pref >= 0 && pref <= 3) order.add(pref);
        int[] all = new int[]{DSTYLE_PLAIN, DSTYLE_BASIC, DSTYLE_NO_ACCEPT, DSTYLE_BASIC_NO_ACCEPT};
        for (int i = 0; i < all.length; i++) if (!order.contains(all[i])) order.add(all[i]);
        return order;
    }

    private static String describeWithStyle(Rtsp rtsp, String uri, String user, String pass, int style) throws Exception {
        boolean basic = style == DSTYLE_BASIC || style == DSTYLE_BASIC_NO_ACCEPT;
        boolean accept = style == DSTYLE_PLAIN || style == DSTYLE_BASIC;
        rtsp.authHeader = basic ? "Basic " + Base64.encodeToString(
                (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP) : "";
        String resp = rtsp.request("DESCRIBE", uri, accept ? "Accept: application/sdp\r\n" : null);
        if (resp.contains("401")) {
            String realm = grab(resp, "realm=\"", "\"");
            String nonce = grab(resp, "nonce=\"", "\"");
            if (realm != null && nonce != null) {
                String ha1 = md5(user + ":" + realm + ":" + pass);
                String ha2 = md5("DESCRIBE:" + uri);
                String response = md5(ha1 + ":" + nonce + ":" + ha2);
                rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                        + "\", nonce=\"" + nonce + "\", uri=\"" + uri
                        + "\", response=\"" + response + "\"";
            } else {
                rtsp.authHeader = "Basic " + Base64.encodeToString(
                        (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
            }
            resp = rtsp.request("DESCRIBE", uri, accept ? "Accept: application/sdp\r\n" : null);
        }
        return resp;
    }

    private static String describeOnce(Rtsp rtsp, String uri, String user, String pass) throws Exception {
        return describeWithStyle(rtsp, uri, user, pass, DSTYLE_PLAIN);
    }

    // OPTIONS antes do primeiro DESCRIBE, como fazem BlueIris/VLC:
    // alguns servidores RTSP devolvem 400 para um DESCRIBE que chega
    // sem um OPTIONS antes na mesma conexao. Negocia Digest/Basic se
    // vier 401 (a senha vai so no cabecalho Authorization, nunca na
    // URI). Melhor esforco: se falhar, o DESCRIBE ainda e tentado.
    private static void optionsHandshake(Session session, Rtsp rtsp, String uri,
                                         String user, String pass) throws Exception {
        String resp = rtsp.request("OPTIONS", uri, null);
        if (resp.contains("401")) {
            String realm = grab(resp, "realm=\"", "\"");
            String nonce = grab(resp, "nonce=\"", "\"");
            if (realm != null && nonce != null) {
                String ha1 = md5(user + ":" + realm + ":" + pass);
                String ha2 = md5("OPTIONS:" + uri);
                String response = md5(ha1 + ":" + nonce + ":" + ha2);
                rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                        + "\", nonce=\"" + nonce + "\", uri=\"" + uri
                        + "\", response=\"" + response + "\"";
            } else {
                rtsp.authHeader = "Basic " + Base64.encodeToString(
                        (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP);
            }
            resp = rtsp.request("OPTIONS", uri, null);
        }
        log(session, "OPTIONS (" + sanitizeUrl(uri) + "): " + sanitizeResp(resp));
        rtsp.authHeader = ""; // o DESCRIBE faz sua propria negociacao
        rtsp.session = ""; // a sessao do OPTIONS nao vale para o DESCRIBE
    }

    private static DescribeResult describeWithFallbacks(Session session, Context ctx, String ip,
            String url, String user, String pass, java.util.List<Variant> variants) throws Exception {
        java.util.regex.Matcher pm = java.util.regex.Pattern
                .compile("^rtsp://(?:[^@/]+@)?[^:/]+:(\\d+)/").matcher(url == null ? "" : url);
        int port = pm.find() ? Integer.parseInt(pm.group(1)) : 554;
        String lastResp = "";
        String optionsUri = absoluteNoUserinfoUri(url, ip);
        Rtsp rtsp = openRtsp(ip, port);
        try {
            optionsHandshake(session, rtsp, optionsUri, user, pass);
        } catch (Exception e) {
            log(session, "OPTIONS falhou: " + (e.getMessage() == null ? "" : e.getMessage()));
            try { rtsp.socket.close(); } catch (Exception ignored) {}
            rtsp = openRtsp(ip, port);
            try {
                optionsHandshake(session, rtsp, optionsUri, user, pass);
            } catch (Exception ignored) {
                // Segue para o DESCRIBE mesmo sem OPTIONS.
            }
        }
        // Mesma conexao do OPTIONS e reutilizada no DESCRIBE (o OPTIONS
        // que acabou de dar 200 foi nela); so reabre se a conexao cair.
        java.util.List<Integer> styles = describeStyleOrder(ctx, session.channel);
        for (Variant v : variants) {
            for (int si = 0; si < styles.size(); si++) {
                int style = styles.get(si);
                String vlabel = v.label + " + " + describeStyleLabel(style);
                try {
                    log(session, "Tentando DESCRIBE (" + vlabel + "): DESCRIBE "
                            + sanitizeUrl(v.uri) + " RTSP/1.0");
                    String resp = describeWithStyle(rtsp, v.uri, user, pass, style);
                    if (resp.contains("200")) {
                        ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                                .putInt("cam_ch" + session.channel + "_describe_kind", v.kind)
                                .putInt("cam_ch" + session.channel + "_describe_style", style).apply();
                        return new DescribeResult(rtsp, resp, v.uri, vlabel);
                    }
                    lastResp = resp;
                    log(session, "DESCRIBE recusado (" + vlabel + "): " + sanitizeResp(resp));
                } catch (Exception e) {
                    lastResp = e.getMessage() == null ? "" : e.getMessage();
                    log(session, "DESCRIBE falhou (" + vlabel + "): " + lastResp);
                    try { rtsp.socket.close(); } catch (Exception ignored) {}
                    rtsp = openRtsp(ip, port);
                    try {
                        optionsHandshake(session, rtsp, optionsUri, user, pass);
                    } catch (Exception ignored) {
                        // Segue para o DESCRIBE mesmo sem OPTIONS.
                    }
                }
            }
        }
        try { rtsp.socket.close(); } catch (Exception ignored) {}
        throw new Exception("Camera recusou o DESCRIBE em todas as formas. Ultima resposta: "
                + sanitizeResp(lastResp));
    }

    // ---------- RTSP ----------
    private static class Rtsp {
        Socket socket;
        BufferedReader reader;
        OutputStream out;
        int cseq = 0;
        String session = "";
        String authHeader = "";
        String base;

        String request(String method, String url, String extra) throws Exception {
            cseq++;
            StringBuilder sb = new StringBuilder();
            sb.append(method).append(" ").append(url).append(" RTSP/1.0\r\n");
            sb.append("CSeq: ").append(cseq).append("\r\n");
            sb.append("User-Agent: MeuAndroidCam\r\n");
            if (!session.isEmpty()) sb.append("Session: ").append(session).append("\r\n");
            if (!authHeader.isEmpty()) sb.append("Authorization: ").append(authHeader).append("\r\n");
            if (extra != null) sb.append(extra);
            sb.append("\r\n");
            out.write(sb.toString().getBytes("UTF-8"));
            out.flush();
            String status = reader.readLine();
            if (status == null) throw new Exception("Camera fechou a conexao");
            StringBuilder headers = new StringBuilder(status).append("\n");
            int len = 0;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                headers.append(line).append("\n");
                String low = line.toLowerCase(Locale.US);
                if (low.startsWith("content-length:"))
                    len = Integer.parseInt(line.substring(15).trim());
                if (low.startsWith("session:"))
                    session = line.substring(8).trim().split(";")[0];
            }
            String body = "";
            if (len > 0) {
                char[] buf = new char[len];
                int read = 0;
                while (read < len) {
                    int n = reader.read(buf, read, len - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read);
            }
            return headers.toString() + "\n" + body;
        }
    }

    private static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void record(final Session session, Context ctx, String name, String ip, String user,
                               String pass, String stream, String baseDir) throws Exception {
        if (ip == null || ip.trim().isEmpty())
            throw new Exception("IP do canal vazio — configure o IP ou marque 'Fixar senha' para a varredura achar a camera.");
        String path = stream.startsWith("/") ? stream : "/" + stream;
        String url = "rtsp://" + ip + ":554" + path;
        // Igual ao IP Cam Viewer (Generic ONVIF): pergunta pra camera, na
        // porta ONVIF 5000, qual e o endereco real do stream.
        try {
            String onvifUrl = onvifStreamUri(ip, user, pass, path.contains("2"));
            if (onvifUrl != null && onvifUrl.startsWith("rtsp://")) {
                url = onvifUrl;
                log(session, "ONVIF respondeu o endereco do stream.");
            }
        } catch (Exception e) {
            log(session, "ONVIF nao respondeu (" + e.getMessage() + "), usando endereco padrao.");
        }
        // PORTAO DE IDENTIDADE (garantia de seguranca): antes de qualquer
        // DESCRIBE/SETUP, confirma que a camera neste IP E a deste canal.
        // MAC registrado e diferente = OUTRA camera: nao grava, nao
        // sobrescreve o MAC registrado, aborta (o loop de reconexao vai
        // procurar a camera certa; o canal fica OFFLINE em vez de trocar).
        // Sem MAC registrado ainda, a prova de senha (DESCRIBE, abaixo)
        // decide a primeira vinculacao e o MAC e capturado depois dela.
        Fingerprint fp = fingerprintCamera(ip, user, pass);
        String storedMac = storedMac(ctx, session.channel);
        if (!storedMac.isEmpty()) {
            if (fp.mac.isEmpty())
                throw new Exception("identidade da camera em " + ip
                        + " nao confirmada (MAC nao lido) — gravacao bloqueada para nao trocar de camera");
            if (!fp.mac.equalsIgnoreCase(storedMac)) {
                log(session, MAC_MISMATCH_MSG + " (MAC em " + ip + ": " + fp.mac
                        + "; MAC registrado: " + storedMac + ") — gravacao bloqueada.");
                throw new Exception(MAC_MISMATCH_MSG);
            }
            log(session, "Identidade confirmada: MAC " + fp.mac + " confere com o registrado.");
        } else if (!fp.mac.isEmpty()) {
            log(session, "Sem MAC registrado ainda — a prova de senha (DESCRIBE) vai decidir; "
                    + "se aceita, o MAC " + fp.mac + " sera registrado para este canal.");
        } else {
            log(session, "Sem MAC registrado e MAC nao lido em " + ip
                    + " (identidade fraca) — a prova de senha (DESCRIBE) vai decidir.");
        }
        if (!fp.serial.isEmpty()) {
            ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                    .putString("cam_ch" + session.channel + "_serial", fp.serial).apply();
        }
        log(session, "Conectando em " + sanitizeUrl(url) + " ...");
        // DESCRIBE com tentativas em varias formas. Confirmado em
        // 11/12/2026: as senhas das cameras tem caracteres especiais, e
        // embutir a senha crua na URL quebra o parse da URI no servidor
        // RTSP barato da Yoosee (HiSilicon RtspServer) — por isso todo
        // DESCRIBE com usuario/senha na URL devolvia 400, enquanto o
        // ONVIF aceitava a mesma senha (ela vai no corpo SOAP, nunca
        // numa URL). A primeira forma agora e a absoluta COM porta e
        // SEM usuario (rtsp://ip:554/onvif1), com a senha so no
        // cabecalho Authorization (Digest apos 401), e um OPTIONS e
        // enviado antes do primeiro DESCRIBE, como fazem BlueIris/VLC.
        // Tenta cada forma uma vez, nesta ordem, e guarda a que
        // funcionou para tentar ela primeiro da proxima vez.
        // Correcao 11/12/2026 12:06: o OPTIONS devolve 200 na mesma URI
        // em que todo DESCRIBE devolve 400 — a forma da URI NAO era a
        // causa. O DESCRIBE vai sem Authorization e com Accept, e este
        // servidor parece exigir autenticacao no DESCRIBE sem desafiar
        // com 401 (ou rejeita o Accept). Por isso cada forma de URI
        // agora tenta tambem Basic preventivo e/ou sem Accept.
        int prefKind = ctx.getSharedPreferences("nas", Context.MODE_PRIVATE)
                .getInt("cam_ch" + session.channel + "_describe_kind", -1);
        java.util.List<Variant> variants = buildDescribeVariants(url, ip, user, pass, prefKind);
        DescribeResult dr = describeWithFallbacks(session, ctx, ip, url, user, pass, variants);
        Rtsp rtsp = dr.rtsp;
        String resp = dr.resp;
        url = dr.uri; // a forma aceita passa a ser usada no SETUP/PLAY
        rtsp.base = url;
        log(session, "DESCRIBE aceito com: " + dr.label);
        // Prova de senha OK (DESCRIBE 200): se ainda nao ha MAC registrado,
        // captura o MAC desta camera como identidade do canal (primeira
        // vinculacao). Um MAC ja registrado nunca e sobrescrito aqui.
        if (storedMac.isEmpty() && !fp.mac.isEmpty()) {
            storeMac(ctx, session.channel, fp.mac);
            log(session, "MAC " + fp.mac + " registrado para este canal (primeira vinculacao pela senha).");
        }
        String sdp = resp.substring(resp.indexOf("\n\n") + 2);
        log(session, "Camera respondeu. Preparando gravacao...");

        // faixa de video e parametros H.264
        String control = null;
        byte[] sps = null, pps = null, vps = null;
        boolean hevc = sdp.toUpperCase(Locale.US).contains("H265") || sdp.toUpperCase(Locale.US).contains("HEVC");
        boolean inVideo = false;
        for (String l : sdp.split("\n")) {
            l = l.trim();
            if (l.startsWith("m=video")) inVideo = true;
            else if (l.startsWith("m=")) inVideo = false;
            if (!inVideo) continue;
            if (l.startsWith("a=control:")) control = l.substring(10).trim();
            if (l.contains("sprop-vps=")) {
                vps = Base64.decode(l.substring(l.indexOf("sprop-vps=") + 10).split(";")[0].trim(), Base64.DEFAULT);
            }
            if (l.contains("sprop-sps=")) {
                sps = Base64.decode(l.substring(l.indexOf("sprop-sps=") + 10).split(";")[0].trim(), Base64.DEFAULT);
            }
            if (l.contains("sprop-pps=")) {
                pps = Base64.decode(l.substring(l.indexOf("sprop-pps=") + 10).split(";")[0].trim(), Base64.DEFAULT);
            }
            if (l.contains("sprop-parameter-sets=")) {
                String v = l.substring(l.indexOf("sprop-parameter-sets=") + 21).split(";")[0].trim();
                String[] parts = v.split(",");
                if (parts.length >= 2) {
                    sps = Base64.decode(parts[0], Base64.DEFAULT);
                    pps = Base64.decode(parts[1], Base64.DEFAULT);
                }
            }
        }
        String trackUrl;
        if (control == null || control.equals("*")) trackUrl = url;
        else if (control.startsWith("rtsp://")) trackUrl = control;
        else trackUrl = url + (url.endsWith("/") ? "" : "/") + control;

        DatagramSocket udp = new DatagramSocket();
        int clientPort = udp.getLocalPort();
        if (clientPort % 2 != 0) { udp.close(); udp = new DatagramSocket(clientPort + 1); clientPort++; }
        udp.setSoTimeout(5000);
        // digest precisa ser refeito por metodo/uri
        if (rtsp.authHeader.startsWith("Digest")) {
            String realm = grab(rtsp.authHeader, "realm=\"", "\"");
            String nonce = grab(rtsp.authHeader, "nonce=\"", "\"");
            String ha1 = md5(user + ":" + realm + ":" + pass);
            String ha2 = md5("SETUP:" + trackUrl);
            String response = md5(ha1 + ":" + nonce + ":" + ha2);
            rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                    + "\", nonce=\"" + nonce + "\", uri=\"" + trackUrl
                    + "\", response=\"" + response + "\"";
        }
        String setup = rtsp.request("SETUP", trackUrl,
                "Transport: RTP/AVP/UDP;unicast;client_port=" + clientPort + "-" + (clientPort + 1) + "\r\n");
        if (!setup.contains("200")) throw new Exception("SETUP recusado: " + setup.split("\n")[0]);
        if (rtsp.authHeader.startsWith("Digest")) {
            String realm = grab(rtsp.authHeader, "realm=\"", "\"");
            String nonce = grab(rtsp.authHeader, "nonce=\"", "\"");
            String ha1 = md5(user + ":" + realm + ":" + pass);
            String ha2 = md5("PLAY:" + url);
            String response = md5(ha1 + ":" + nonce + ":" + ha2);
            rtsp.authHeader = "Digest username=\"" + user + "\", realm=\"" + realm
                    + "\", nonce=\"" + nonce + "\", uri=\"" + url
                    + "\", response=\"" + response + "\"";
        }
        String play = rtsp.request("PLAY", url, "Range: npt=0.000-\r\n");
        if (!play.contains("200")) throw new Exception("PLAY recusado: " + play.split("\n")[0]);
        log(session, "Recebendo video da camera.");

        File base = (baseDir == null || baseDir.isEmpty())
                ? Environment.getExternalStorageDirectory() : new File(baseDir);
        // Gravacoes por CANAL (nunca por IP): o diretorio segue o numero
        // do canal + o nome da camera. Mesmo que outra camera venha a usar
        // este IP depois, ou que dois canais tenham o mesmo nome, os
        // arquivos nunca se misturam entre canais.
        File dir = new File(base,
                "MeuAndroidCam/canal" + (session.channel + 1) + "_"
                        + name.replaceAll("[^A-Za-z0-9_-]", "_"));
        dir.mkdirs();

        int[] wh = sps != null ? parseSps(sps) : new int[]{1280, 720};
        log(session, "Codec: " + (hevc ? "H.265" : "H.264") + "  Resolucao: " + wh[0] + "x" + wh[1]);
        session.cfgHevc = hevc;
        session.cfgVps = vps;
        session.cfgSps = sps;
        session.cfgPps = pps;
        session.cfgW = wh[0];
        session.cfgH = wh[1];
        session.hasConfig = true;
        FrameListener listener0 = LISTENERS[session.channel];
        if (listener0 != null) listener0.onConfig(hevc, vps, sps, pps, wh[0], wh[1]);

        MediaMuxer muxer = null;
        int track = -1;
        long segmentStart = 0;
        long firstTs = -1;
        ByteArrayOutputStream fuBuffer = new ByteArrayOutputStream();
        List<byte[]> pendingNals = new ArrayList<>();
        byte[] buf = new byte[65536];
        long lastPacket = System.currentTimeMillis();
        long lastKeepalive = System.currentTimeMillis();
        boolean announced = false;
        int segmentMaxFrame = 0;
        File segmentFile = null;
        long packetCount = 0;
        long frameCount = 0;
        long keyCount = 0;
        long streamStart = System.currentTimeMillis();
        long lastStats = System.currentTimeMillis();
        java.util.Set<Integer> nalTypes = new java.util.HashSet<>();

        while (!session.stopFlag) {
            DatagramPacket packet = new DatagramPacket(buf, buf.length);
            try {
                udp.receive(packet);
            } catch (Exception e) {
                if (System.currentTimeMillis() - lastPacket > 15000)
                    throw new Exception("Sem video da camera ha 15s (timeout)");
                continue;
            }
            lastPacket = System.currentTimeMillis();
            packetCount++;
            if (System.currentTimeMillis() - lastKeepalive > 30000) {
                lastKeepalive = System.currentTimeMillis();
                try { rtsp.request("OPTIONS", url, null); } catch (Exception ignored) {}
            }
            byte[] data = packet.getData();
            int len = packet.getLength();
            if (len < 12) continue;
            int cc = data[0] & 0x0F;
            boolean ext = (data[0] & 0x10) != 0;
            boolean marker = (data[1] & 0x80) != 0;
            long rtpTs = ((long) (data[4] & 0xFF) << 24) | ((data[5] & 0xFF) << 16)
                    | ((data[6] & 0xFF) << 8) | (data[7] & 0xFF);
            int offset = 12 + cc * 4;
            if (ext && len > offset + 4) {
                int extLen = ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
                offset += 4 + extLen * 4;
            }
            if (offset >= len) continue;
            int nalType = hevc ? ((data[offset] >> 1) & 0x3F) : (data[offset] & 0x1F);
            nalTypes.add(nalType);
            if (System.currentTimeMillis() - lastStats > 5000 && muxer == null) {
                lastStats = System.currentTimeMillis();
                log(session, "Pacotes: " + packetCount + "  quadros: " + frameCount
                        + "  chave: " + keyCount + "  tipos: " + nalTypes
                        + "  sps/pps: " + (sps != null) + "/" + (pps != null));
            }
            if (!hevc && nalType == 7) sps = Arrays.copyOfRange(data, offset, len);
            if (!hevc && nalType == 8) pps = Arrays.copyOfRange(data, offset, len);
            if (hevc && nalType == 32) vps = Arrays.copyOfRange(data, offset, len);
            if (hevc && nalType == 33) sps = Arrays.copyOfRange(data, offset, len);
            if (hevc && nalType == 34) pps = Arrays.copyOfRange(data, offset, len);

            if (hevc && nalType == 48) { // AP (aggregation)
                int p2 = offset + 2;
                while (p2 + 2 <= len) {
                    int n = ((data[p2] & 0xFF) << 8) | (data[p2 + 1] & 0xFF);
                    p2 += 2;
                    if (p2 + n > len) break;
                    byte[] nal = Arrays.copyOfRange(data, p2, p2 + n);
                    int t = (nal[0] >> 1) & 0x3F;
                    if (t == 32) vps = nal;
                    if (t == 33) sps = nal;
                    if (t == 34) pps = nal;
                    pendingNals.add(nal);
                    p2 += n;
                }
            } else if (hevc && nalType == 49) { // FU
                if (len < offset + 3) continue;
                int fuHeader = data[offset + 2] & 0xFF;
                boolean start = (fuHeader & 0x80) != 0;
                boolean end = (fuHeader & 0x40) != 0;
                if (start) {
                    fuBuffer.reset();
                    fuBuffer.write((data[offset] & 0x81) | ((fuHeader & 0x3F) << 1));
                    fuBuffer.write(data[offset + 1]);
                }
                fuBuffer.write(data, offset + 3, len - offset - 3);
                if (end) pendingNals.add(fuBuffer.toByteArray());
            } else if (hevc) {
                pendingNals.add(Arrays.copyOfRange(data, offset, len));
            } else if (nalType >= 1 && nalType <= 23) {
                pendingNals.add(Arrays.copyOfRange(data, offset, len));
            } else if (nalType == 24) { // STAP-A
                int p = offset + 1;
                while (p + 2 <= len) {
                    int n = ((data[p] & 0xFF) << 8) | (data[p + 1] & 0xFF);
                    p += 2;
                    if (p + n > len) break;
                    byte[] nal = Arrays.copyOfRange(data, p, p + n);
                    if ((nal[0] & 0x1F) == 7) sps = nal;
                    if ((nal[0] & 0x1F) == 8) pps = nal;
                    pendingNals.add(nal);
                    p += n;
                }
            } else if (nalType == 28) { // FU-A
                if (len < offset + 2) continue;
                int fuHeader = data[offset + 1] & 0xFF;
                boolean start = (fuHeader & 0x80) != 0;
                boolean end = (fuHeader & 0x40) != 0;
                if (start) {
                    fuBuffer.reset();
                    fuBuffer.write((data[offset] & 0xE0) | (fuHeader & 0x1F));
                }
                fuBuffer.write(data, offset + 2, len - offset - 2);
                if (end) pendingNals.add(fuBuffer.toByteArray());
            }

            if (!marker || pendingNals.isEmpty()) continue;
            frameCount++;

            // monta o frame (access unit) em Annex-B
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            boolean keyFrame = false;
            for (byte[] nal : pendingNals) {
                int t = hevc ? ((nal[0] >> 1) & 0x3F) : (nal[0] & 0x1F);
                if (hevc ? (t == 19 || t == 20) : t == 5) { keyFrame = true; keyCount++; }
                frame.write(new byte[]{0, 0, 0, 1});
                frame.write(nal);
            }
            pendingNals.clear();
            byte[] frameBytes = frame.toByteArray();
            if (frameBytes.length > segmentMaxFrame) segmentMaxFrame = frameBytes.length;
            FrameListener listener = LISTENERS[session.channel];
            if (listener != null) {
                long pts = firstTs < 0 ? 0 : (rtpTs - firstTs) * 1000000L / 90000L;
                listener.onFrame(frameBytes, keyFrame, Math.max(0, pts));
            }
            if (session.liveOnly) {
                if (firstTs < 0) firstTs = rtpTs;
                session.running = true;
                session.starting = false;
                continue;
            }

            if (muxer == null) {
                if (sps == null || pps == null) continue;
                if (!keyFrame && System.currentTimeMillis() - streamStart < 8000) continue;
                String stamp = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
                File file = new File(dir, stamp + ".mp4");
                segmentFile = file;
                segmentMaxFrame = 0;
                muxer = new MediaMuxer(file.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                MediaFormat format = MediaFormat.createVideoFormat(
                        hevc ? "video/hevc" : "video/avc", wh[0], wh[1]);
                if (hevc) {
                    ByteArrayOutputStream csd = new ByteArrayOutputStream();
                    if (vps != null) csd.write(annexB(vps));
                    csd.write(annexB(sps));
                    csd.write(annexB(pps));
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(csd.toByteArray()));
                } else {
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(annexB(sps)));
                    format.setByteBuffer("csd-1", ByteBuffer.wrap(annexB(pps)));
                }
                track = muxer.addTrack(format);
                muxer.start();
                segmentStart = System.currentTimeMillis();
                firstTs = rtpTs;
                session.currentFile = file.getName();
                session.running = true;
                session.starting = false;
                if (!announced) { log(session, "Gravando em MeuAndroidCam/" + dir.getName() + "/"); announced = true; }
                else log(session, "Novo segmento: " + file.getName());
                pruneOld(dir);
            }

            long ptsUs = (rtpTs - firstTs) * 1000000L / 90000L;
            if (ptsUs < 0) ptsUs = 0;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            info.set(0, frameBytes.length, ptsUs,
                    keyFrame ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0);
            try {
                muxer.writeSampleData(track, ByteBuffer.wrap(frameBytes), info);
                
            } catch (Exception e) {
                log(session, "Erro ao gravar frame: " + e.getMessage());
            }

            if (System.currentTimeMillis() - segmentStart > 60 * 1000 && keyFrame) {
                try { muxer.stop(); } catch (Exception ignored) {}
                muxer.release();
                muxer = null;
                if (session.motionOnly && segmentFile != null && segmentMaxFrame < 12000) {
                    segmentFile.delete();
                    log(session, "Segmento sem movimento descartado.");
                }
            }
        }
        if (muxer != null) {
            try { muxer.stop(); } catch (Exception ignored) {}
            muxer.release();
        }
        try { rtsp.request("TEARDOWN", url, null); } catch (Exception ignored) {}
        udp.close();
        rtsp.socket.close();
    }

    private static byte[] annexB(byte[] nal) {
        byte[] out = new byte[nal.length + 4];
        out[3] = 1;
        System.arraycopy(nal, 0, out, 4, nal.length);
        return out;
    }


    // ---------- ONVIF (porta 5000, igual ao Generic ONVIF do IP Cam Viewer) ----------
    static String onvifStreamUri(String ip, String user, String pass,
                                         boolean subStream) throws Exception {
        String profiles = onvifCall(ip, user, pass,
                "<trt:GetProfiles xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\"/>");
        java.util.List<String> tokens = new java.util.ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("Profiles[^>]*token=\"([^\"]+)\"").matcher(profiles);
        while (m.find()) tokens.add(m.group(1));
        if (tokens.isEmpty()) throw new Exception("sem perfis");
        String token = tokens.get(subStream && tokens.size() > 1 ? 1 : 0);
        String body = "<trt:GetStreamUri xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\">"
                + "<trt:StreamSetup><tt:Stream xmlns:tt=\"http://www.onvif.org/ver10/schema\">RTP-Unicast</tt:Stream>"
                + "<tt:Transport xmlns:tt=\"http://www.onvif.org/ver10/schema\"><tt:Protocol>UDP</tt:Protocol></tt:Transport></trt:StreamSetup>"
                + "<trt:ProfileToken>" + token + "</trt:ProfileToken></trt:GetStreamUri>";
        String resp = onvifCall(ip, user, pass, body);
        java.util.regex.Matcher um = java.util.regex.Pattern
                .compile("<[^>]*:?Uri>([^<]+)</").matcher(resp);
        if (!um.find()) throw new Exception("sem Uri");
        return um.group(1).replace("&amp;", "&").trim();
    }

    private static String onvifCall(String ip, String user, String pass, String body) throws Exception {
        byte[] nonce = new byte[16];
        new java.security.SecureRandom().nextBytes(nonce);
        String created = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                .format(new Date());
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(nonce);
        sha1.update(created.getBytes("UTF-8"));
        sha1.update(pass.getBytes("UTF-8"));
        String digest = Base64.encodeToString(sha1.digest(), Base64.NO_WRAP);
        String nonceB64 = Base64.encodeToString(nonce, Base64.NO_WRAP);
        String soap = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\">"
                + "<s:Header><Security xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\">"
                + "<UsernameToken><Username>" + user + "</Username>"
                + "<Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest\">"
                + digest + "</Password>"
                + "<Nonce EncodingType=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary\">"
                + nonceB64 + "</Nonce>"
                + "<Created xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\">"
                + created + "</Created></UsernameToken></Security></s:Header>"
                + "<s:Body>" + body + "</s:Body></s:Envelope>";
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                new java.net.URL("http://" + ip + ":5000/onvif/device_service").openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(6000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8");
        OutputStream os = conn.getOutputStream();
        os.write(soap.getBytes("UTF-8"));
        os.close();
        java.io.InputStream in = conn.getResponseCode() >= 400
                ? conn.getErrorStream() : conn.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while (in != null && (n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }


    // Foto atual da camera via ONVIF GetSnapshotUri (para o site ao vivo)
    public static byte[] snapshot(String ip, String user, String pass) throws Exception {
        String profiles = onvifCall(ip, user, pass,
                "<trt:GetProfiles xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\"/>");
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("Profiles[^>]*token=\"([^\"]+)\"").matcher(profiles);
        if (!m.find()) throw new Exception("sem perfis");
        String resp = onvifCall(ip, user, pass,
                "<trt:GetSnapshotUri xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\">"
                + "<trt:ProfileToken>" + m.group(1) + "</trt:ProfileToken></trt:GetSnapshotUri>");
        java.util.regex.Matcher um = java.util.regex.Pattern
                .compile("<[^>]*:?Uri>([^<]+)</").matcher(resp);
        if (!um.find()) throw new Exception("camera sem foto ONVIF");
        String uri = um.group(1).replace("&amp;", "&").trim();
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                new java.net.URL(uri).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(6000);
        conn.setRequestProperty("Authorization", "Basic " + Base64.encodeToString(
                (user + ":" + pass).getBytes("UTF-8"), Base64.NO_WRAP));
        java.io.InputStream in = conn.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    private static void pruneOld(File dir) {
        // mantem no maximo ~10 GB de gravacoes por camera
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files, new java.util.Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        long total = 0;
        for (File f : files) total += f.length();
        long max = 10L * 1024 * 1024 * 1024;
        try {
            android.os.StatFs stat = new android.os.StatFs(dir.getAbsolutePath());
            long free = stat.getAvailableBytes();
            long totalSpace = stat.getTotalBytes();
            // NVR real: se o armazenamento esta enchendo, apaga as mais antigas
            while (free < Math.max(500L * 1024 * 1024, totalSpace / 10)
                    && files.length > 1) {
                java.io.File oldest = files[0];
                long len = oldest.length();
                if (!oldest.delete()) break;
                free += len;
                files = java.util.Arrays.copyOfRange(files, 1, files.length);
            }
        } catch (Exception ignored) {
        }
        for (File f : files) {
            if (total <= max) break;
            total -= f.length();
            f.delete();
        }
    }

    private static String grab(String text, String start, String end) {
        int i = text.indexOf(start);
        if (i < 0) return null;
        int j = text.indexOf(end, i + start.length());
        if (j < 0) return null;
        return text.substring(i + start.length(), j);
    }

    // dimensoes a partir do SPS (H.264)
    private static int[] parseSps(byte[] sps) {
        try {
            ByteArrayOutputStream clean = new ByteArrayOutputStream();
            for (int i = 1; i < sps.length; i++) {
                if (i + 2 < sps.length && sps[i] == 0 && sps[i + 1] == 0 && sps[i + 2] == 3) {
                    clean.write(0); clean.write(0); i += 2;
                } else clean.write(sps[i]);
            }
            BitReader br = new BitReader(clean.toByteArray());
            int profile = br.u(8);
            br.u(8); br.u(8);
            br.ue(); // sps id
            int chroma = 1;
            if (profile == 100 || profile == 110 || profile == 122 || profile == 244
                    || profile == 44 || profile == 83 || profile == 86 || profile == 118
                    || profile == 128 || profile == 138 || profile == 139 || profile == 134) {
                chroma = br.ue();
                if (chroma == 3) br.u(1);
                br.ue(); br.ue();
                br.u(1);
                if (br.u(1) == 1) {
                    int n = chroma != 3 ? 8 : 12;
                    for (int i = 0; i < n; i++) {
                        if (br.u(1) == 1) {
                            int size = i < 6 ? 16 : 64;
                            int last = 8, next = 8;
                            for (int k = 0; k < size; k++) {
                                if (next != 0) {
                                    int delta = br.se();
                                    next = (last + delta + 256) % 256;
                                }
                                last = next == 0 ? last : next;
                            }
                        }
                    }
                }
            }
            br.ue(); // log2_max_frame_num
            int pocType = br.ue();
            if (pocType == 0) br.ue();
            else if (pocType == 1) {
                br.u(1); br.se(); br.se();
                int n = br.ue();
                for (int i = 0; i < n; i++) br.se();
            }
            br.ue(); // max_num_ref_frames
            br.u(1); // gaps
            int widthMbs = br.ue() + 1;
            int heightMap = br.ue() + 1;
            int frameMbsOnly = br.u(1);
            if (frameMbsOnly == 0) br.u(1);
            br.u(1); // direct_8x8
            int cropLeft = 0, cropRight = 0, cropTop = 0, cropBottom = 0;
            if (br.u(1) == 1) {
                cropLeft = br.ue(); cropRight = br.ue();
                cropTop = br.ue(); cropBottom = br.ue();
            }
            int subWidth = chroma == 1 || chroma == 2 ? 2 : 1;
            int subHeight = chroma == 1 ? 2 : 1;
            int width = widthMbs * 16 - (cropLeft + cropRight) * subWidth;
            int height = (2 - frameMbsOnly) * heightMap * 16
                    - (cropTop + cropBottom) * subHeight * (2 - frameMbsOnly);
            if (width > 0 && height > 0) return new int[]{width, height};
        } catch (Exception ignored) {}
        return new int[]{1280, 720};
    }

    private static class BitReader {
        private final byte[] data;
        private int pos = 0;
        BitReader(byte[] data) { this.data = data; }
        int u(int n) {
            int v = 0;
            for (int i = 0; i < n; i++) {
                int byteIdx = pos / 8;
                int bit = byteIdx < data.length
                        ? (data[byteIdx] >> (7 - pos % 8)) & 1 : 0;
                v = (v << 1) | bit;
                pos++;
            }
            return v;
        }
        int ue() {
            int zeros = 0;
            while (u(1) == 0 && zeros < 32) zeros++;
            return (1 << zeros) - 1 + u(zeros);
        }
        int se() {
            int v = ue();
            return (v % 2 == 0) ? -(v / 2) : (v + 1) / 2;
        }
    }
}
