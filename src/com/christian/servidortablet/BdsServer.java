package com.christian.servidortablet;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Servidor oficial da Mojang (BDS) via bionilux + box64. */
public class BdsServer {
    private static Process process;
    public static boolean starting;

    public static boolean isRunning() {
        return process != null;
    }

    private static File dir(Context ctx) {
        File d = new File(ctx.getCodeCacheDir(), "bds");
        d.mkdirs();
        return d;
    }

    public static void start(final Context ctx) {
        if (process != null || starting) return;
        starting = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File base = dir(ctx);
                    File server = new File(base, "server");
                    if (!new File(base, "glibc/.libs-v7").exists()) {
                        MineServer.logLine("Preparando bibliotecas do servidor oficial...");
                        unzip(ctx.getAssets().open("bds-libs.zip"), base);
                        new File(base, "glibc/.libs-v7").createNewFile();
                    }
                    if (!new File(server, "bedrock_server").exists()) {
                        MineServer.logLine("Baixando servidor oficial da Mojang (~100 MB)...");
                        File zip = new File(base, "bds.zip");
                        download("https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip", zip);
                        server.mkdirs();
                        unzip(new java.io.FileInputStream(zip), server);
                        zip.delete();
                    }
                    writeProperties(server);
                    String nativeDir = ctx.getApplicationInfo().nativeLibraryDir;
                    ProcessBuilder pb = new ProcessBuilder(
                            nativeDir + "/libldlinux.so",
                            "--library-path", new File(base, "glibc/lib").getAbsolutePath(),
                            nativeDir + "/libbox64.so", "./bedrock_server");
                    pb.directory(server);
                    pb.redirectErrorStream(true);
                    java.util.Map<String, String> env = pb.environment();
                    env.put("BIONILUX_PREFIX", base.getAbsolutePath());
                    env.put("BIONILUX_GLIBC_DIR", new File(base, "glibc").getAbsolutePath());
                    env.put("BIONILUX_LOADER", nativeDir + "/libldlinux.so");
                    env.put("BIONILUX_DEBUG", "1");
                    env.put("GLIBC_TUNABLES", "glibc.pthread.rseq=0:glibc.cpu.hwcaps=-XSAVE");
                    env.put("BIONILUX_BOX64", nativeDir + "/libbox64.so");
                    env.put("BIONILUX_PRELOAD", new File(base, "glibc/lib/libbionilux_preload.so").getAbsolutePath());
                    env.put("BIONILUX_CHDIR_TO_BINARY", "1");
                    env.put("BOX64_LD_PRELOAD", "libbds_ifaddrs_shim.so");
                    env.put("BOX64_FORCE_LD_PRELOAD", "1");
                    String shimIp = ServerService.localAddress();
                    if (shimIp != null) env.put("BDS_SHIM_IP", shimIp);
                    env.put("BOX64_LD_LIBRARY_PATH", new File(base, "glibc/lib/x86_64-linux-gnu").getAbsolutePath());
                    env.put("BOX64_PATH", server.getAbsolutePath());
                    env.put("BOX64_NOBANNER", "1");
                    env.put("HOME", base.getAbsolutePath());
                    env.put("LD_PRELOAD", new File(base, "glibc/lib/libbionilux_preload.so").getAbsolutePath());
                    MineServer.logLine("Ligando servidor oficial da Mojang na porta 19132...");
                    process = pb.start();
                    startProxy();
                    starting = false;
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getInputStream()));
                    String line;
                    while ((line = reader.readLine()) != null) MineServer.logLine(line);
                    int code = process.waitFor();
                    MineServer.logLine("Servidor oficial saiu com codigo " + code + ".");
                } catch (Exception e) {
                    MineServer.logLine("Erro servidor oficial: " + e.getMessage());
                }
                process = null;
                starting = false;
                MineServer.logLine("Servidor oficial desligado.");
            }
        }).start();
    }


    private static volatile boolean proxyOn;
    private static void pipe(final java.io.InputStream in, final java.io.OutputStream out) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        String txt = new String(buf, 0, n, "UTF-8");
                        if (txt.startsWith("GET ") || txt.startsWith("POST ") || txt.startsWith("HTTP/")) {
                            int e0 = txt.indexOf("\n");
                            MineServer.logLine("HTTP: " + txt.substring(0, e0 < 0 ? txt.length() : e0).trim());
                        }
                        int idx = 0;
                        while (true) {
                            int c = txt.indexOf("candidate", idx);
                            if (c < 0) break;
                            int e = txt.indexOf("\n", c);
                            if (e < 0) e = txt.length();
                            MineServer.logLine("SDP: " + txt.substring(Math.max(0, c - 2), Math.min(e, c + 120)).trim());
                            idx = e;
                        }
                        out.write(buf, 0, n); out.flush();
                    }
                } catch (Exception e) { }
            }
        }).start();
    }
    private static void udpProxy(final int port) {
        new Thread(new Runnable() {
            public void run() {
                try {
                    final java.net.DatagramSocket front = new java.net.DatagramSocket(port, java.net.InetAddress.getByName("0.0.0.0"));
                    final java.net.DatagramSocket back = new java.net.DatagramSocket();
                    final java.net.InetAddress[] client = new java.net.InetAddress[1];
                    final int[] clientPort = new int[1];
                    new Thread(new Runnable() {
                        public void run() {
                            byte[] buf = new byte[65535];
                            while (proxyOn) {
                                try {
                                    java.net.DatagramPacket pkt = new java.net.DatagramPacket(buf, buf.length);
                                    back.receive(pkt);
                                    if (client[0] != null) front.send(new java.net.DatagramPacket(pkt.getData(), pkt.getLength(), client[0], clientPort[0]));
                                } catch (Exception e) { }
                            }
                        }
                    }).start();
                    byte[] buf = new byte[65535];
                    while (proxyOn) {
                        java.net.DatagramPacket pkt = new java.net.DatagramPacket(buf, buf.length);
                        front.receive(pkt);
                        client[0] = pkt.getAddress();
                        clientPort[0] = pkt.getPort();
                        back.send(new java.net.DatagramPacket(pkt.getData(), pkt.getLength(), java.net.InetAddress.getByName("::1"), port));
                    }
                } catch (Exception e) {
                    MineServer.logLine("Proxy UDP " + port + ": " + e.getMessage());
                }
            }
        }).start();
    }
    private static void startProxy() {
        if (proxyOn) return;
        proxyOn = true;
        new Thread(new Runnable() {
            public void run() {
                try {
                    java.net.ServerSocket server = new java.net.ServerSocket(19132, 50, java.net.InetAddress.getByName("0.0.0.0"));
                    MineServer.logLine("Ponte TCP ligada na porta 19132.");
                    while (proxyOn) {
                        final java.net.Socket client = server.accept();
                        MineServer.logLine("Ponte: jogador chamou de " + client.getInetAddress().getHostAddress());
                        new Thread(new Runnable() {
                            public void run() {
                                try {
                                    java.net.Socket back = new java.net.Socket(java.net.InetAddress.getByName("127.0.0.1"), 19142);
                                    pipe(client.getInputStream(), back.getOutputStream());
                                    pipe(back.getInputStream(), client.getOutputStream());
                                } catch (Exception e) {
                                    MineServer.logLine("Proxy TCP: " + e.getMessage());
                                }
                            }
                        }).start();
                    }
                } catch (Exception e) {
                    MineServer.logLine("Proxy TCP: " + e.getMessage());
                    proxyOn = false;
                }
            }
        }).start();
    }

    /** Apaga tudo do servidor oficial (bibliotecas, servidor e mundo) para liberar espaco. */
    public static void cleanup(Context ctx) {
        if (process != null || starting) stop();
        deleteRec(dir(ctx));
        MineServer.logLine("Dados do servidor oficial apagados.");
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    public static void stop() {
        if (process != null) {
            try {
                process.getOutputStream().write("stop\n".getBytes());
                process.getOutputStream().flush();
            } catch (Exception ignored) {
            }
            final Process p = process;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try { Thread.sleep(5000); } catch (Exception ignored) { }
                    p.destroy();
                }
            }).start();
        }
    }

    private static void writeProperties(File server) throws Exception {
        File props = new File(server, "server.properties");
        String content = "";
        if (props.exists()) {
            byte[] data = new byte[(int) props.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(props);
            int read = in.read(data);
            in.close();
            if (read > 0) content = new String(data, 0, read);
        }
        content = setProp(content, "server-name", "Meu Android Mine");
        content = setProp(content, "gamemode", "survival");
        content = setProp(content, "difficulty", "normal");
        content = setProp(content, "server-port", "19142");
        content = setProp(content, "server-portv6", "19133");
        content = setProp(content, "online-mode", "false");
        content = setProp(content, "allow-cheats", "false");
        content = setProp(content, "allow-list", "false");
        content = setProp(content, "transport", "nethernet");
        content = setProp(content, "server-udp-ports", "19142");
        content = setProp(content, "server-ip", "0.0.0.0");;
        content = setProp(content, "max-players", "10");
        content = setProp(content, "view-distance", "8");
        content = setProp(content, "tick-distance", "4");
        content = setProp(content, "level-name", "MeuAndroidMine");
        FileOutputStream out = new FileOutputStream(props);
        out.write(content.getBytes());
        out.close();
    }

    private static String setProp(String content, String key, String value) {
        String[] lines = content.split("\n");
        StringBuilder sb = new StringBuilder();
        boolean done = false;
        for (String line : lines) {
            if (line.startsWith(key + "=")) {
                sb.append(key).append("=").append(value).append("\n");
                done = true;
            } else if (line.length() > 0) {
                sb.append(line).append("\n");
            }
        }
        if (!done) sb.append(key).append("=").append(value).append("\n");
        return sb.toString();
    }

    private static void download(String url, File dest) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0");
        InputStream in = conn.getInputStream();
        FileOutputStream out = new FileOutputStream(dest);
        byte[] buffer = new byte[65536];
        long total = 0;
        int n;
        long lastLog = 0;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            total += n;
            if (total - lastLog > 10 * 1024 * 1024) {
                lastLog = total;
                MineServer.logLine("Baixando servidor oficial: " + (total / 1024 / 1024) + " MB");
            }
        }
        out.close();
        in.close();
    }

    private static void unzip(InputStream input, File dest) throws Exception {
        ZipInputStream zip = new ZipInputStream(input);
        ZipEntry entry;
        byte[] buffer = new byte[65536];
        while ((entry = zip.getNextEntry()) != null) {
            File out = new File(dest, entry.getName());
            if (entry.isDirectory()) {
                out.mkdirs();
                continue;
            }
            out.getParentFile().mkdirs();
            FileOutputStream fos = new FileOutputStream(out);
            int n;
            while ((n = zip.read(buffer)) > 0) fos.write(buffer, 0, n);
            fos.close();
            out.setExecutable(true, false);
        }
        zip.close();
    }
}
