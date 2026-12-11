package com.christian.servidortablet;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaMuxer;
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
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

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
    // senha. Cada camera tem
    // sua propria senha, entao a senha aceita JA identifica a camera; a
    // identidade (MAC/serial) registrada e so uma rede de seguranca (e o
    // desempate, caso mais de uma camera aceite a mesma senha).
    static boolean pinPasswordOn(Context ctx, int channel) {
        return ctx.getSharedPreferences("nas", Context.MODE_PRIVATE)
                .getBoolean("cam_ch" + channel + "_pin_password", false);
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
    private static class ScanHit {
        String ip; String identity;
        boolean infoOk; boolean streamOk; boolean rtspOk;
        String streamNote; String rtspNote;
        ScanHit(String ip) {
            this.ip = ip; this.identity = "";
            this.streamNote = ""; this.rtspNote = "";
        }
        // A UNICA prova de senha: DESCRIBE RTSP 200 com Digest.
        // GetDeviceInformation e GetStreamUri respondem sem senha neste
        // firmware Yoosee/Gwelltimes e nunca contam como prova.
        boolean proofOk() { return rtspOk; }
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
    // o Digest = senha recusada; 400 = pedido recusado pelo servidor.
    // Tenta as formas mais provaveis, cada uma numa conexao nova.
    static void probeRtspAuth(Context ctx, int channel, ScanHit hit, String ip, String user, String pass) {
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
        String lastNote = "sem resposta";
        for (int i = 0; i < uris.length; i++) {
            for (int si = 0; si < styles.size(); si++) {
                int style = styles.get(si);
                Rtsp rtsp = null;
                try {
                    rtsp = openRtsp(ip, 554);
                    try { rtspOptionsQuiet(rtsp, uris[0], user, pass); } catch (Exception ignored) {}
                    String resp = describeWithStyle(rtsp, uris[i], user, pass, style);
                    if (resp != null && resp.contains("200")) {
                        hit.rtspOk = true;
                        hit.rtspNote = "DESCRIBE 200 (senha ACEITA, estilo: " + describeStyleLabel(style) + ")";
                        if (ctx != null) ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                                .putInt("cam_ch" + channel + "_describe_style", style).apply();
                        return;
                    }
                    if (resp == null) lastNote = "sem resposta";
                    else if (resp.contains("401")) lastNote = "senha recusada (401)";
                    else if (resp.contains("400")) lastNote = "pedido recusado (400)";
                    else {
                        String s = sanitizeResp(resp);
                        lastNote = "recusado: " + (s.length() > 120 ? s.substring(0, 120) : s);
                    }
                    lastNote += " [" + describeStyleLabel(style) + "]";
                } catch (Exception e) {
                    String m = e.getMessage() == null ? "" : e.getMessage();
                    lastNote = "erro (" + (m.length() > 120 ? m.substring(0, 120) : m) + ")"
                            + " [" + describeStyleLabel(style) + "]";
                } finally {
                    if (rtsp != null) try { rtsp.socket.close(); } catch (Exception ignored) {}
                }
            }
        }
        hit.rtspNote = lastNote;
    }

    private static String findCameraIp(Context ctx, Session session, int channel, String knownIp,
                                       String user, String pass) {
        try {
            String serial = ctx.getSharedPreferences("nas", Context.MODE_PRIVATE)
                    .getString("cam_ch" + channel + "_serial", "");
            boolean pin = pinPasswordOn(ctx, channel);
            String prefix = subnetPrefix(ctx, knownIp);
            if (pin) log(session, "Senha fixada: varrendo " + prefix + "1-254 atras da camera, testando a senha IP por IP...");
            else log(session, "Varrendo " + prefix + "1-254 atras da camera...");

            // Fase 1: sonda TCP paralela na porta ONVIF 5000 (32 fios).
            final java.util.List<String> responding = java.util.Collections.synchronizedList(
                    new java.util.ArrayList<String>());
            java.util.concurrent.ExecutorService pool =
                    java.util.concurrent.Executors.newFixedThreadPool(32);
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(254);
            for (int i = 1; i < 255; i++) {
                final String candidate = prefix + i;
                pool.execute(new Runnable() {
                    @Override public void run() {
                        Socket probe = new Socket();
                        try {
                            probe.connect(new java.net.InetSocketAddress(candidate, 5000), 250);
                            responding.add(candidate);
                        } catch (Exception ignored) {
                        } finally {
                            try { probe.close(); } catch (Exception ignored) {}
                            latch.countDown();
                        }
                    }
                });
            }
            pool.shutdown();
            while (!latch.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                if (session.stopFlag) { pool.shutdownNow(); return null; }
            }
            if (session.stopFlag) return null;
            if (responding.isEmpty()) {
                log(session, "Varredura concluida: nenhuma camera respondeu na porta 5000 em "
                        + prefix + "1-254. Confira se as cameras estao ligadas e no mesmo Wi-Fi.");
                session.status = "nenhuma camera na rede";
                return null;
            }
            java.util.Collections.sort(responding, new java.util.Comparator<String>() {
                @Override public int compare(String a, String b) {
                    int la = Integer.parseInt(a.substring(a.lastIndexOf('.') + 1));
                    int lb = Integer.parseInt(b.substring(b.lastIndexOf('.') + 1));
                    return la - lb;
                }
            });
            StringBuilder foundList = new StringBuilder();
            for (int i = 0; i < responding.size(); i++) {
                if (i > 0) foundList.append(" ");
                foundList.append(responding.get(i));
            }
            log(session, "Varredura: " + responding.size() + " camera(s) respondendo na porta 5000: "
                    + foundList.toString());

            // Fase 2: testa identidade + senha em cada camera que respondeu (8 fios).
            final java.util.List<ScanHit> hits = java.util.Collections.synchronizedList(
                    new java.util.ArrayList<ScanHit>());
            java.util.concurrent.ExecutorService pool2 =
                    java.util.concurrent.Executors.newFixedThreadPool(8);
            final java.util.concurrent.CountDownLatch latch2 =
                    new java.util.concurrent.CountDownLatch(responding.size());
            for (int k = 0; k < responding.size(); k++) {
                final String candidate = responding.get(k);
                pool2.execute(new Runnable() {
                    @Override public void run() {
                        ScanHit hit = new ScanHit(candidate);
                        try {
                            hit.identity = cameraIdentity(candidate, user, pass);
                            if (pin) {
                                hit.infoOk = onvifInfoOk(candidate, user, pass);
                                probeStreamAuth(hit, candidate, user, pass);
                                probeRtspAuth(ctx, channel, hit, candidate, user, pass);
                            }
                        } catch (Exception ignored) {
                        } finally {
                            hits.add(hit);
                            latch2.countDown();
                        }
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

            // Decisao sobre os resultados coletados (mesma regra da v1.3/v1.4,
            // mas agora TODA camera que respondeu aparece no console).
            java.util.List<String> otherCams = new java.util.ArrayList<>();
            java.util.List<String> otherIds = new java.util.ArrayList<>();
            java.util.List<String> pinAccepted = new java.util.ArrayList<>();
            java.util.List<String> pinAcceptedIds = new java.util.ArrayList<>();
            String serialMatch = null;
            int acceptedCount = 0;
            for (int h = 0; h < hits.size(); h++) {
                ScanHit hit = hits.get(h);
                String candidate = hit.ip;
                String foundSerial = hit.identity;
                boolean proofOk = hit.proofOk();
                if (proofOk) acceptedCount++;
                if (pin) {
                    log(session, "Camera em " + candidate
                            + (foundSerial.isEmpty() ? " (sem identidade)" : " (identidade: " + foundSerial + ")")
                            + " - ONVIF info: " + (hit.infoOk ? "respondeu (nao prova senha)" : "sem resposta")
                            + " / GetStreamUri: " + hit.streamNote
                            + " / RTSP DESCRIBE: " + hit.rtspNote
                            + " => senha fixada " + (proofOk ? "ACEITA (prova: RTSP 200)" : "RECUSADA"));
                } else {
                    log(session, "Camera em " + candidate
                            + (foundSerial.isEmpty() ? " (sem identidade)" : " (identidade: " + foundSerial + ")"));
                }
                // Sem bloqueio por MAC/serial: os seriais registrados na v1.3
                // podem pertencer a outra camera (a v1.3 registrava a
                // primeira camera que respondia). Com a senha fixada, so a
                // senha decide; o MAC/serial e so diagnostico no console.
                if (pin) {
                    // Senha fixada: cada camera tem sua propria senha, entao
                    // a senha aceita JA identifica a camera. Coleta todas
                    // as que aceitam; a decisao acontece depois da varredura.
                    // (O serial registrado nao desempata: pode estar errado.)
                    if (proofOk) {
                        pinAccepted.add(candidate);
                        pinAcceptedIds.add(foundSerial);
                    } else if (!foundSerial.isEmpty()) {
                        otherCams.add(candidate);
                        otherIds.add(foundSerial);
                    }
                    continue;
                }
                if (serial != null && !serial.isEmpty()) {
                    if (identityMatches(serial, foundSerial)) serialMatch = candidate;
                    else { otherCams.add(candidate); otherIds.add(foundSerial); }
                } else {
                    otherCams.add(candidate);
                    otherIds.add(foundSerial);
                }
            }
            log(session, "Varredura concluida: " + responding.size() + " camera(s) respondendo, "
                    + acceptedCount + " provou(aram) a senha fixada (DESCRIBE RTSP 200).");
            // Diagnostico do IP guardado do canal (a .33 no caso do
            // Christian): na v1.5 a varredura so achou a .30 respondendo
            // na porta 5000 — e preciso dizer se a .33 ao menos respondeu.
            if (pin && knownIp != null && !knownIp.isEmpty()) {
                if (!responding.contains(knownIp)) {
                    log(session, "O IP guardado do canal (" + knownIp + ") NAO respondeu na porta 5000 — "
                            + "camera desligada, fora do Wi-Fi ou com o ONVIF fechado? "
                            + "A varredura so encontrou respondendo: " + foundList.toString() + ".");
                } else {
                    ScanHit knownHit = null;
                    for (int h = 0; h < hits.size(); h++)
                        if (hits.get(h).ip.equals(knownIp)) knownHit = hits.get(h);
                    if (knownHit != null && !knownHit.proofOk())
                        log(session, "O IP guardado do canal (" + knownIp + ") respondeu na porta 5000, "
                                + "mas a senha fixada NAO foi aceita por ele (RTSP DESCRIBE: "
                                + knownHit.rtspNote + "). Ou a senha do canal nao e a senha dessa camera, "
                                + "ou o " + knownIp + " e outra camera.");
                }
            }
            if (pin) {
                if (pinAccepted.size() == 1) {
                    String id = pinAcceptedIds.get(0);
                    // A senha identifica a camera; o serial registrado NAO
                    // e usado para decidir (pode estar errado desde a v1.3).
                    // So registra/atualiza a identidade como diagnostico.
                    if (id != null && !id.isEmpty()) {
                        if (serial != null && !serial.isEmpty() && !identityMatches(serial, id))
                            log(session, "Aviso: identidade da camera em " + pinAccepted.get(0)
                                    + " (" + id + ") difere da registrada (" + serial
                                    + "); registro atualizado. A senha fixada e que decide.");
                        ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                                .putString("cam_ch" + channel + "_serial", id).apply();
                        log(session, "Identidade da camera registrada para este canal: " + id);
                    }
                    log(session, "Senha fixada confirmada: camera encontrada em novo IP: "
                            + pinAccepted.get(0));
                    return pinAccepted.get(0);
                }
                if (pinAccepted.size() > 1) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < pinAccepted.size(); i++)
                        sb.append(pinAccepted.get(i)).append(" (").append(pinAcceptedIds.get(i)).append(") ");
                    // Mais de uma aceitou a mesma senha: nenhuma e adotada
                    // (o serial registrado nao e confiavel para desempatar).
                    log(session, "Varias cameras provaram a mesma senha fixada (DESCRIBE 200): "
                            + sb.toString().trim()
                            + " - nenhuma foi adotada. Troque a senha de uma delas no app Yoosee "
                            + "para cada camera ter a sua.");
                    session.status = "varias cameras com a mesma senha";
                    return null;
                }
                log(session, "Nenhuma camera na rede PROVOU a senha fixada (nenhum DESCRIBE RTSP 200). "
                        + "Confira a senha do canal (se voce trocou a senha da camera no app Yoosee, "
                        + "atualize a senha do canal tambem). O ONVIF responder nao prova nada: "
                        + "neste firmware a camera entrega as informacoes sem pedir senha.");
                session.status = "senha fixada nao aceita por nenhuma camera";
                return null;
            }
            if (serialMatch != null) return serialMatch;
            if (serial == null || serial.isEmpty()) {
                if (otherCams.size() == 1) {
                    // So ha uma camera na rede e este canal ainda nao tem
                    // identidade registrada: ela so pode ser a camera 1.
                    ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                            .putString("cam_ch" + channel + "_serial", otherIds.get(0)).apply();
                    log(session, "Identidade da camera registrada para este canal: " + otherIds.get(0));
                    return otherCams.get(0);
                }
                if (otherCams.size() > 1) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < otherCams.size(); i++)
                        sb.append(otherCams.get(i)).append(" (").append(otherIds.get(i)).append(") ");
                    log(session, "Camera deste canal nao encontrada; varias cameras na rede: "
                            + sb.toString().trim()
                            + " - nenhuma foi adotada. Confira o IP do canal.");
                    session.status = "camera nao encontrada; varias na rede";
                    return null;
                }
            } else {
                if (!otherCams.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < otherCams.size(); i++)
                        sb.append(otherCams.get(i)).append(" (").append(otherIds.get(i)).append(") ");
                    log(session, "Camera " + (channel + 1) + " nao encontrada; outra camera encontrada em "
                            + sb.toString().trim() + " - nao e a camera deste canal, nao foi adotada.");
                    session.status = "camera " + (channel + 1) + " nao encontrada";
                } else {
                    log(session, "Camera " + (channel + 1) + " nao encontrada na rede.");
                    session.status = "camera " + (channel + 1) + " nao encontrada";
                }
            }
        } catch (Exception ignored) {
        }
        return null;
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
        String identity = "";
        try {
            String net = onvifCall(ip, user, pass,
                    "<GetNetworkInterfaces xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>");
            if (net != null) identity = extractTag(net, "HwAddress");
        } catch (Exception ignored) {
        }
        try {
            String info = onvifCall(ip, user, pass,
                    "<GetDeviceInformation xmlns=\"http://www.onvif.org/ver10/device/wsdl\"/>");
            if (info != null) {
                String serial = extractTag(info, "SerialNumber");
                if (serial.isEmpty()) serial = extractTag(info, "HardwareId");
                identity = identity + "|" + serial;
            }
        } catch (Exception ignored) {
        }
        return identity.replaceAll("^\\|+$", "");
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
        Rtsp rtsp = new Rtsp();
        rtsp.socket = new Socket(InetAddress.getByName(ip), port);
        rtsp.socket.setSoTimeout(10000);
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
        // Identidade da camera neste IP: so diagnostico. A senha fixada e
        // que decide qual camera e a deste canal; o MAC/serial registrado
        // NUNCA bloqueia a gravacao (a v1.3 podia ter registrado a
        // identidade da camera errada). Se divergir, so avisa e atualiza.
        String foundSerial = "";
        try { foundSerial = cameraIdentity(ip, user, pass); } catch (Exception ignored) {}
        if (!foundSerial.isEmpty()) {
            String saved = ctx.getSharedPreferences("nas", Context.MODE_PRIVATE)
                    .getString("cam_ch" + session.channel + "_serial", "");
            log(session, "Identidade da camera em " + ip + ": " + foundSerial);
            if (saved == null || saved.isEmpty() || !identityMatches(saved, foundSerial)) {
                if (saved != null && !saved.isEmpty())
                    log(session, "Aviso: identidade difere da registrada (" + saved
                            + "); registro atualizado. A senha fixada e que decide.");
                ctx.getSharedPreferences("nas", Context.MODE_PRIVATE).edit()
                        .putString("cam_ch" + session.channel + "_serial", foundSerial).apply();
                log(session, "Identidade da camera registrada para este canal: " + foundSerial);
            }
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
        File dir = new File(base,
                "MeuAndroidCam/" + name.replaceAll("[^A-Za-z0-9_-]", "_"));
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
