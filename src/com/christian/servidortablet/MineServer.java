package com.christian.servidortablet;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.PowerManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

// Servidor Minecraft Bedrock local (PocketMine-MP).
// O motor (PHP p/ Android + PocketMine-MP.phar) e baixado dos repositorios
// oficiais na primeira vez que o servidor e ligado.
public class MineServer {
    private static Process process;
    private static final StringBuilder LOG = new StringBuilder();
    public static volatile boolean starting = false;

    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "mine");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static boolean isRunning() {
        return process != null;
    }

    private static final java.util.LinkedHashMap<String, String> PLAYERS =
            new java.util.LinkedHashMap<String, String>();

    public static String connectedPlayers() {
        synchronized (PLAYERS) {
            if (PLAYERS.isEmpty()) return "Nenhum aparelho conectado";
            StringBuilder sb = new StringBuilder();
            for (java.util.Map.Entry<String, String> e : PLAYERS.entrySet()) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(e.getKey());
                if (!e.getValue().isEmpty()) sb.append("  (").append(e.getValue()).append(")");
            }
            return sb.toString();
        }
    }

    private static void trackPlayer(String line) {
        try {
            java.util.regex.Matcher m;
            m = java.util.regex.Pattern.compile("Player: ([A-Za-z0-9_ ]+)").matcher(line);
            if (m.find()) {
                synchronized (PLAYERS) { PLAYERS.put(m.group(1).trim(), ""); }
                return;
            }
            m = java.util.regex.Pattern.compile("([A-Za-z0-9_]+)/([0-9.]+):[0-9]+ logged in").matcher(line);
            if (m.find()) {
                synchronized (PLAYERS) { PLAYERS.put(m.group(1), m.group(2)); }
                return;
            }
            m = java.util.regex.Pattern.compile("([A-Za-z0-9_]+) left the game").matcher(line);
            if (m.find()) {
                synchronized (PLAYERS) { PLAYERS.remove(m.group(1)); }
            }
            if (line.contains("Servidor desligado") || line.contains("Done (")) {
                if (line.contains("Servidor desligado")) {
                    synchronized (PLAYERS) { PLAYERS.clear(); }
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static String log() {
        synchronized (LOG) {
            return LOG.toString();
        }
    }

    public static void logLine(String line) {
        synchronized (LOG) {
            LOG.append(line).append('\n');
            if (LOG.length() > 12000) LOG.delete(0, LOG.length() - 12000);
        }
    }

    public static void start(final Context ctx) {
        if (process != null || starting) return;
        starting = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File base = dir(ctx);
                    File php = new File(ctx.getApplicationInfo().nativeLibraryDir, "libphp.so");
                    if (!php.exists()) {
                        logLine("Erro: motor do servidor nao encontrado neste aparelho "
                                + "(precisa ser Android 64 bits).");
                        return;
                    }
                    // Reparo v6.34: cache do phar corrompido causava
                    // "Class ... not found" e crash. Limpa cache e baixa
                    // um phar novo uma vez.
                    File repair = new File(base, ".repair-634");
                    if (!repair.exists()) {
                        deleteRec(new File(base, "cache"));
                        File oldPhar = new File(base, "PocketMine-MP.phar");
                        if (oldPhar.exists()) oldPhar.delete();
                        File authMarker = new File(base, ".auth-local");
                        if (authMarker.exists()) authMarker.delete();
                        repair.createNewFile();
                        logLine("Reparando o motor do servidor (cache limpo)...");
                    }
                    deleteRec(new File(base, "cache"));
                    acquireLocks(ctx);
                    File phar = new File(base, "PocketMine-MP.phar");
                    if (phar.exists() && phar.length() < 1000000) phar.delete();
                    File marker = new File(base, ".motor-2670");
                    if (!marker.exists()) {
                        if (phar.exists()) phar.delete();
                        marker.createNewFile();
                    }
                    if (!phar.exists()) {
                        logLine("Baixando o PocketMine-MP...");
                        download("https://github.com/axolotl-pm/PocketMine-MP/releases/latest/download/"
                                + "PocketMine-MP.phar", phar);
                    }
                    File resetMarker = new File(base, ".world-reset-641");
                    if (!resetMarker.exists()) {
                        File oldWorld = new File(base, "worlds/world");
                        if (oldWorld.exists()) {
                            File backup = new File(base,
                                    "worlds/world-antigo-" + System.currentTimeMillis() % 100000);
                            oldWorld.renameTo(backup);
                            logLine("Mundo antigo guardado como " + backup.getName()
                                    + ". Novo mundo sera gerado do zero.");
                        }
                        resetMarker.createNewFile();
                    }
                    writeConfigs(base);
                    installMobsPlugin(ctx, base);
                    prepareAuthKeys(base, php, phar);
                    enableLocatorBar(base, php);
                    logLine("Ligando o servidor Bedrock na porta 19132...");
                    ProcessBuilder pb = new ProcessBuilder(
                            php.getAbsolutePath(),
                            "-d", "zend.assertions=-1",
                            phar.getAbsolutePath(), "--no-wizard");
                    pb.directory(base);
                    pb.redirectErrorStream(true);
                    process = pb.start();
                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(process.getInputStream()));
                    String line;
                    while ((line = reader.readLine()) != null) {
                        logLine(line);
                        trackPlayer(line);
                        if (line.contains("Done (")) {
                            starting = false;
                            try {
                                OutputStream stdin = process.getOutputStream();
                                stdin.write("difficulty normal\n".getBytes());
                                stdin.flush();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    logLine("Servidor desligado.");
                } catch (Exception e) {
                    logLine("Erro: " + e.getMessage());
                } finally {
                    process = null;
                    starting = false;
                }
            }
        }).start();
    }

    // O PHP no Android nao resolve nomes (sem resolv.conf); ele procura DNS
    // em 127.0.0.1. Este repassador escuta ali e encaminha pro 8.8.8.8.
    private static boolean dnsStarted = false;
    private static void startDnsForwarder() {
        if (dnsStarted) return;
        dnsStarted = true;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    DatagramSocket server = new DatagramSocket(53, InetAddress.getByName("127.0.0.1"));
                    logLine("Repassador de DNS ativo (127.0.0.1:53).");
                    byte[] buf = new byte[2048];
                    while (true) {
                        DatagramPacket req = new DatagramPacket(buf, buf.length);
                        server.receive(req);
                        final byte[] data = new byte[req.getLength()];
                        System.arraycopy(req.getData(), 0, data, 0, data.length);
                        final InetAddress from = req.getAddress();
                        final int fromPort = req.getPort();
                        new Thread(new Runnable() {
                            @Override public void run() {
                                try {
                                    DatagramSocket up = new DatagramSocket();
                                    up.setSoTimeout(5000);
                                    up.send(new DatagramPacket(data, data.length,
                                            InetAddress.getByName("8.8.8.8"), 53));
                                    byte[] rbuf = new byte[2048];
                                    DatagramPacket resp = new DatagramPacket(rbuf, rbuf.length);
                                    up.receive(resp);
                                    DatagramSocket back = new DatagramSocket();
                                    back.send(new DatagramPacket(resp.getData(), resp.getLength(), from, fromPort));
                                    back.close(); up.close();
                                } catch (Exception ignored) {}
                            }
                        }).start();
                    }
                } catch (Exception e) {
                    logLine("Repassador de DNS nao ligou: " + e.getMessage());
                }
            }
        }).start();
    }


    // O PHP no Android nao resolve DNS, entao o app baixa as chaves de
    // autenticacao da Mojang (DNS do Android funciona) e ajusta o servidor
    // pra ler esses arquivos locais em vez de buscar na internet.
    private static void prepareAuthKeys(File base, File php, File phar) {
        try {
            download("https://client.discovery.minecraft-services.net/api/v1.0/discovery/MinecraftPE/builds/1.26.70",
                    new File(base, "auth-discovery.json"));
            download("https://authorization.franchise.minecraft-services.net/.well-known/openid-configuration",
                    new File(base, "auth-openid.json"));
            download("https://authorization.franchise.minecraft-services.net/.well-known/keys",
                    new File(base, "auth-keys.json"));
            logLine("Chaves de autenticacao baixadas pelo app.");
        } catch (Exception e) {
            logLine("Nao consegui baixar as chaves de autenticacao: " + e.getMessage());
        }
        try {
            File marker = new File(base, ".auth-local");
            if (marker.exists()) return;
            File patch = new File(base, "patch-auth.php");
            FileOutputStream out = new FileOutputStream(patch);
            out.write(("<?php\n"
                    + "$phar = new Phar('PocketMine-MP.phar');\n"
                    + "$path = 'src/network/mcpe/auth/FetchAuthKeysTask.php';\n"
                    + "$code = file_get_contents('phar://' . __DIR__ . '/PocketMine-MP.phar/' . $path);\n"
                    + "$local = \"if(str_contains(\\$url, 'openid-configuration') && file_exists('auth-openid.json')){ return new InternetRequestResult([], file_get_contents('auth-openid.json'), 200); }\"\n"
                    + " . \"if(str_contains(\\$url, '/.well-known/keys') && file_exists('auth-keys.json')){ return new InternetRequestResult([], file_get_contents('auth-keys.json'), 200); }\"\n"
                    + " . \"if(str_contains(\\$url, 'discovery/MinecraftPE') && file_exists('auth-discovery.json')){ return new InternetRequestResult([], file_get_contents('auth-discovery.json'), 200); }\";\n"
                    + "$code = str_replace(\"private static function fetchURL(string \\$url, int \\$expectedCode) : InternetRequestResult{\\n\\t\\ttry{\",\n"
                    + " \"private static function fetchURL(string \\$url, int \\$expectedCode) : InternetRequestResult{\" . $local . \"try{\", $code);\n"
                    + "$phar[$path] = $code;\n"
                    + "echo \"patch ok\\n\";\n").getBytes());
            out.close();
            ProcessBuilder pb = new ProcessBuilder(php.getAbsolutePath(),
                    "-d", "phar.readonly=0", patch.getAbsolutePath());
            pb.directory(base);
            pb.redirectErrorStream(true);
            Process pr = pb.start();
            BufferedReader r = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) logLine(line);
            pr.waitFor();
            marker.createNewFile();
        } catch (Exception e) {
            logLine("Ajuste de autenticacao falhou: " + e.getMessage());
        }
    }

    private static PowerManager.WakeLock wakeLock;
    private static WifiManager.WifiLock wifiLock;
    private static void acquireLocks(Context ctx) {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeuAndroidNAS:Mine");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire();
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) ctx.getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MeuAndroidNAS:Mine");
                wifiLock.setReferenceCounted(false);
            }
            if (!wifiLock.isHeld()) wifiLock.acquire();
        } catch (Exception ignored) {
        }
    }

    private static void deleteRec(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        f.delete();
    }

    // Plugin proprio de IA de mobs (assets/MeuMineMobs.php):
    // o PocketMine nao gera mobs sozinho.
    private static void installMobsPlugin(Context ctx, File base) {
        try {
            File plugins = new File(base, "plugins");
            plugins.mkdirs();
            InputStream in = ctx.getAssets().open("MeuMineMobs.php");
            FileOutputStream out = new FileOutputStream(new File(plugins, "MeuMineMobs.php"));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
            in.close();
        } catch (Exception e) {
            logLine("Plugin de mobs falhou: " + e.getMessage());
        }
    }

    // Instala mod do MCPEDL: .mcpack vai para resource_packs e entra
    // na pilha; .mcaddon e aberto e os packs de dentro sao instalados.
    public static void installMod(final Context ctx, final InputStream input, final String name) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File base = dir(ctx);
                    File packs = new File(base, "resource_packs");
                    packs.mkdirs();
                    String lower = name.toLowerCase();
                    if (lower.endsWith(".mcaddon")) {
                        ZipInputStream zip = new ZipInputStream(input);
                        ZipEntry entry;
                        int installed = 0;
                        while ((entry = zip.getNextEntry()) != null) {
                            String entryName = new File(entry.getName()).getName();
                            if (entryName.toLowerCase().endsWith(".mcpack")) {
                                File dest = new File(packs, entryName);
                                FileOutputStream fos = new FileOutputStream(dest);
                                byte[] buf = new byte[16384];
                                int n;
                                while ((n = zip.read(buf)) > 0) fos.write(buf, 0, n);
                                fos.close();
                                addToPackStack(packs, entryName);
                                installed++;
                            }
                        }
                        zip.close();
                        logLine("Mod instalado: " + name + " (" + installed
                                + " pacote(s) de recursos). Reinicie o servidor.");
                    } else {
                        String fileName = name.endsWith(".mcpack") ? name : name + ".mcpack";
                        File dest = new File(packs, fileName);
                        FileOutputStream fos = new FileOutputStream(dest);
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = input.read(buf)) > 0) fos.write(buf, 0, n);
                        fos.close();
                        addToPackStack(packs, fileName);
                        logLine("Mod instalado: " + fileName + ". Reinicie o servidor.");
                    }
                } catch (Exception e) {
                    logLine("Erro ao instalar mod: " + e.getMessage());
                }
            }
        }).start();
    }

    public static java.util.List<String[]> listMods(Context ctx) {
        java.util.List<String[]> result = new java.util.ArrayList<String[]>();
        try {
            File packs = new File(dir(ctx), "resource_packs");
            java.util.Set<String> active = new java.util.HashSet<String>();
            File yml = new File(packs, "resource_packs.yml");
            if (yml.exists()) {
                for (String line : readFile(yml).split("\n")) {
                    String t = line.trim();
                    if (t.startsWith("- ")) active.add(t.substring(2).trim());
                }
            }
            File[] files = packs.listFiles();
            if (files != null) {
                java.util.Arrays.sort(files);
                for (File f : files) {
                    if (f.isFile() && f.getName().toLowerCase().endsWith(".mcpack")) {
                        result.add(new String[]{f.getName(),
                                active.contains(f.getName()) ? "1" : "0"});
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    public static void setModActive(Context ctx, String fileName, boolean active) {
        try {
            File packs = new File(dir(ctx), "resource_packs");
            packs.mkdirs();
            if (active) {
                addToPackStack(packs, fileName);
            } else {
                File yml = new File(packs, "resource_packs.yml");
                java.util.LinkedHashSet<String> stack = new java.util.LinkedHashSet<String>();
                if (yml.exists()) {
                    for (String line : readFile(yml).split("\n")) {
                        String t = line.trim();
                        if (t.startsWith("- ")) stack.add(t.substring(2).trim());
                    }
                }
                stack.remove(fileName);
                StringBuilder sb = new StringBuilder();
                sb.append("force_resources: true\nresource_stack:\n");
                for (String item : stack) sb.append("  - ").append(item).append("\n");
                FileOutputStream out = new FileOutputStream(yml);
                out.write(sb.toString().getBytes());
                out.close();
            }
            logLine("Mod " + fileName + (active ? " ativado." : " desativado.")
                    + " Reinicie o servidor.");
        } catch (Exception e) {
            logLine("Erro ao mudar mod: " + e.getMessage());
        }
    }

    public static void deleteMod(Context ctx, String fileName) {
        try {
            setModActive(ctx, fileName, false);
            File f = new File(new File(dir(ctx), "resource_packs"), fileName);
            if (f.exists()) f.delete();
            logLine("Mod apagado: " + fileName);
        } catch (Exception e) {
            logLine("Erro ao apagar mod: " + e.getMessage());
        }
    }

    private static void addToPackStack(File packs, String fileName) throws Exception {
        File yml = new File(packs, "resource_packs.yml");
        String text = yml.exists() ? readFile(yml) : "";
        java.util.LinkedHashSet<String> stack = new java.util.LinkedHashSet<String>();
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.startsWith("- ")) stack.add(t.substring(2).trim());
        }
        stack.add(fileName);
        StringBuilder sb = new StringBuilder();
        sb.append("force_resources: true\nresource_stack:\n");
        for (String item : stack) sb.append("  - ").append(item).append("\n");
        FileOutputStream out = new FileOutputStream(yml);
        out.write(sb.toString().getBytes());
        out.close();
    }

    // O PocketMine desliga a barra localizadora no codigo
    // ("locatorbar" => false). Ligamos no phar uma vez.
    private static void enableLocatorBar(File base, File php) {
        try {
            File marker = new File(base, ".locatorbar-on");
            if (marker.exists()) return;
            File patch = new File(base, "patch-locator.php");
            FileOutputStream out = new FileOutputStream(patch);
            out.write(("<?php\n"
                    + "$phar = new Phar('PocketMine-MP.phar');\n"
                    + "$path = 'src/network/mcpe/handler/PreSpawnPacketHandler.php';\n"
                    + "$code = file_get_contents('phar://' . __DIR__ . '/PocketMine-MP.phar/' . $path);\n"
                    + "$code = str_replace('\"locatorbar\" => new BoolGameRule(false, false)',"
                    + " '\"locatorbar\" => new BoolGameRule(false, true)', $code);\n"
                    + "$phar[$path] = $code;\n"
                    + "echo \"barra localizadora ativada\\n\";\n").getBytes());
            out.close();
            ProcessBuilder pb = new ProcessBuilder(php.getAbsolutePath(),
                    "-d", "phar.readonly=0", patch.getAbsolutePath());
            pb.directory(base);
            pb.redirectErrorStream(true);
            Process pr = pb.start();
            BufferedReader r = new BufferedReader(new InputStreamReader(pr.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) logLine(line);
            pr.waitFor();
            deleteRec(new File(base, "cache"));
            marker.createNewFile();
        } catch (Exception e) {
            logLine("Ativar barra localizadora falhou: " + e.getMessage());
        }
    }

    public static void stop() {
        if (process != null) {
            try {
                OutputStream out = process.getOutputStream();
                out.write("stop\n".getBytes());
                out.flush();
            } catch (Exception ignored) {
            }
            final Process p = process;
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(8000);
                    } catch (Exception ignored) {
                    }
                    try {
                        p.destroy();
                    } catch (Exception ignored) {
                    }
                }
            }).start();
        }
    }

    private static void writeConfigs(File base) throws Exception {
        File props = new File(base, "server.properties");
        if (!props.exists()) {
            FileOutputStream out = new FileOutputStream(props);
            out.write(("motd=Meu Android Mine\n"
                    + "server-port=19132\n"
                    + "server-portv6=19133\n"
                    + "gamemode=survival\n"
                    + "difficulty=2\n"
                    + "max-players=10\n"
                    + "online-mode=false\n"
                    + "xbox-auth=false\n"
                    + "white-list=false\n"
                    + "level-name=world\n"
                    + "view-distance=4\n").getBytes());
            out.close();
        }
        String propsText = readFile(props);
        propsText = propsText.replaceAll("(?m)^xbox-auth=.*$", "xbox-auth=false");
        if (!propsText.contains("xbox-auth=")) propsText += "xbox-auth=false\n";
        // PocketMine espera numero: 0 pacifico, 1 facil, 2 normal, 3 dificil
        propsText = propsText.replaceAll("(?m)^difficulty=.*$", "difficulty=2");
        if (!propsText.contains("difficulty=")) propsText += "difficulty=2\n";
        propsText = propsText.replaceAll("(?m)^view-distance=.*$", "view-distance=4");
        if (!propsText.contains("view-distance=")) propsText += "view-distance=4\n";
        propsText = propsText.replaceAll("(?m)^enable-query=.*$", "enable-query=false");
        if (!propsText.contains("enable-query=")) propsText += "enable-query=false\n";
        String bindIp = ServerService.localAddress();
        if (!bindIp.isEmpty()) {
            propsText = propsText.replaceAll("(?m)^server-ip=.*$", "server-ip=" + bindIp);
            if (!propsText.contains("server-ip=")) propsText += "server-ip=" + bindIp + "\n";
        }
        FileOutputStream pout = new FileOutputStream(props);
        pout.write(propsText.getBytes());
        pout.close();
        // Configuracao local (rede Wi-Fi de casa): NetherNet puro na 19132,
        // sem RakNet/query disputando a porta UDP, anunciando o IP local.
        String lanIp = ServerService.localAddress();
        File yml = new File(base, "pocketmine.yml");
        FileOutputStream out = new FileOutputStream(yml);
        out.write(("transport:\n"
                + "  name: nethernet\n"
                + "  nethernet:\n"
                + "    ice-udp-mux: true\n"
                + "    port-range: [19134, 19134]\n"
                + "    mtu: 1000\n"
                + "settings:\n  async-workers: 2\n"
                + "network:\n  async-compression: true\n  compression-level: 3\n"
                + "chunk-sending:\n  per-tick: 2\n  spawn-radius: 2\n"
                + "chunk-ticking:\n  per-tick: 20\n  tick-radius: 2\n"
                + "debug:\n  level: 1\n").getBytes());
        out.close();
        new File(base, "plugins").mkdirs();
        new File(base, "worlds").mkdirs();
        new File(base, "resource_packs").mkdirs();
    }

    // Importa um mundo .mcworld/.zip para worlds/<nome>
    public static void importWorld(final Context ctx, final InputStream input, final String name) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    File dest = new File(dir(ctx), "worlds/" + name);
                    dest.mkdirs();
                    ZipInputStream zip = new ZipInputStream(input);
                    ZipEntry entry;
                    byte[] buf = new byte[8192];
                    int count = 0;
                    while ((entry = zip.getNextEntry()) != null) {
                        String path = entry.getName();
                        // Remove a pasta raiz se o zip tiver uma unica pasta
                        int slash = path.indexOf('/');
                        File out = new File(dest, path);
                        String destPath = dest.getCanonicalPath();
                        if (!out.getCanonicalPath().startsWith(destPath)) continue;
                        if (entry.isDirectory()) {
                            out.mkdirs();
                        } else {
                            out.getParentFile().mkdirs();
                            FileOutputStream fos = new FileOutputStream(out);
                            int n;
                            while ((n = zip.read(buf)) > 0) fos.write(buf, 0, n);
                            fos.close();
                            count++;
                        }
                    }
                    zip.close();
                    // Se veio dentro de uma subpasta, sobe o conteudo
                    File[] kids = dest.listFiles();
                    if (kids != null && kids.length == 1 && kids[0].isDirectory()
                            && !new File(dest, "level.dat").exists()) {
                        File inner = kids[0];
                        File[] innerKids = inner.listFiles();
                        if (innerKids != null) {
                            for (File k : innerKids) k.renameTo(new File(dest, k.getName()));
                        }
                        inner.delete();
                    }
                    // Aponta o servidor para o mundo importado
                    File props = new File(dir(ctx), "server.properties");
                    writeConfigs(dir(ctx));
                    String text = readFile(props);
                    text = text.replaceAll("(?m)^level-name=.*$", "level-name=" + name);
                    FileOutputStream fos = new FileOutputStream(props);
                    fos.write(text.getBytes());
                    fos.close();
                    logLine("Mundo importado: " + name + " (" + count + " arquivos). "
                            + "Reinicie o servidor para entrar nele.");
                } catch (Exception e) {
                    logLine("Erro ao importar mundo: " + e.getMessage());
                }
            }
        }).start();
    }

    private static String readFile(File f) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f)));
        String line;
        while ((line = r.readLine()) != null) sb.append(line).append('\n');
        r.close();
        return sb.toString();
    }

    private static void download(String url, File dest) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("User-Agent", "MeuAndroidNAS");
        InputStream in = conn.getInputStream();
        FileOutputStream out = new FileOutputStream(dest);
        byte[] buf = new byte[16384];
        int n;
        long total = 0;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            total += n;
        }
        out.close();
        in.close();
        conn.disconnect();
        logLine("Download concluido (" + (total / 1048576) + " MB).");
    }

    private static void untarGz(File tar, File dest) throws Exception {
        InputStream in = new GZIPInputStream(new FileInputStream(tar));
        byte[] header = new byte[512];
        while (readFully(in, header)) {
            String name = new String(header, 0, 100).trim();
            if (name.isEmpty()) break;
            String sizeStr = new String(header, 124, 12).trim();
            long size = sizeStr.isEmpty() ? 0 : Long.parseLong(sizeStr, 8);
            char type = (char) header[156];
            File out = new File(dest, name);
            if (type == '5' || name.endsWith("/")) {
                out.mkdirs();
            } else if (type == '0' || type == 0) {
                out.getParentFile().mkdirs();
                FileOutputStream fos = new FileOutputStream(out);
                long remaining = size;
                byte[] buf = new byte[16384];
                while (remaining > 0) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
                    if (n < 0) break;
                    fos.write(buf, 0, n);
                    remaining -= n;
                }
                fos.close();
                if (name.endsWith("/php")) out.setExecutable(true, false);
            } else {
                skipFully(in, size);
            }
            long pad = (512 - (size % 512)) % 512;
            if (type == '0' || type == 0 || type == '5') skipFully(in, pad);
        }
        in.close();
    }

    private static boolean readFully(InputStream in, byte[] buf) throws Exception {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) return off > 0;
            off += n;
        }
        return true;
    }

    private static void skipFully(InputStream in, long count) throws Exception {
        long remaining = count;
        byte[] buf = new byte[8192];
        while (remaining > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n < 0) break;
            remaining -= n;
        }
    }
}
