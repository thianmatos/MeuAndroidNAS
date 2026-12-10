package com.christian.servidortablet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.StatFs;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class ServerService extends Service {
    public static final int PORT = 8080;
    public static volatile boolean running = false;
    public static volatile String lastError = "";

    private static final String CHANNEL_ID = "servidor_tablet";
    private static final int NOTIFICATION_ID = 8080;
    private static final String PREFS = "mural";
    private static final String KEY_MESSAGES = "mensagens";
    private static final String NAS_PREFS = "nas";

    private ServerSocket serverSocket;
    private ExecutorService clients;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    // ---------- PIN / sessão ----------
    public static String pin(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE);
        String pin = prefs.getString("pin", "");
        if (pin == null || pin.isEmpty()) {
            pin = String.format(Locale.US, "%04d", new Random().nextInt(10000));
            prefs.edit().putString("pin", pin).apply();
        }
        return pin;
    }

    private String sessionToken() {
        SharedPreferences prefs = getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE);
        String token = prefs.getString("token", "");
        if (token == null || token.isEmpty()) {
            token = UUID.randomUUID().toString();
            prefs.edit().putString("token", token).apply();
        }
        return token;
    }

    public static boolean hasFileAccess(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager();
        }
        return context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private File rootDir() {
        return rootDirFor(this);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        pin(this);
        sessionToken();
        startForeground(NOTIFICATION_ID, buildNotification());
        if (intent != null && intent.getBooleanExtra("backup_only", false)) {
            backupOnlyRunning = true;
            startBackupScheduler();
            return START_STICKY;
        }
        if (!running) {
            startServer();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopServer();
        super.onDestroy();
    }

    private Notification buildNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, "Meu Android NAS", NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("Mantém o Meu Android NAS no ar");
                manager.createNotificationChannel(channel);
            }
        }
        Intent open = new Intent(this, MainActivity.class);
        int pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            pendingFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pending = PendingIntent.getActivity(this, 0, open, pendingFlags);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        String address = localAddress();
        return builder
                .setContentTitle("Meu Android NAS ligado")
                .setContentText(address.isEmpty() ? "Porta " + PORT : "http://" + address + ":" + PORT)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentIntent(pending)
                .setOngoing(true)
                .build();
    }

    private synchronized void startServer() {
        lastError = "";
        try {
            PowerManager power = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (power != null) {
                wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ServidorTablet::cpu");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire();
            }
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ServidorTablet::wifi");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }

            serverSocket = new ServerSocket(PORT);
            serverSocket.setReuseAddress(true);
            clients = Executors.newCachedThreadPool();
            running = true;

            Thread acceptThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (running && serverSocket != null && !serverSocket.isClosed()) {
                        try {
                            final Socket socket = serverSocket.accept();
                            clients.execute(new Runnable() {
                                @Override
                                public void run() {
                                    handleClient(socket);
                                }
                            });
                        } catch (IOException e) {
                            if (running) {
                                lastError = "Erro ao aceitar conexão: " + e.getMessage();
                            }
                        }
                    }
                }
            }, "servidor-tablet-accept");
            acceptThread.start();
            startFtp();
            startBackupScheduler();
        } catch (Exception e) {
            running = false;
            lastError = "Não consegui abrir a porta " + PORT + ": " + e.getMessage();
            stopSelf();
        }
    }

    private synchronized void stopServer() {
        running = false;
        backupOnlyRunning = false;
        schedulerStarted = false;
        stopFtp();
        if (storageReceiver != null) {
            try {
                unregisterReceiver(storageReceiver);
            } catch (Exception ignored) {
            }
            storageReceiver = null;
        }
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        serverSocket = null;
        if (clients != null) clients.shutdownNow();
        clients = null;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        wakeLock = null;
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        wifiLock = null;
    }

    public static String localAddress() {
        String fallback = "";
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface ni = interfaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addresses = ni.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        String ip = address.getHostAddress();
                        String name = ni.getName().toLowerCase(Locale.US);
                        if (name.startsWith("wlan") || name.startsWith("eth")) {
                            return ip;
                        }
                        if (fallback.isEmpty()) fallback = ip;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    // ---------- Armazenamento selecionado ----------
    public static final String ROOT_ALL = "ALL";

    public static String selectedRoot(Context context) {
        String value = context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE)
                .getString("root_path", "");
        return value == null ? "" : value;
    }

    public static void setSelectedRoot(Context context, String path) {
        context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE)
                .edit().putString("root_path", path).apply();
    }

    public static File rootDirFor(Context context) {
        String selected = selectedRoot(context);
        if (ROOT_ALL.equals(selected)) {
            File storage = new File("/storage");
            if (storage.isDirectory()) return storage;
            return Environment.getExternalStorageDirectory();
        }
        if (!selected.isEmpty()) {
            File dir = new File(selected);
            if (dir.isDirectory()) return dir;
        }
        return Environment.getExternalStorageDirectory();
    }

    public static String selectedRootLabel(Context context) {
        String selected = selectedRoot(context);
        for (String[] volume : storageVolumes(context)) {
            if (volume[1].equals(selected)) return volume[0];
        }
        return "Armazenamento do Dispositivo Android";
    }

    // Lista {rótulo, caminho}; caminho "" = interno, "ALL" = todos
    public static List<String[]> storageVolumes(Context context) {
        List<String[]> volumes = new ArrayList<>();
        volumes.add(new String[]{"Armazenamento do Dispositivo Android", ""});
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        seen.add(Environment.getExternalStorageDirectory().getAbsolutePath());

        if (Build.VERSION.SDK_INT >= 24) {
            try {
                android.os.storage.StorageManager manager = (android.os.storage.StorageManager)
                        context.getSystemService(Context.STORAGE_SERVICE);
                if (manager != null) {
                    for (android.os.storage.StorageVolume volume : manager.getStorageVolumes()) {
                        File dir = null;
                        if (Build.VERSION.SDK_INT >= 30) {
                            dir = volume.getDirectory();
                        }
                        if (dir == null) {
                            // Android antigo: tenta pelo caminho conhecido em /storage
                            String uuid = volume.getUuid();
                            if (uuid != null) dir = new File("/storage/" + uuid);
                        }
                        if (dir == null || !dir.isDirectory()) continue;
                        String path = dir.getAbsolutePath();
                        if (!seen.add(path)) continue;
                        String label = volume.getDescription(context);
                        if (label == null || label.isEmpty()) {
                            label = volume.isRemovable() ? "Cartão SD / USB" : "Armazenamento";
                        }
                        if (volume.isRemovable()) label = label + " (removível)";
                        volumes.add(new String[]{label, path});
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // Reserva: pastas em /storage (SD e pendrive aparecem aqui)
        try {
            File[] entries = new File("/storage").listFiles();
            if (entries != null) {
                for (File entry : entries) {
                    if (!entry.isDirectory()) continue;
                    String name = entry.getName();
                    if (name.equals("emulated") || name.equals("self")) continue;
                    String path = entry.getAbsolutePath();
                    if (!seen.add(path)) continue;
                    volumes.add(new String[]{"Cartão SD / USB (" + name + ")", path});
                }
            }
        } catch (Exception ignored) {
        }

        volumes.add(new String[]{"Todos os armazenamentos", ROOT_ALL});
        return volumes;
    }

    // ---------- Pastas com senha ----------
    private static JSONObject protectedFolders(Context context) {
        try {
            String raw = context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE)
                    .getString("pastas_protegidas", "{}");
            return new JSONObject(raw == null ? "{}" : raw);
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static String passwordHash(String folder, String password) {
        try {
            java.security.MessageDigest digest =
                    java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(("MeuAndroidNAS:" + folder + ":" + password)
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean isProtectedFolder(Context context, String rel) {
        return protectedFolders(context).has(rel);
    }

    public static void setFolderPassword(Context context, String rel, String password) {
        try {
            JSONObject map = protectedFolders(context);
            map.put(rel, passwordHash(rel, password));
            context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE)
                    .edit().putString("pastas_protegidas", map.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    public static boolean removeFolderPassword(Context context, String rel, String password) {
        try {
            JSONObject map = protectedFolders(context);
            String saved = map.optString(rel, "");
            if (saved.isEmpty() || !saved.equals(passwordHash(rel, password))) return false;
            map.remove(rel);
            context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE)
                    .edit().putString("pastas_protegidas", map.toString()).apply();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // Verdadeiro se o caminho está numa pasta protegida ainda bloqueada nesta sessão
    private boolean isProtectedRel(String rel) {
        String folder = protectedFolderFor(rel);
        return folder != null && !UNLOCKED.get().contains(folder);
    }


    // ---------- Backup automático ----------
    public static volatile boolean backupRunning = false;
    private static java.util.Set<String> knownVolumes = null;
    private BroadcastReceiver storageReceiver;

    private static SharedPreferences nasPrefs(Context context) {
        return context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE);
    }

    public static boolean backupEnabled(Context context) {
        return nasPrefs(context).getBoolean("backup_ativo", false);
    }

    public static void setBackupEnabled(Context context, boolean enabled) {
        nasPrefs(context).edit().putBoolean("backup_ativo", enabled).apply();
    }

    public static String backupSource(Context context) {
        String value = nasPrefs(context).getString("backup_origem", "");
        if (value == null || value.isEmpty()) {
            File dcim = new File(Environment.getExternalStorageDirectory(), "DCIM");
            return dcim.isDirectory() ? dcim.getAbsolutePath()
                    : Environment.getExternalStorageDirectory().getAbsolutePath();
        }
        return value;
    }

    public static void setBackupSource(Context context, String path) {
        nasPrefs(context).edit().putString("backup_origem", path).apply();
    }

    public static List<String> backupDestinations(Context context) {
        List<String> result = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(
                    nasPrefs(context).getString("backup_destinos", "[]"));
            for (int i = 0; i < array.length(); i++) result.add(array.getString(i));
        } catch (Exception ignored) {
        }
        if (result.isEmpty()) {
            for (String[] volume : storageVolumes(context)) {
                if (!volume[1].isEmpty() && !ROOT_ALL.equals(volume[1])) {
                    result.add(volume[1]);
                }
            }
        }
        return result;
    }

    public static void setBackupDestinations(Context context, List<String> paths) {
        nasPrefs(context).edit()
                .putString("backup_destinos", new JSONArray(paths).toString()).apply();
    }

    public static int backupIntervalHours(Context context) {
        return Math.max(1, nasPrefs(context).getInt("backup_intervalo_h", 24));
    }

    public static void setBackupIntervalHours(Context context, int hours) {
        nasPrefs(context).edit().putInt("backup_intervalo_h", Math.max(1, hours)).apply();
    }

    public static String backupStatus(Context context) {
        String last = nasPrefs(context).getString("backup_ultimo", "");
        if (backupRunning) return "Backup em andamento…";
        if (last == null || last.isEmpty()) return "Nenhum backup feito ainda";
        return last;
    }

    public static void runBackupAsync(final Context context) {
        if (backupRunning) return;
        backupRunning = true;
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                long[] totals = new long[2]; // arquivos, bytes
                int destinations = 0;
                String error = "";
                try {
                    File source = new File(backupSource(app));
                    if (!source.isDirectory()) {
                        error = "pasta de origem não encontrada";
                    } else {
                        for (String destPath : backupDestinations(app)) {
                            File destRoot = new File(destPath);
                            if (!destRoot.isDirectory()) continue;
                            if (destRoot.getAbsolutePath().startsWith(source.getAbsolutePath())) continue;
                            File target = new File(new File(destRoot, "Backup-MeuAndroidNAS"),
                                    source.getName());
                            copyBackup(source, target, totals);
                            File received = new File(
                                    Environment.getExternalStorageDirectory(), "Backup-Recebido");
                            if (received.isDirectory()
                                    && !received.getAbsolutePath().equals(source.getAbsolutePath())) {
                                copyBackup(received, new File(
                                        new File(destRoot, "Backup-MeuAndroidNAS"),
                                        "Backup-Recebido"), totals);
                            }
                            destinations++;
                        }
                        if (destinations == 0) error = "nenhum destino disponível";
                    }
                } catch (Exception e) {
                    error = e.getMessage() == null ? "erro" : e.getMessage();
                }
                String when = new SimpleDateFormat("dd/MM HH:mm", Locale.US).format(new Date());
                String status = error.isEmpty()
                        ? "Último backup: " + when + " · " + totals[0] + " arquivos copiados ("
                                + formatSizeStatic(totals[1]) + ") para " + destinations
                                + (destinations == 1 ? " armazenamento" : " armazenamentos")
                        : "Último backup falhou (" + when + "): " + error;
                nasPrefs(app).edit()
                        .putString("backup_ultimo", status)
                        .putLong("backup_ultimo_ms", System.currentTimeMillis())
                        .apply();
                backupRunning = false;
            }
        }, "meu-android-nas-backup").start();
    }

    private static void copyBackup(File source, File target, long[] totals) throws IOException {
        if (source.isDirectory()) {
            if (source.getName().equals("Backup-MeuAndroidNAS")) return;
            if (!target.exists()) target.mkdirs();
            File[] children = source.listFiles();
            if (children == null) return;
            for (File child : children) {
                copyBackup(child, new File(target, child.getName()), totals);
            }
            return;
        }
        if (target.isFile() && target.length() == source.length()
                && target.lastModified() >= source.lastModified()) {
            return; // já está copiado e igual
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        FileInputStream in = new FileInputStream(source);
        FileOutputStream out = new FileOutputStream(target);
        byte[] buffer = new byte[65536];
        int n;
        while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
        in.close();
        out.flush();
        out.close();
        target.setLastModified(source.lastModified());
        totals[0]++;
        totals[1] += source.length();
    }

    private static String formatSizeStatic(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.US, "%.1f %s", value, units[unit]);
    }

    // Arquivos de controle: criar "backup-ativar.txt" (ou desativar/agora) por
    // qualquer meio (site, Windows/WebDAV, gerenciador/FTP) comanda o backup.
    public boolean checkBackupControlFile(String name) {
        if (name == null) return false;
        String clean = name.toLowerCase(Locale.US);
        if (clean.equals("backup-ativar.txt")) {
            setBackupEnabled(this, true);
            runBackupAsync(this);
            return true;
        }
        if (clean.equals("backup-desativar.txt")) {
            setBackupEnabled(this, false);
            return true;
        }
        if (clean.equals("backup-agora.txt")) {
            runBackupAsync(this);
            return true;
        }
        return false;
    }

    private void startBackupScheduler() {
        if (schedulerStarted) return;
        schedulerStarted = true;
        knownVolumes = currentVolumePaths();
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running || backupOnlyRunning) {
                    try {
                        Thread.sleep(15000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (!running && !backupOnlyRunning) return;
                    // Hub USB / pendrive novo conectado?
                    java.util.Set<String> now = currentVolumePaths();
                    if (knownVolumes != null) {
                        for (String path : now) {
                            if (!knownVolumes.contains(path)) {
                                notifyNewStorage(path);
                                if (backupEnabled(ServerService.this)) {
                                    runBackupAsync(ServerService.this);
                                }
                            }
                        }
                    }
                    knownVolumes = now;
                    // Backup cliente agendado venceu?
                    if (clientBackupEnabled(ServerService.this) && !clientBackupRunning) {
                        long lastClient = nasPrefs(ServerService.this)
                                .getLong("cliente_ultimo_ms", 0);
                        long dueClient = lastClient
                                + clientIntervalHours(ServerService.this) * 3600000L;
                        if (System.currentTimeMillis() >= dueClient) {
                            runClientBackupAsync(ServerService.this);
                        }
                    }
                    // Backup agendado venceu?
                    if (backupEnabled(ServerService.this) && !backupRunning) {
                        long last = nasPrefs(ServerService.this).getLong("backup_ultimo_ms", 0);
                        long due = last + backupIntervalHours(ServerService.this) * 3600000L;
                        if (System.currentTimeMillis() >= due) {
                            runBackupAsync(ServerService.this);
                        }
                    }
                }
            }
        }, "meu-android-nas-backup-agenda");
        thread.start();

        storageReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                java.util.Set<String> now = currentVolumePaths();
                if (knownVolumes != null) {
                    for (String path : now) {
                        if (!knownVolumes.contains(path)) notifyNewStorage(path);
                    }
                }
                knownVolumes = now;
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_MEDIA_MOUNTED);
        filter.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        filter.addAction("android.hardware.usb.action.USB_DEVICE_ATTACHED");
        filter.addAction("android.hardware.usb.action.USB_DEVICE_DETACHED");
        filter.addDataScheme("file");
        try {
            registerReceiver(storageReceiver, filter);
        } catch (Exception ignored) {
            try {
                IntentFilter usbOnly = new IntentFilter();
                usbOnly.addAction("android.hardware.usb.action.USB_DEVICE_ATTACHED");
                usbOnly.addAction("android.hardware.usb.action.USB_DEVICE_DETACHED");
                registerReceiver(storageReceiver, usbOnly);
            } catch (Exception ignoredAgain) {
            }
        }
    }

    private java.util.Set<String> currentVolumePaths() {
        java.util.Set<String> paths = new java.util.HashSet<>();
        for (String[] volume : storageVolumes(this)) {
            if (!volume[1].isEmpty() && !ROOT_ALL.equals(volume[1])) paths.add(volume[1]);
        }
        return paths;
    }

    private void notifyNewStorage(String path) {
        String label = path;
        for (String[] volume : storageVolumes(this)) {
            if (volume[1].equals(path)) label = volume[0];
        }
        try {
            NotificationManager manager = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) return;
            Intent open = new Intent(this, MainActivity.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags |= PendingIntent.FLAG_IMMUTABLE;
            }
            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            manager.notify(8081, builder
                    .setContentTitle("Novo armazenamento conectado")
                    .setContentText(label + " já está disponível no Meu Android NAS")
                    .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                    .setContentIntent(PendingIntent.getActivity(this, 1, open, flags))
                    .setAutoCancel(true)
                    .build());
        } catch (Exception ignored) {
        }
    }


    // ---------- Backup cliente: este Dispositivo -> outro NAS servidor ----------
    public static volatile boolean clientBackupRunning = false;
    public static volatile boolean backupOnlyRunning = false;
    private static boolean schedulerStarted = false;

    public static boolean clientBackupEnabled(Context c) {
        return nasPrefs(c).getBoolean("cliente_backup_ativo", false);
    }
    public static void setClientBackupEnabled(Context c, boolean v) {
        nasPrefs(c).edit().putBoolean("cliente_backup_ativo", v).apply();
    }
    public static String clientServer(Context c) {
        String v = nasPrefs(c).getString("cliente_servidor", "");
        return v == null ? "" : v;
    }
    public static String clientPassword(Context c) {
        String v = nasPrefs(c).getString("cliente_senha", "");
        return v == null ? "" : v;
    }
    public static String clientDeviceName(Context c) {
        String v = nasPrefs(c).getString("cliente_nome", "Meu Dispositivo");
        return v == null || v.isEmpty() ? "Meu Dispositivo" : v;
    }
    public static String clientSource(Context c) {
        String v = nasPrefs(c).getString("cliente_origem", "");
        if (v == null || v.isEmpty()) {
            File dcim = new File(Environment.getExternalStorageDirectory(), "DCIM");
            return dcim.isDirectory() ? dcim.getAbsolutePath()
                    : Environment.getExternalStorageDirectory().getAbsolutePath();
        }
        return v;
    }
    public static int clientIntervalHours(Context c) {
        return Math.max(1, nasPrefs(c).getInt("cliente_intervalo_h", 24));
    }
    public static void saveClientConfig(Context c, String server, String password,
                                        String name, String source, int intervalHours) {
        nasPrefs(c).edit()
                .putString("cliente_servidor", server.trim())
                .putString("cliente_senha", password)
                .putString("cliente_nome", name.trim().isEmpty() ? "Meu Dispositivo" : name.trim())
                .putString("cliente_origem", source)
                .putInt("cliente_intervalo_h", Math.max(1, intervalHours))
                .apply();
    }
    public static String clientBackupStatus(Context c) {
        if (clientBackupRunning) return "Backup em andamento…";
        String last = nasPrefs(c).getString("cliente_ultimo", "");
        return last == null || last.isEmpty() ? "Nenhum backup feito ainda" : last;
    }

    public static void runClientBackupAsync(final Context context) {
        if (clientBackupRunning) return;
        clientBackupRunning = true;
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                long[] totals = new long[3]; // enviados, pulados, bytes
                String error = "";
                try {
                    String host = clientServer(app).replace("http://", "").replace("/", "").trim();
                    if (host.isEmpty()) throw new IOException("endereço do servidor vazio");
                    if (!host.contains(":")) host = host + ":" + PORT;
                    String base = "http://" + host;
                    String cookie = clientLogin(base, clientPassword(app));
                    if (cookie == null) throw new IOException("senha de acesso recusada pelo servidor");
                    File source = new File(clientSource(app));
                    if (!source.isDirectory()) throw new IOException("pasta de origem não encontrada");
                    clientUploadTree(base, cookie, clientDeviceName(app), source,
                            source.getName(), totals);
                    clientPost(base + "/backup-concluido", cookie, null, 0);
                } catch (Exception e) {
                    error = e.getMessage() == null ? "erro" : e.getMessage();
                }
                String when = new SimpleDateFormat("dd/MM HH:mm", Locale.US).format(new Date());
                String status = error.isEmpty()
                        ? "Último backup: " + when + " · " + totals[0] + " enviados ("
                                + formatSizeStatic(totals[2]) + "), " + totals[1] + " já estavam lá"
                        : "Último backup falhou (" + when + "): " + error;
                nasPrefs(app).edit()
                        .putString("cliente_ultimo", status)
                        .putLong("cliente_ultimo_ms", System.currentTimeMillis())
                        .apply();
                clientBackupRunning = false;
            }
        }, "meu-android-nas-backup-cliente").start();
    }

    private static String clientLogin(String base, String password) throws IOException {
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                new java.net.URL(base + "/login").openConnection();
        conn.setRequestMethod("POST");
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(10000);
        conn.setDoOutput(true);
        byte[] body = ("pin=" + URLEncoder.encode(password, "UTF-8"))
                .getBytes(StandardCharsets.UTF_8);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        conn.setFixedLengthStreamingMode(body.length);
        OutputStream out = conn.getOutputStream();
        out.write(body);
        out.flush();
        out.close();
        conn.getResponseCode();
        String cookie = conn.getHeaderField("Set-Cookie");
        conn.disconnect();
        if (cookie == null || !cookie.contains("sessao=")) return null;
        return cookie.split(";")[0];
    }

    private static void clientUploadTree(String base, String cookie, String device,
                                         File file, String relative, long[] totals)
            throws IOException {
        if (file.isDirectory()) {
            if (file.getName().equals("Backup-Recebido")
                    || file.getName().equals("Backup-MeuAndroidNAS")) return;
            File[] children = file.listFiles();
            if (children == null) return;
            for (File child : children) {
                clientUploadTree(base, cookie, device, child,
                        relative + "/" + child.getName(), totals);
            }
            return;
        }
        String query = "dispositivo=" + URLEncoder.encode(device, "UTF-8")
                + "&caminho=" + URLEncoder.encode(relative, "UTF-8");
        java.net.HttpURLConnection check = (java.net.HttpURLConnection)
                new java.net.URL(base + "/backup-existe?" + query + "&tamanho=" + file.length())
                        .openConnection();
        check.setConnectTimeout(10000);
        check.setReadTimeout(10000);
        check.setRequestProperty("Cookie", cookie);
        int code = check.getResponseCode();
        check.disconnect();
        if (code == 200) {
            totals[1]++;
            return;
        }
        clientPost(base + "/backup-receber?" + query + "&modificado=" + file.lastModified(),
                cookie, file, file.length());
        totals[0]++;
        totals[2] += file.length();
    }

    private static void clientPost(String url, String cookie, File file, long length)
            throws IOException {
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                new java.net.URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(120000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Cookie", cookie);
        conn.setFixedLengthStreamingMode(length);
        OutputStream out = conn.getOutputStream();
        if (file != null) {
            FileInputStream in = new FileInputStream(file);
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
            in.close();
        }
        out.flush();
        out.close();
        int code = conn.getResponseCode();
        conn.disconnect();
        if (code < 200 || code >= 300) throw new IOException("servidor respondeu " + code);
    }

    // ---------- FTP (gerenciador de arquivos do celular) ----------
    public static final int FTP_PORT = 2121;
    private ServerSocket ftpSocket;

    private void startFtp() {
        try {
            ftpSocket = new ServerSocket(FTP_PORT);
            ftpSocket.setReuseAddress(true);
            Thread thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    while (running && ftpSocket != null && !ftpSocket.isClosed()) {
                        try {
                            final Socket socket = ftpSocket.accept();
                            if (clients != null) {
                                clients.execute(new Runnable() {
                                    @Override
                                    public void run() {
                                        handleFtp(socket);
                                    }
                                });
                            }
                        } catch (IOException e) {
                            if (running) {
                                lastError = "FTP: " + e.getMessage();
                            }
                        }
                    }
                }
            }, "meu-android-nas-ftp");
            thread.start();
        } catch (Exception e) {
            lastError = "Não consegui abrir o FTP na porta " + FTP_PORT + ": " + e.getMessage();
        }
    }

    private void stopFtp() {
        try {
            if (ftpSocket != null) ftpSocket.close();
        } catch (IOException ignored) {
        }
        ftpSocket = null;
    }

    private File ftpResolve(String cwd, String arg) {
        String rel;
        if (arg == null || arg.isEmpty()) {
            rel = cwd;
        } else if (arg.startsWith("/")) {
            rel = arg.substring(1);
        } else {
            rel = cwd.isEmpty() ? arg : cwd + "/" + arg;
        }
        // Normaliza . e ..
        List<String> parts = new ArrayList<>();
        for (String part : rel.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (!parts.isEmpty()) parts.remove(parts.size() - 1);
            } else {
                parts.add(part);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (sb.length() > 0) sb.append("/");
            sb.append(part);
        }
        String clean = sb.toString();
        if (isProtectedRel(clean)) return null;
        return resolve(clean);
    }

    private String ftpRel(String cwd, String arg) {
        File file = ftpResolve(cwd, arg);
        if (file == null) return null;
        String path = file.getAbsolutePath();
        if (isAllMode()) {
            if (arg == null || arg.isEmpty() || arg.equals("/")) {
                return cwd;
            }
            for (String[] volume : volumeEntries()) {
                String base = new File(volume[1]).getAbsolutePath();
                if (path.equals(base)) return volume[0];
                if (path.startsWith(base + "/")) {
                    return volume[0] + "/" + path.substring(base.length() + 1);
                }
            }
            return null;
        }
        String rootPath = rootDir().getAbsolutePath();
        if (path.equals(rootPath)) return "";
        if (path.startsWith(rootPath + "/")) return path.substring(rootPath.length() + 1);
        return null;
    }

    private void handleFtp(Socket socket) {
        String cwd = "";
        boolean authed = false;
        String renameFrom = null;
        ServerSocket passive = null;
        try {
            socket.setSoTimeout(300000);
            java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = socket.getOutputStream();
            ftpReply(out, "220 Meu Android NAS FTP pronto");
            String line;
            while ((line = reader.readLine()) != null) {
                String command;
                String arg;
                int space = line.indexOf(' ');
                if (space < 0) {
                    command = line.trim().toUpperCase(Locale.US);
                    arg = "";
                } else {
                    command = line.substring(0, space).trim().toUpperCase(Locale.US);
                    arg = line.substring(space + 1).trim();
                }

                if (command.equals("USER")) {
                    ftpReply(out, "331 Preciso da senha (o PIN do app)");
                } else if (command.equals("PASS")) {
                    authed = pin(this).equals(arg);
                    if (!authed) {
                        String folder = folderForPassword(arg);
                        if (folder != null) {
                            UNLOCKED.get().add(folder);
                            authed = true;
                        }
                    }
                    ftpReply(out, authed ? "230 Bem-vindo ao Meu Android NAS"
                            : "530 Senha incorreta");
                } else if (command.equals("QUIT")) {
                    ftpReply(out, "221 Até logo");
                    break;
                } else if (!authed) {
                    ftpReply(out, "530 Faça login primeiro");
                } else if (command.equals("SYST")) {
                    ftpReply(out, "215 UNIX Type: L8");
                } else if (command.equals("FEAT")) {
                    ftpReply(out, "211-Features:\r\n UTF8\r\n211 End");
                } else if (command.equals("OPTS")) {
                    ftpReply(out, "200 OK");
                } else if (command.equals("NOOP")) {
                    ftpReply(out, "200 OK");
                } else if (command.equals("TYPE")) {
                    ftpReply(out, "200 Tipo definido");
                } else if (command.equals("PWD") || command.equals("XPWD")) {
                    ftpReply(out, "257 \"/" + cwd + "\"");
                } else if (command.equals("CWD") || command.equals("XCWD")) {
                    String rel = ftpRel(cwd, arg);
                    File dir = rel == null ? null : resolve(rel);
                    if (dir != null && dir.isDirectory()) {
                        cwd = rel;
                        ftpReply(out, "250 Pasta atual: /" + cwd);
                    } else {
                        ftpReply(out, "550 Pasta não encontrada ou protegida");
                    }
                } else if (command.equals("CDUP") || command.equals("XCUP")) {
                    cwd = parentPath(cwd);
                    ftpReply(out, "250 Pasta atual: /" + cwd);
                } else if (command.equals("PASV")) {
                    if (passive != null) passive.close();
                    passive = new ServerSocket(0);
                    passive.setSoTimeout(30000);
                    String ip = localAddress();
                    if (ip.isEmpty()) ip = "127.0.0.1";
                    int port = passive.getLocalPort();
                    ftpReply(out, "227 Entering Passive Mode ("
                            + ip.replace(".", ",") + "," + (port / 256) + "," + (port % 256) + ")");
                } else if (command.equals("EPSV")) {
                    if (passive != null) passive.close();
                    passive = new ServerSocket(0);
                    passive.setSoTimeout(30000);
                    ftpReply(out, "229 Entering Extended Passive Mode (|||"
                            + passive.getLocalPort() + "|)");
                } else if (command.equals("LIST") || command.equals("NLST")
                        || command.equals("MLSD")) {
                    if (passive == null) {
                        ftpReply(out, "425 Use PASV primeiro");
                        continue;
                    }
                    String listArg = arg.startsWith("-") ? "" : arg;
                    File dir = ftpResolve(cwd, listArg);
                    ftpReply(out, "150 Abrindo conexão de dados");
                    Socket data = passive.accept();
                    passive.close();
                    passive = null;
                    OutputStream dataOut = data.getOutputStream();
                    if (isAllMode() && cwd.isEmpty() && listArg.isEmpty()) {
                        SimpleDateFormat fmt = new SimpleDateFormat("MMM dd HH:mm", Locale.US);
                        for (String[] volume : volumeEntries()) {
                            File volumeDir = new File(volume[1]);
                            if (command.equals("NLST")) {
                                dataOut.write((volume[0] + "\r\n").getBytes(StandardCharsets.UTF_8));
                            } else if (command.equals("MLSD")) {
                                dataOut.write(("Type=dir;Size=0; " + volume[0] + "\r\n")
                                        .getBytes(StandardCharsets.UTF_8));
                            } else {
                                dataOut.write(("drwxr-xr-x 1 owner group 0 "
                                        + fmt.format(new Date(volumeDir.lastModified()))
                                        + " " + volume[0] + "\r\n").getBytes(StandardCharsets.UTF_8));
                            }
                        }
                    } else if (dir != null && dir.isDirectory()) {
                        File[] children = dir.listFiles();
                        if (children != null) {
                            Arrays.sort(children, new Comparator<File>() {
                                @Override
                                public int compare(File a, File b) {
                                    return a.getName().compareToIgnoreCase(b.getName());
                                }
                            });
                            SimpleDateFormat fmt = new SimpleDateFormat(
                                    "MMM dd HH:mm", Locale.US);
                            for (File child : children) {
                                String childRel = cwd.isEmpty() ? child.getName()
                                        : cwd + "/" + child.getName();
                                if (isProtectedRel(childRel)) continue;
                                if (command.equals("NLST")) {
                                    dataOut.write((child.getName() + "\r\n")
                                            .getBytes(StandardCharsets.UTF_8));
                                } else if (command.equals("MLSD")) {
                                    dataOut.write(("Type=" + (child.isDirectory() ? "dir" : "file")
                                            + ";Size=" + (child.isDirectory() ? 0 : child.length())
                                            + "; " + child.getName() + "\r\n")
                                            .getBytes(StandardCharsets.UTF_8));
                                } else {
                                    String entry = (child.isDirectory() ? "drwxr-xr-x" : "-rw-r--r--")
                                            + " 1 owner group " + (child.isDirectory() ? 0 : child.length())
                                            + " " + fmt.format(new Date(child.lastModified()))
                                            + " " + child.getName() + "\r\n";
                                    dataOut.write(entry.getBytes(StandardCharsets.UTF_8));
                                }
                            }
                        }
                    }
                    dataOut.flush();
                    data.close();
                    ftpReply(out, "226 Lista enviada");
                } else if (command.equals("RETR")) {
                    File file = ftpResolve(cwd, arg);
                    if (passive == null) {
                        ftpReply(out, "425 Use PASV primeiro");
                    } else if (file == null || !file.isFile()) {
                        ftpReply(out, "550 Arquivo não encontrado ou protegido");
                    } else {
                        ftpReply(out, "150 Enviando " + file.getName());
                        Socket data = passive.accept();
                        passive.close();
                        passive = null;
                        FileInputStream fis = new FileInputStream(file);
                        OutputStream dataOut = data.getOutputStream();
                        byte[] buffer = new byte[65536];
                        int n;
                        while ((n = fis.read(buffer)) >= 0) dataOut.write(buffer, 0, n);
                        fis.close();
                        dataOut.flush();
                        data.close();
                        ftpReply(out, "226 Transferência concluída");
                    }
                } else if (command.equals("STOR")) {
                    File file = ftpResolve(cwd, arg);
                    if (passive == null) {
                        ftpReply(out, "425 Use PASV primeiro");
                    } else if (file == null || file.isDirectory()) {
                        ftpReply(out, "550 Destino inválido ou protegido");
                    } else {
                        ftpReply(out, "150 Recebendo " + file.getName());
                        Socket data = passive.accept();
                        passive.close();
                        passive = null;
                        File parent = file.getParentFile();
                        if (parent != null && !parent.exists()) parent.mkdirs();
                        InputStream dataIn = data.getInputStream();
                        FileOutputStream fos = new FileOutputStream(file);
                        byte[] buffer = new byte[65536];
                        int n;
                        while ((n = dataIn.read(buffer)) >= 0) fos.write(buffer, 0, n);
                        fos.flush();
                        fos.close();
                        data.close();
                        checkBackupControlFile(file.getName());
                        ftpReply(out, "226 Transferência concluída");
                    }
                } else if (command.equals("DELE")) {
                    File file = ftpResolve(cwd, arg);
                    if (file != null && file.isFile() && file.delete()) {
                        ftpReply(out, "250 Arquivo excluído");
                    } else {
                        ftpReply(out, "550 Não consegui excluir");
                    }
                } else if (command.equals("RMD") || command.equals("XRMD")) {
                    File dir = ftpResolve(cwd, arg);
                    if (dir != null && dir.isDirectory() && deleteRecursive(dir)) {
                        ftpReply(out, "250 Pasta excluída");
                    } else {
                        ftpReply(out, "550 Não consegui excluir a pasta");
                    }
                } else if (command.equals("MKD") || command.equals("XMKD")) {
                    File dir = ftpResolve(cwd, arg);
                    if (dir != null && (dir.exists() || dir.mkdirs())) {
                        ftpReply(out, "257 Pasta criada");
                    } else {
                        ftpReply(out, "550 Não consegui criar a pasta");
                    }
                } else if (command.equals("RNFR")) {
                    File file = ftpResolve(cwd, arg);
                    if (file != null && file.exists()) {
                        renameFrom = ftpRel(cwd, arg);
                        ftpReply(out, "350 Pronto para renomear");
                    } else {
                        ftpReply(out, "550 Não encontrado ou protegido");
                    }
                } else if (command.equals("RNTO")) {
                    File from = renameFrom == null ? null : resolve(renameFrom);
                    File to = ftpResolve(cwd, arg);
                    if (from != null && to != null && from.renameTo(to)) {
                        ftpReply(out, "250 Renomeado");
                    } else {
                        ftpReply(out, "550 Não consegui renomear");
                    }
                    renameFrom = null;
                } else if (command.equals("SITE")) {
                    String sub = arg.toUpperCase(Locale.US);
                    if (sub.equals("BACKUP ON")) {
                        setBackupEnabled(this, true);
                        runBackupAsync(this);
                        ftpReply(out, "200 Backup automático ativado");
                    } else if (sub.equals("BACKUP OFF")) {
                        setBackupEnabled(this, false);
                        ftpReply(out, "200 Backup automático desativado");
                    } else if (sub.equals("BACKUP NOW")) {
                        runBackupAsync(this);
                        ftpReply(out, "200 Backup iniciado");
                    } else if (sub.equals("BACKUP STATUS")) {
                        ftpReply(out, "200 " + (backupEnabled(this) ? "ativado" : "desativado")
                                + " · " + backupStatus(this));
                    } else {
                        ftpReply(out, "502 Use SITE BACKUP ON/OFF/NOW/STATUS");
                    }
                } else if (command.equals("SIZE")) {
                    File file = ftpResolve(cwd, arg);
                    if (file != null && file.isFile()) {
                        ftpReply(out, "213 " + file.length());
                    } else {
                        ftpReply(out, "550 Não encontrado");
                    }
                } else if (command.equals("MDTM")) {
                    File file = ftpResolve(cwd, arg);
                    if (file != null && file.exists()) {
                        SimpleDateFormat fmt = new SimpleDateFormat(
                                "yyyyMMddHHmmss", Locale.US);
                        ftpReply(out, "213 " + fmt.format(new Date(file.lastModified())));
                    } else {
                        ftpReply(out, "550 Não encontrado");
                    }
                } else {
                    ftpReply(out, "502 Comando não suportado");
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (passive != null) passive.close();
            } catch (IOException ignored) {
            }
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private void ftpReply(OutputStream out, String text) throws IOException {
        out.write((translate(this, text) + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    // ---------- Idioma ----------
    public static String language(Context context) {
        String value = context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE)
                .getString("idioma", "pt");
        return value == null ? "pt" : value;
    }

    public static void setLanguage(Context context, String lang) {
        context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE)
                .edit().putString("idioma", lang).apply();
    }

    public static void setAccessPassword(Context context, String password) {
        context.getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE)
                .edit().putString("pin", password).apply();
    }

    // {português, inglês, espanhol} — frases mais longas primeiro
    private static final String[][] PHRASES = {
            {"Conecte este Dispositivo a outro Dispositivo Android com o Meu Android NAS rodando como servidor e faça backup automático pra ele, sem precisar do navegador.", "Connect this Device to another Android Device running My Android NAS as a server and back up to it automatically, no browser needed.", "Conecta este Dispositivo a otro Dispositivo Android con Mi Android NAS como servidor y haz copia automática hacia él, sin navegador."},
            {"Copia a pasta de origem para um ou mais armazenamentos (pendrive, cartão SD, HD externo — pode ser por hub USB), só o que mudou, sem apagar nada dos destinos.", "Copies the source folder to one or more storage devices (USB drive, SD card, external HDD — a USB hub works), only what changed, never deleting anything from destinations.", "Copia la carpeta de origen a uno o más almacenamientos (pendrive, tarjeta SD, disco externo — puede ser por hub USB), solo lo que cambió, sin borrar nada de los destinos."},
            {"Escolha o que o servidor vai mostrar: o armazenamento do Dispositivo Android, um cartão SD, um pendrive conectado, ou todos de uma vez.", "Choose what the server shows: the Android Device storage, an SD card, a connected USB drive, or all at once.", "Elige lo que muestra el servidor: el almacenamiento del Dispositivo Android, una tarjeta SD, un pendrive conectado, o todos a la vez."},
            {"Uma pasta com senha fica bloqueada na rede: ela não abre pelo site, pelo Windows nem pelo gerenciador de arquivos até você tirar a senha aqui no app.", "A password folder is locked on the network: whoever accesses it must type the password created here in the app.", "Una carpeta con contraseña queda bloqueada en la red: quien acceda debe escribir la contraseña creada aquí en la app."},
            {"Dicas: mantenha o Dispositivo Android ligado, na tomada e conectado ao Wi-Fi. O Dispositivo que vai acessar precisa estar na mesma rede. Se o Android fechar o app, desative a otimização de bateria para ele.", "Tips: keep the Android Device on, plugged in and connected to Wi-Fi. The accessing Device must be on the same network. If Android closes the app, disable battery optimization for it.", "Consejos: mantén el Dispositivo Android encendido, enchufado y conectado al Wi-Fi. El Dispositivo que accede debe estar en la misma red. Si Android cierra la app, desactiva la optimización de batería para ella."},
            {"Crie uma senha para esta pasta. Guarde bem: sem ela, a pasta continua bloqueada na rede.", "Create a password for this folder. Keep it safe: without it, the folder stays locked on the network.", "Crea una contraseña para esta carpeta. Guárdala bien: sin ella, la carpeta sigue bloqueada en la red."},
            {"Não consegui listar as pastas. Confira a permissão de acesso aos arquivos.", "Could not list folders. Check the file access permission.", "No pude listar las carpetas. Comprueba el permiso de acceso a los archivos."},
            {"Armazenamento do Dispositivo Android (tudo)", "Android Device storage (everything)", "Almacenamiento del Dispositivo Android (todo)"},
            {"Armazenamento deste Dispositivo (tudo)", "This Device storage (everything)", "Almacenamiento de este Dispositivo (todo)"},
            {"Nenhum armazenamento removível conectado agora", "No removable storage connected right now", "Ningún almacenamiento extraíble conectado ahora"},
            {"Endereço do servidor (ex.: 192.168.0.10:8080)", "Server address (e.g. 192.168.0.10:8080)", "Dirección del servidor (ej.: 192.168.0.10:8080)"},
            {"Backup para outro servidor", "Backup to another server", "Copia a otro servidor"},
            {"Intervalo do backup automático", "Automatic backup interval", "Intervalo de la copia automática"},
            {"Desativar backup automático", "Disable automatic backup", "Desactivar copia automática"},
            {"Ativar backup automático", "Enable automatic backup", "Activar copia automática"},
            {"Backup automático ativado", "Automatic backup enabled", "Copia automática activada"},
            {"Backup automático desativado", "Automatic backup disabled", "Copia automática desactivada"},
            {"Senha de acesso do servidor", "Server access password", "Contraseña de acceso del servidor"},
            {"Nome deste Dispositivo", "Name of this Device", "Nombre de este Dispositivo"},
            {"Servidor de destino", "Destination server", "Servidor de destino"},
            {"Escolher pasta de origem", "Choose source folder", "Elegir carpeta de origen"},
            {"Destinos do backup", "Backup destinations", "Destinos de la copia"},
            {"Intervalo do backup", "Backup interval", "Intervalo de la copia"},
            {"Configurar backup", "Configure backup", "Configurar copia"},
            {"Fazer backup agora", "Back up now", "Hacer copia ahora"},
            {"Desativar backup", "Disable backup", "Desactivar copia"},
            {"Ativar backup", "Enable backup", "Activar copia"},
            {"Backup ativado", "Backup enabled", "Copia activada"},
            {"Backup desativado", "Backup disabled", "Copia desactivada"},
            {"Pasta de origem: ", "Source folder: ", "Carpeta de origen: "},
            {"Pasta de origem", "Source folder", "Carpeta de origen"},
            {"Repetir a cada ", "Repeat every ", "Repetir cada "},
            {"O que enviar", "What to send", "Qué enviar"},
            {"Armazenamento alterado: ", "Storage changed: ", "Almacenamiento cambiado: "},
            {"Tirar a senha de “", "Remove the password from “", "Quitar la contraseña de “"},
            {"Colocar senha em “", "Set a password on “", "Poner contraseña en “"},
            {"Digite a senha atual da pasta.", "Type the folder's current password.", "Escribe la contraseña actual de la carpeta."},
            {"Senha removida de ", "Password removed from ", "Contraseña quitada de "},
            {" protegida", " protected", " protegida"},
            {"Modo escuro", "Dark mode", "Modo oscuro"},
            {"Modo claro", "Light mode", "Modo claro"},
            {"Início", "Home", "Inicio"},
            {"A cada ", "Every ", "Cada "},
            {"Salvar", "Save", "Guardar"},
            {"Último backup falhou (", "Last backup failed (", "La última copia falló ("},
            {"Último backup: ", "Last backup: ", "Última copia: "},
            {"Backup em andamento…", "Backup in progress…", "Copia en curso…"},
            {"Nenhum backup feito ainda", "No backup done yet", "Aún no se hizo ninguna copia"},
            {" arquivos copiados (", " files copied (", " archivos copiados ("},
            {" enviados (", " sent (", " enviados ("},
            {"Digite o PIN de 4 números que aparece no app", "Type the access password shown in the app", "Escribe la contraseña de acceso que aparece en la app"},
            {"para acessar os arquivos deste Dispositivo", "to access the files on this Device", "para acceder a los archivos de este Dispositivo"},
            {"Só quer deixar um recado?", "Just want to leave a message?", "¿Solo quieres dejar un mensaje?"},
            {"O app ainda não tem permissão para ver os arquivos.", "The app does not have permission to see the files yet.", "La app aún no tiene permiso para ver los archivos."},
            {"e toque em", "and tap", "y toca"},
            {"Permitir acesso aos arquivos", "Allow access to files", "Permitir acceso a los archivos"},
            {"Depois recarregue esta página.", "Then reload this page.", "Después recarga esta página."},
            {"Pasta não encontrada ou sem acesso.", "Folder not found or no access.", "Carpeta no encontrada o sin acceso."},
            {"Voltar para a pasta principal", "Back to the main folder", "Volver a la carpeta principal"},
            {"Arquivos do Dispositivo Android, acessíveis neste Dispositivo.", "Files from the Android Device, accessible on this Device.", "Archivos del Dispositivo Android, accesibles en este Dispositivo."},
            {"Buscar nesta pasta…", "Search in this folder…", "Buscar en esta carpeta…"},
            {"Enviar arquivos para esta pasta", "Upload files to this folder", "Enviar archivos a esta carpeta"},
            {"Nova pasta", "New folder", "Nueva carpeta"},
            {"Nome da pasta", "Folder name", "Nombre de la carpeta"},
            {"Criar pasta", "Create folder", "Crear carpeta"},
            {"O Android não deixou ver o conteúdo desta pasta.", "Android did not allow viewing this folder's contents.", "Android no permitió ver el contenido de esta carpeta."},
            {"Confira no Dispositivo Android se o app tem a permissão", "Check on the Android Device whether the app has the permission", "Comprueba en el Dispositivo Android si la app tiene el permiso"},
            {"Acesso a todos os arquivos", "All files access", "Acceso a todos los archivos"},
            {"Nenhuma pasta aqui.", "No folders here.", "No hay carpetas aquí."},
            {"Nenhum arquivo aqui.", "No files here.", "No hay archivos aquí."},
            {"Pasta vazia", "Empty folder", "Carpeta vacía"},
            {"Cor da pasta", "Folder color", "Color de la carpeta"},
            {"Mudar cor", "Change color", "Cambiar color"},
            {"Baixar .zip", "Download .zip", "Descargar .zip"},
            {"Escolha pelo menos um arquivo.", "Choose at least one file.", "Elige al menos un archivo."},
            {"falha de rede", "network failure", "fallo de red"},
            {"Pronto! Recarregando…", "Done! Reloading…", "¡Listo! Recargando…"},
            {"Enviando ", "Uploading ", "Enviando "},
            {" de ", " of ", " de "},
            {"Armazenamento do Dispositivo Android", "Android Device storage", "Almacenamiento del Dispositivo Android"},
            {"usados de", "used of", "usados de"},
            {"livres", "free", "libres"},
            {"As mensagens ficam salvas no Dispositivo Android.", "Messages are saved on the Android Device.", "Los mensajes se guardan en el Dispositivo Android."},
            {"Nenhuma mensagem ainda. Seja o primeiro!", "No messages yet. Be the first!", "Aún no hay mensajes. ¡Sé el primero!"},
            {"Seu nome", "Your name", "Tu nombre"},
            {"Mensagem", "Message", "Mensaje"},
            {"Enviar para o mural", "Post to the board", "Enviar al tablero"},
            {"Mensagens", "Messages", "Mensajes"},
            {"Funcionou!", "It worked!", "¡Funcionó!"},
            {"Toque na foto para ampliar ou voltar ao tamanho da tela.", "Tap the photo to zoom in or back to fit the screen.", "Toca la foto para ampliarla o volver al tamaño de la pantalla."},
            {"Também dá pra usar a pinça com dois dedos.", "You can also pinch with two fingers.", "También puedes usar el gesto de pinza con dos dedos."},
            {"Arquivo não encontrado", "File not found", "Archivo no encontrado"},
            {"Pasta não encontrada", "Folder not found", "Carpeta no encontrada"},
            {"Pasta protegida com senha", "Password-protected folder", "Carpeta protegida con contraseña"},
            {"Esta pasta está bloqueada. Digite a senha criada no app para acessar.", "This folder is locked. Type the password created in the app to access it.", "Esta carpeta está bloqueada. Escribe la contraseña creada en la app para acceder."},
            {"Senha incorreta. Tente de novo.", "Wrong password. Try again.", "Contraseña incorrecta. Inténtalo de nuevo."},
            {"Desbloquear pasta", "Unlock folder", "Desbloquear carpeta"},
            {"Senha da pasta", "Folder password", "Contraseña de la carpeta"},
            {"PIN incorreto. Tente de novo.", "Wrong password. Try again.", "Contraseña incorrecta. Inténtalo de nuevo."},
            {"Abrir o mural", "Open the board", "Abrir el tablero"},
            {"Seus arquivos na sua rede Wi-Fi", "Your files on your Wi-Fi network", "Tus archivos en tu red Wi-Fi"},
            {"Armazenamento disponível na rede", "Storage available on the network", "Almacenamiento disponible en la red"},
            {"Escolha o que o servidor vai mostrar: o armazenamento do Dispositivo Android, um cartão SD, um pendrive conectado, ou todos de uma vez.", "Choose what the server shows: the Android Device storage, an SD card, a connected USB drive, or all at once.", "Elige lo que muestra el servidor: el almacenamiento del Dispositivo Android, una tarjeta SD, un pendrive conectado, o todos a la vez."},
            {"Atualizar lista de armazenamentos", "Refresh storage list", "Actualizar lista de almacenamientos"},
            {"Pastas com senha", "Password folders", "Carpetas con contraseña"},
            {"Uma pasta com senha fica bloqueada na rede: ela não abre pelo site, pelo Windows nem pelo gerenciador de arquivos até você tirar a senha aqui no app.", "A password folder is locked on the network: whoever accesses it must type the password created here in the app.", "Una carpeta con contraseña queda bloqueada en la red: quien acceda debe escribir la contraseña creada aquí en la app."},
            {"Não consegui listar as pastas. Confira a permissão de acesso aos arquivos.", "Could not list folders. Check the file access permission.", "No pude listar las carpetas. Comprueba el permiso de acceso a los archivos."},
            {"Nenhuma pasta neste armazenamento.", "No folders in this storage.", "No hay carpetas en este almacenamiento."},
            {"Tirar senha", "Remove password", "Quitar contraseña"},
            {"Colocar senha", "Set password", "Poner contraseña"},
            {"Abrir o site neste Dispositivo Android", "Open the site on this Android Device", "Abrir el sitio en este Dispositivo Android"},
            {"Formas de acesso", "Ways to access", "Formas de acceso"},
            {"Site no navegador do Dispositivo", "Site in the Device browser", "Sitio en el navegador del Dispositivo"},
            {"Windows (Explorador de Arquivos → Mapear unidade de rede)", "Windows (File Explorer → Map network drive)", "Windows (Explorador de archivos → Conectar a unidad de red)"},
            {"Gerenciador de arquivos do celular (FTP ou WebDAV, em “armazenamento de rede/remoto”)", "Phone file manager (FTP or WebDAV, under “network/remote storage”)", "Gestor de archivos del celular (FTP o WebDAV, en “almacenamiento de red/remoto”)"},
            {"Usuário: nas · Senha: o PIN acima", "User: nas · Password: the access password above", "Usuario: nas · Contraseña: la contraseña de acceso de arriba"},
            {"Dicas: mantenha o Dispositivo Android ligado, na tomada e conectado ao Wi-Fi. O Dispositivo que vai acessar precisa estar na mesma rede. Se o Android fechar o app, desative a otimização de bateria para ele.", "Tips: keep the Android Device on, plugged in and connected to Wi-Fi. The accessing Device must be on the same network. If Android closes the app, disable battery optimization for it.", "Consejos: mantén el Dispositivo Android encendido, enchufado y conectado al Wi-Fi. El Dispositivo que accede debe estar en la misma red. Si Android cierra la app, desactiva la optimización de batería para ella."},
            {"Servidor ligado", "Server on", "Servidor encendido"},
            {"Servidor desligado", "Server off", "Servidor apagado"},
            {"Ligar servidor", "Start server", "Encender servidor"},
            {"Desligar servidor", "Stop server", "Apagar servidor"},
            {"Ligando servidor…", "Starting server…", "Encendiendo servidor…"},
            {"Toque em “Ligar servidor” para começar.", "Tap “Start server” to begin.", "Toca “Encender servidor” para empezar."},
            {"IP do Wi-Fi não detectado", "Wi-Fi IP not detected", "IP de Wi-Fi no detectada"},
            {"PIN de acesso", "Access password", "Contraseña de acceso"},
            {"Ligue o servidor primeiro", "Start the server first", "Enciende el servidor primero"},
            {"Acesso aos arquivos já permitido", "File access already allowed", "Acceso a los archivos ya permitido"},
            {"Armazenamento alterado", "Storage changed", "Almacenamiento cambiado"},
            {"Lista atualizada", "List updated", "Lista actualizada"},
            {"Todos os armazenamentos", "All storage", "Todos los almacenamientos"},
            {"Cartão SD / USB", "SD card / USB", "Tarjeta SD / USB"},
            {"removível", "removable", "extraíble"},
            {"Disponível na rede", "Available on the network", "Disponible en la red"},
            {"Não consegui ler o armazenamento selecionado.", "Could not read the selected storage.", "No pude leer el almacenamiento seleccionado."},
            {"carregando", "charging", "cargando"},
            {"Bateria do Dispositivo Android", "Android Device battery", "Batería del Dispositivo Android"},
            {"Escolha qual armazenamento você quer acessar.", "Choose which storage you want to access.", "Elige qué almacenamiento quieres acceder."},
            {"Armazenamentos", "Storage devices", "Almacenamientos"},
            {"usado", "used", "usado"},
            {"usados", "used", "usados"},
            {"Configurações", "Settings", "Configuración"},
            {"Idioma", "Language", "Idioma"},
            {"Senha de acesso", "Access password", "Contraseña de acceso"},
            {"Criar senha de acesso", "Create access password", "Crear contraseña de acceso"},
            {"Essa senha será pedida para quem acessar pelo site, pelo Windows e pelo gerenciador de arquivos.", "This password will be asked from whoever accesses via the site, Windows and the file manager.", "Esta contraseña se pedirá a quien acceda por el sitio, Windows y el gestor de archivos."},
            {"Use pelo menos 4 caracteres", "Use at least 4 characters", "Usa al menos 4 caracteres"},
            {"Senha de acesso alterada", "Access password changed", "Contraseña de acceso cambiada"},
            {"Confirmar", "Confirm", "Confirmar"},
            {"Cancelar", "Cancel", "Cancelar"},
            {"Senha", "Password", "Contraseña"},
            {"Senha incorreta", "Wrong password", "Contraseña incorrecta"},
            {"Arquivos", "Files", "Archivos"},
            {"Armazenamento", "Storage", "Almacenamiento"},
            {"Servidor", "Server", "Servidor"},
            {"Mural", "Board", "Tablero"},
            {"Entrar", "Enter", "Entrar"},
            {"Enviar", "Upload", "Enviar"},
            {"Abrir", "Open", "Abrir"},
            {"Baixar", "Download", "Descargar"},
            {"Excluir", "Delete", "Eliminar"},
            {"Voltar", "Back", "Volver"},
            {"Pastas", "Folders", "Carpetas"},
            {"item", "item", "elemento"},
            {"itens", "items", "elementos"},
            {"Total", "Total", "Total"},
            {"Meu Android NAS ligado", "My Android NAS is on", "Mi Android NAS encendido"},
            {"Mantém o Meu Android NAS no ar", "Keeps My Android NAS running", "Mantiene Mi Android NAS activo"},
            {"FTP pronto", "FTP ready", "FTP listo"},
            {"Preciso da senha (o PIN do app)", "Password required (the app access password)", "Necesito la contraseña (la de acceso de la app)"},
            {"Bem-vindo ao Meu Android NAS", "Welcome to My Android NAS", "Bienvenido a Mi Android NAS"},
            {"Faça login primeiro", "Log in first", "Inicia sesión primero"},
            {"Até logo", "Goodbye", "Hasta luego"},
            {"Backup automático ativado", "Automatic backup enabled", "Copia automática activada"},
            {"Backup automático desativado", "Automatic backup disabled", "Copia automática desactivada"},
            {"Backup iniciado", "Backup started", "Copia iniciada"},
            {"ativado", "enabled", "activado"},
            {"desativado", "disabled", "desactivado"},
            {"Verificar atualizações", "Check for updates", "Buscar actualizaciones"},
            {"Atualização disponível", "Update available", "Actualización disponible"},
            {"Nova versão do Meu Android NAS: v", "New version of My Android NAS: v", "Nueva versión de Mi Android NAS: v"},
            {"Você está na v", "You are on v", "Estás en la v"},
            {"Baixe e instale por cima; seus dados e configurações ficam.", "Download and install over it; your data and settings stay.", "Descarga e instala encima; tus datos y ajustes se quedan."},
            {"Depois", "Later", "Después"},
            {"Você já está na versão mais recente", "You are already on the latest version", "Ya estás en la versión más reciente"},
            {"Não consegui verificar atualizações agora", "Could not check for updates right now", "No pude buscar actualizaciones ahora"},
    };

    public static String translate(Context context, String text) {
        if (text == null) return null;
        String lang = language(context);
        if ("pt".equals(lang)) return text;
        int index = "en".equals(lang) ? 1 : 2;
        String result = text;
        for (String[] phrase : PHRASES) {
            if (result.contains(phrase[0])) {
                result = result.replace(phrase[0], phrase[index]);
            }
        }
        return result;
    }

    // ---------- Desbloqueio de pastas ----------
    private static final ThreadLocal<java.util.Set<String>> UNLOCKED =
            new ThreadLocal<java.util.Set<String>>() {
                @Override
                protected java.util.Set<String> initialValue() {
                    return new java.util.HashSet<>();
                }
            };

    private String protectedFolderFor(String rel) {
        if (rel == null || rel.isEmpty()) return null;
        String clean = rel.replace("\\", "/");
        while (clean.startsWith("/")) clean = clean.substring(1);
        if (isAllMode()) {
            int slash = clean.indexOf('/');
            if (slash > 0) {
                String inner = protectedFolderFor(clean.substring(slash + 1));
                if (inner != null) return inner;
            }
        }
        JSONObject map = protectedFolders(this);
        java.util.Iterator<String> keys = map.keys();
        while (keys.hasNext()) {
            String folder = keys.next();
            if (clean.equals(folder) || clean.startsWith(folder + "/")) return folder;
        }
        return null;
    }

    private String unlockToken(String folder) {
        String saved = protectedFolders(this).optString(folder, "");
        try {
            java.security.MessageDigest digest =
                    java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(("unlock:" + folder + ":" + saved + ":" + sessionToken())
                    .getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format(Locale.US, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void loadUnlockedFromCookie(Map<String, String> headers) {
        java.util.Set<String> unlocked = UNLOCKED.get();
        unlocked.clear();
        String cookie = headers.getOrDefault("cookie", "");
        JSONObject map = protectedFolders(this);
        java.util.Iterator<String> keys = map.keys();
        while (keys.hasNext()) {
            String folder = keys.next();
            if (cookie.contains("desbloqueio=" + unlockToken(folder))
                    || cookie.contains("," + unlockToken(folder))) {
                unlocked.add(folder);
            }
        }
    }

    private boolean verifyFolderPassword(String folder, String password) {
        String saved = protectedFolders(this).optString(folder, "");
        return !saved.isEmpty() && saved.equals(passwordHash(folder, password));
    }

    // Retorna a pasta cuja senha é esta, ou null
    private String folderForPassword(String password) {
        JSONObject map = protectedFolders(this);
        java.util.Iterator<String> keys = map.keys();
        while (keys.hasNext()) {
            String folder = keys.next();
            if (verifyFolderPassword(folder, password)) return folder;
        }
        return null;
    }

    private String unlockHtml(String rel, String error) {
        String folder = protectedFolderFor(rel);
        String name = folder == null ? rel : folder;
        return layoutStart("Pasta protegida com senha", "arquivos")
                + "<div class=\"cartao\" style=\"max-width:440px;margin:24px auto\">"
                + "<div><svg width=\"56\" height=\"56\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M12,2 A5,5 0 0,1 17,7 L17,10 L19,10 Q20,10 20,11 L20,20 Q20,21 19,21 L5,21 Q4,21 4,20 L4,11 Q4,10 5,10 L7,10 L7,7 A5,5 0 0,1 12,2 Z M12,5 A2.5,2.5 0 0,0 9.5,7.5 L9.5,10 L14.5,10 L14.5,7.5 A2.5,2.5 0 0,0 12,5 Z\"/></svg></div>"
                + "<h1 style=\"font-size:26px\">Pasta protegida com senha</h1>"
                + "<p class=\"meta\"><strong>" + escapeHtml(name) + "</strong></p>"
                + "<p class=\"meta\">Esta pasta está bloqueada. Digite a senha criada no app para acessar.</p>"
                + (error.isEmpty() ? "" : "<p class=\"erro\">" + escapeHtml(error) + "</p>")
                + "<form method=\"post\" action=\"/desbloquear\">"
                + "<input type=\"hidden\" name=\"path\" value=\"" + escapeHtml(rel) + "\">"
                + "<label for=\"senha\">Senha da pasta</label>"
                + "<input id=\"senha\" name=\"senha\" type=\"password\" autocomplete=\"current-password\" required autofocus>"
                + "<button type=\"submit\">Desbloquear pasta</button></form>"
                + "<p class=\"meta\" style=\"margin-top:14px\"><a href=\"/arquivos\">Voltar</a></p>"
                + "</div>" + layoutEnd();
    }

    // ---------- Todos os armazenamentos (raiz virtual) ----------
    private boolean isAllMode() {
        return ROOT_ALL.equals(selectedRoot(this));
    }

    // Volumes reais {rótulo, caminho absoluto}, sem a opção "todos"
    private List<String[]> volumeEntries() {
        List<String[]> entries = new ArrayList<>();
        for (String[] volume : storageVolumes(this)) {
            if (ROOT_ALL.equals(volume[1])) continue;
            String path = volume[1].isEmpty()
                    ? Environment.getExternalStorageDirectory().getAbsolutePath()
                    : volume[1];
            entries.add(new String[]{volume[0], path});
        }
        return entries;
    }

    private String volumesHtml() {
        StringBuilder html = new StringBuilder();
        html.append(layoutStart("Arquivos", "arquivos"));
        html.append("<h1>Arquivos</h1>")
                .append("<p class=\"meta\">Escolha qual armazenamento você quer acessar.</p>")
                .append("<input class=\"busca\" id=\"busca\" type=\"search\" placeholder=\"Buscar nesta pasta…\">");
        if (!hasFileAccess(this)) {
            html.append("<div class=\"cartao\"><p class=\"erro\">O app ainda não tem permissão para ver os arquivos.</p>")
                    .append("<p class=\"meta\">No Dispositivo Android, abra o app <strong>Meu Android NAS</strong> e toque em ")
                    .append("<strong>“Permitir acesso aos arquivos”</strong>. Depois recarregue esta página.</p></div>");
        }
        List<String[]> volumes = volumeEntries();
        html.append("<h2>Armazenamentos <span class=\"qtd\">").append(volumes.size()).append("</span></h2>");
        html.append("<div class=\"grade\">");
        for (String[] volume : volumes) {
            File dir = new File(volume[1]);
            File[] inside = dir.listFiles();
            int count = inside == null ? 0 : inside.length;
            String countLabel = count == 0 ? "Pasta vazia"
                    : count == 1 ? "1 item" : count + " itens";
            String storageInfo = "";
            try {
                StatFs stat = new StatFs(volume[1]);
                storageInfo = formatSize(stat.getAvailableBytes()) + " livres de "
                        + formatSize(stat.getTotalBytes());
            } catch (Exception ignored) {
            }
            html.append("<article class=\"pasta\" data-nome=\"")
                    .append(escapeHtml(volume[0].toLowerCase(Locale.US)))
                    .append("\" style=\"background:").append(folderColor(volume[0])).append("\">")
                    .append("<a class=\"nome\" href=\"/arquivos?path=").append(urlEncode(volume[0]))
                    .append("\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M3,5 Q3,3 5,3 L10,3 L12,5 L19,5 Q21,5 21,7 L21,17 Q21,19 19,19 L5,19 Q3,19 3,17 Z\"/></svg> ").append(escapeHtml(volume[0])).append("</a>")
                    .append("<div class=\"itens\">").append(countLabel);
            if (!storageInfo.isEmpty()) {
                html.append("<br>").append(storageInfo);
            }
            html.append("</div><div class=\"acoes\">")
                    .append("<a class=\"botao\" href=\"/arquivos?path=").append(urlEncode(volume[0]))
                    .append("\">Abrir</a></div></article>");
        }
        html.append("</div>");
        html.append("<script>document.getElementById('busca').addEventListener('input',e=>{")
                .append("const q=e.target.value.toLowerCase();")
                .append("document.querySelectorAll('[data-nome]').forEach(el=>{")
                .append("el.style.display=el.dataset.nome.includes(q)?'':'none';});});</script>");
        html.append(layoutEnd());
        return html.toString();
    }

    // ---------- HTTP ----------
    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(120000);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 65536);
            OutputStream out = socket.getOutputStream();

            String headerText = readHeaders(in);
            if (headerText == null || headerText.trim().isEmpty()) {
                socket.close();
                return;
            }
            String[] lines = headerText.split("\r\n");
            String[] parts = lines[0].trim().split("\\s+");
            String method = parts.length > 0 ? parts[0].toUpperCase(Locale.US) : "GET";
            String rawPath = parts.length > 1 ? parts[1] : "/";
            String path = rawPath;
            Map<String, String> query = new HashMap<>();
            int q = rawPath.indexOf('?');
            if (q >= 0) {
                path = rawPath.substring(0, q);
                query = parseForm(rawPath.substring(q + 1));
            }
            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.US),
                            lines[i].substring(colon + 1).trim());
                }
            }
            long contentLength = 0;
            try {
                contentLength = Long.parseLong(headers.getOrDefault("content-length", "0"));
            } catch (Exception ignored) {
            }

            boolean authed = isAuthed(headers);
            loadUnlockedFromCookie(headers);

            // WebDAV para o Explorador de Arquivos do Windows
            if (path.equals("/dav") || path.startsWith("/dav/")) {
                handleDav(in, out, method, path, headers, contentLength);
                out.flush();
                socket.close();
                return;
            }

            // Upload em streaming (arquivo grande não vai pra memória)
            if ("POST".equals(method) && "/upload".equals(path)) {
                if (!authed) {
                    drain(in, contentLength);
                    send(out, 401, "text/plain; charset=utf-8", "PIN necessário");
                } else {
                    handleUpload(in, out, query, contentLength);
                }
                out.flush();
                socket.close();
                return;
            }

            if ("POST".equals(method) && "/backup-receber".equals(path)) {
                if (!authed) {
                    drain(in, contentLength);
                    send(out, 401, "text/plain; charset=utf-8", "PIN necessário");
                } else {
                    handleBackupReceive(in, out, query, contentLength);
                }
                out.flush();
                socket.close();
                return;
            }

            String body = "";
            if (contentLength > 0) {
                int toRead = (int) Math.min(contentLength, 262144);
                byte[] buffer = new byte[toRead];
                int read = 0;
                while (read < toRead) {
                    int n = in.read(buffer, read, toRead - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buffer, 0, read, StandardCharsets.UTF_8);
            }

            if ("POST".equals(method) && "/login".equals(path)) {
                Map<String, String> form = parseForm(body);
                if (pin(this).equals(form.getOrDefault("pin", "").trim())) {
                    sendRedirect(out, "/arquivos", "sessao=" + sessionToken() + "; Path=/; Max-Age=2592000; HttpOnly");
                } else {
                    send(out, 200, "text/html; charset=utf-8", loginHtml("PIN incorreto. Tente de novo."));
                }
            } else if ("GET".equals(method) && ("/".equals(path) || "/index.html".equals(path))) {
                if (authed) {
                    sendRedirect(out, "/arquivos", null);
                } else {
                    send(out, 200, "text/html; charset=utf-8", loginHtml(""));
                }
            } else if ("GET".equals(method) && "/arquivos".equals(path)) {
                if (!authed) {
                    sendRedirect(out, "/", null);
                } else {
                    send(out, 200, "text/html; charset=utf-8", filesHtml(query.getOrDefault("path", "")));
                }
            } else if ("GET".equals(method) && "/baixar".equals(path)) {
                if (!authed) sendRedirect(out, "/", null);
                else serveFile(out, query.getOrDefault("path", ""), true, headers.get("range"));
            } else if ("GET".equals(method) && "/icone.png".equals(path)) {
                serveIcon(out);
            } else if ("GET".equals(method) && "/abrir".equals(path)) {
                if (!authed) {
                    sendRedirect(out, "/", null);
                } else {
                    String rel = query.getOrDefault("path", "");
                    File target = resolve(rel);
                    String mime = target == null ? "" : mimeType(target.getName());
                    if (target != null && target.isFile()
                            && (mime.startsWith("image/") || mime.startsWith("video/")
                            || mime.startsWith("audio/"))) {
                        send(out, 200, "text/html; charset=utf-8", viewerHtml(rel, target, mime));
                    } else {
                        serveFile(out, rel, false, headers.get("range"));
                    }
                }
            } else if ("GET".equals(method) && "/ver".equals(path)) {
                if (!authed) sendRedirect(out, "/", null);
                else serveFile(out, query.getOrDefault("path", ""), false, headers.get("range"));
            } else if ("GET".equals(method) && "/baixar-pasta".equals(path)) {
                if (!authed) sendRedirect(out, "/", null);
                else serveZip(out, query.getOrDefault("path", ""));
            } else if ("POST".equals(method) && "/nova-pasta".equals(path)) {
                if (!authed) {
                    sendRedirect(out, "/", null);
                } else {
                    Map<String, String> form = parseForm(body);
                    String parent = form.getOrDefault("path", "");
                    String name = sanitizeName(form.getOrDefault("nome", ""));
                    File dir = resolve(parent);
                    if (dir != null && !name.isEmpty()) {
                        new File(dir, name).mkdirs();
                    }
                    sendRedirect(out, "/arquivos?path=" + urlEncode(parent), null);
                }
            } else if ("POST".equals(method) && "/desbloquear".equals(path)) {
                if (!authed) {
                    sendRedirect(out, "/", null);
                } else {
                    Map<String, String> form = parseForm(body);
                    String rel = form.getOrDefault("path", "");
                    String folder = protectedFolderFor(rel);
                    if (folder != null && verifyFolderPassword(folder, form.getOrDefault("senha", ""))) {
                        String existing = headers.getOrDefault("cookie", "");
                        StringBuilder cookieValue = new StringBuilder("desbloqueio=");
                        java.util.Set<String> unlocked = new java.util.HashSet<>(UNLOCKED.get());
                        unlocked.add(folder);
                        boolean first = true;
                        for (String f : unlocked) {
                            if (!first) cookieValue.append(",");
                            cookieValue.append(unlockToken(f));
                            first = false;
                        }
                        cookieValue.append("; Path=/; HttpOnly");
                        sendRedirect(out, "/arquivos?path=" + urlEncode(rel), cookieValue.toString());
                    } else {
                        send(out, 200, "text/html; charset=utf-8",
                                unlockHtml(rel, "Senha incorreta. Tente de novo."));
                    }
                }
            } else if ("POST".equals(method) && "/cor-pasta".equals(path)) {
                if (!authed) {
                    sendRedirect(out, "/", null);
                } else {
                    Map<String, String> form = parseForm(body);
                    saveFolderColor(form.getOrDefault("path", ""), form.getOrDefault("cor", ""));
                    sendRedirect(out, "/arquivos?path=" + urlEncode(form.getOrDefault("voltar", "")), null);
                }
            } else if ("POST".equals(method) && "/excluir".equals(path)) {
                if (!authed) {
                    sendRedirect(out, "/", null);
                } else {
                    Map<String, String> form = parseForm(body);
                    String target = form.getOrDefault("path", "");
                    File file = resolve(target);
                    if (file != null && !file.equals(rootDir())) {
                        deleteRecursive(file);
                    }
                    sendRedirect(out, "/arquivos?path=" + urlEncode(parentPath(target)), null);
                }
            } else if ("GET".equals(method) && "/backup-existe".equals(path)) {
                if (!authed) {
                    send(out, 401, "text/plain; charset=utf-8", "PIN necessário");
                } else {
                    File target = backupReceivedFile(query.getOrDefault("dispositivo", ""),
                            query.getOrDefault("caminho", ""));
                    long size = -1;
                    try {
                        size = Long.parseLong(query.getOrDefault("tamanho", "-1"));
                    } catch (Exception ignored) {
                    }
                    boolean exists = target != null && target.isFile() && target.length() == size;
                    send(out, exists ? 200 : 404, "text/plain; charset=utf-8",
                            exists ? "existe" : "novo");
                }
            } else if ("POST".equals(method) && "/backup-concluido".equals(path)) {
                if (!authed) {
                    send(out, 401, "text/plain; charset=utf-8", "PIN necessário");
                } else {
                    if (backupEnabled(this)) runBackupAsync(this);
                    send(out, 200, "text/plain; charset=utf-8", "OK");
                }
            } else if ("GET".equals(method) && "/cameras".equals(path)) {
                if (!authed) sendRedirect(out, "/", null);
                else send(out, 200, "text/html; charset=utf-8", camerasHtml());
            } else if ("GET".equals(method) && "/cam-recordings".equals(path)) {
                if (!authed) send(out, 401, "application/json", "[]");
                else send(out, 200, "application/json; charset=utf-8", camRecordingsJson());
            } else if ("GET".equals(method) && "/cam-file".equals(path)) {
                if (!authed) sendRedirect(out, "/", null);
                else serveCamFile(out, query.getOrDefault("f", ""), headers.get("range"));
            } else if ("GET".equals(method) && "/cam-debug".equals(path)) {
                if (!authed) send(out, 401, "text/plain", "PIN");
                else {
                    int ch = 0;
                    try { ch = Integer.parseInt(query.getOrDefault("ch", "0")); } catch (Exception ignored) {}
                    send(out, 200, "text/plain; charset=utf-8", CamLive.debug(this, ch));
                }
            } else if ("GET".equals(method) && "/cam-live".equals(path)) {
                if (!authed) send(out, 401, "text/plain", "PIN");
                else serveCamLive(out, query.getOrDefault("ch", "0"));
            } else if ("GET".equals(method) && "/cam-snapshot".equals(path)) {
                if (!authed) send(out, 401, "text/plain", "PIN");
                else serveCamSnapshot(out, query.getOrDefault("ch", "0"));
            } else if ("GET".equals(method) && "/backup".equals(path)) {
                if (!authed) sendRedirect(out, "/", null);
                else send(out, 200, "text/html; charset=utf-8", backupHtml());
            } else if ("POST".equals(method) && "/backup".equals(path)) {
                if (!authed) {
                    sendRedirect(out, "/", null);
                } else {
                    Map<String, String> form = parseForm(body);
                    String acao = form.getOrDefault("acao", "");
                    if (acao.equals("ativar")) {
                        setBackupEnabled(this, true);
                        runBackupAsync(this);
                    } else if (acao.equals("desativar")) {
                        setBackupEnabled(this, false);
                    } else if (acao.equals("agora")) {
                        runBackupAsync(this);
                    } else if (acao.equals("salvar")) {
                        String origem = form.getOrDefault("origem", "");
                        if (!origem.isEmpty()) setBackupSource(this, origem);
                        List<String> destinos = new ArrayList<>();
                        for (String[] volume : storageVolumes(this)) {
                            if (!volume[1].isEmpty() && !ROOT_ALL.equals(volume[1])
                                    && form.containsKey("dest_" + volume[1])) {
                                destinos.add(volume[1]);
                            }
                        }
                        setBackupDestinations(this, destinos);
                        try {
                            setBackupIntervalHours(this,
                                    Integer.parseInt(form.getOrDefault("intervalo", "24")));
                        } catch (Exception ignored) {
                        }
                    }
                    sendRedirect(out, "/backup", null);
                }
            } else if ("GET".equals(method) && "/mural".equals(path)) {
                send(out, 200, "text/html; charset=utf-8", pageHtml());
            } else if ("POST".equals(method) && "/mensagens".equals(path)) {
                Map<String, String> form = parseForm(body);
                String name = trimLimit(form.get("nome"), 60);
                String text = trimLimit(form.get("mensagem"), 500);
                if (!name.isEmpty() && !text.isEmpty()) {
                    addMessage(name, text);
                }
                sendRedirect(out, "/mural", null);
            } else if ("GET".equals(method) && "/api/mensagens".equals(path)) {
                send(out, 200, "application/json; charset=utf-8", loadMessages().toString());
            } else if ("GET".equals(method) && "/favicon.ico".equals(path)) {
                send(out, 204, "text/plain", "");
            } else {
                send(out, 404, "text/html; charset=utf-8",
                        "<!doctype html><html lang=\"pt-BR\"><meta charset=\"utf-8\">"
                                + "<title>Não encontrado</title><h1>Página não encontrada</h1>"
                                + "<p><a href=\"/\">Voltar</a></p></html>");
            }
            out.flush();
            socket.close();
        } catch (Exception ignored) {
            try {
                socket.close();
            } catch (IOException ignoredAgain) {
            }
        }
    }

    private String readHeaders(BufferedInputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int state = 0; // procura \r\n\r\n
        int b;
        while ((b = in.read()) != -1) {
            buffer.write(b);
            if (buffer.size() > 65536) break;
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = (b == '\r') ? 1 : 0;
        }
        if (buffer.size() == 0) return null;
        return buffer.toString("UTF-8");
    }

    private void drain(InputStream in, long length) {
        try {
            byte[] buffer = new byte[8192];
            long remaining = length;
            while (remaining > 0) {
                int n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (n < 0) break;
                remaining -= n;
            }
        } catch (IOException ignored) {
        }
    }

    private boolean isAuthed(Map<String, String> headers) {
        String cookie = headers.getOrDefault("cookie", "");
        return cookie.contains("sessao=" + sessionToken());
    }


    private File backupReceivedFile(String device, String relative) {
        String cleanDevice = sanitizeName(device);
        if (cleanDevice.isEmpty()) cleanDevice = "Meu Dispositivo";
        File dir = new File(new File(Environment.getExternalStorageDirectory(),
                "Backup-Recebido"), cleanDevice);
        if (relative == null || relative.isEmpty()) return dir;
        for (String segment : relative.replace("\\", "/").split("/")) {
            String clean = sanitizeName(segment);
            if (clean.isEmpty() || clean.equals(".") || clean.equals("..")) continue;
            dir = new File(dir, clean);
        }
        return dir;
    }


    private File camRoot() {
        String base = getSharedPreferences("nas", MODE_PRIVATE).getString("cam_storage", "");
        File root = (base == null || base.isEmpty())
                ? Environment.getExternalStorageDirectory() : new File(base);
        return new File(root, "MeuAndroidCam");
    }

    private String camRecordingsJson() {
        StringBuilder json = new StringBuilder("[");
        File[] dirs = camRoot().listFiles();
        boolean first = true;
        if (dirs != null) {
            for (File dir : dirs) {
                File[] files = dir.listFiles();
                if (files == null) continue;
                for (File f : files) {
                    if (!f.getName().endsWith(".mp4")) continue;
                    if (!first) json.append(",");
                    first = false;
                    json.append("{\"cam\":\"").append(dir.getName())
                            .append("\",\"storage\":\"").append(camRoot().getAbsolutePath())
                            .append("\",\"file\":\"").append(f.getName())
                            .append("\",\"start\":").append(f.lastModified() - 0)
                            .append(",\"size\":").append(f.length()).append("}");
                }
            }
        }
        return json.append("]").toString();
    }

    private void serveCamFile(OutputStream out, String rel, String range) throws Exception {
        File target = new File(camRoot(), rel);
        String canonRoot = camRoot().getCanonicalPath();
        if (!target.getCanonicalPath().startsWith(canonRoot) || !target.isFile()) {
            send(out, 404, "text/plain; charset=utf-8", "Nao encontrado");
            return;
        }
        long length = target.length();
        long start = 0, end = length - 1;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            String[] parts = range.substring(6).split("-");
            try {
                if (!parts[0].isEmpty()) start = Long.parseLong(parts[0]);
                if (parts.length > 1 && !parts[1].isEmpty()) end = Long.parseLong(parts[1]);
                partial = true;
            } catch (Exception ignored) {}
        }
        if (end >= length) end = length - 1;
        StringBuilder head = new StringBuilder();
        head.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        head.append("Content-Type: video/mp4\r\n");
        head.append("Accept-Ranges: bytes\r\n");
        head.append("Content-Length: ").append(end - start + 1).append("\r\n");
        if (partial) head.append("Content-Range: bytes ").append(start)
                .append("-").append(end).append("/").append(length).append("\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.UTF_8));
        java.io.FileInputStream fis = new java.io.FileInputStream(target);
        fis.skip(start);
        byte[] buf = new byte[65536];
        long remaining = end - start + 1;
        while (remaining > 0) {
            int n = fis.read(buf, 0, (int) Math.min(buf.length, remaining));
            if (n < 0) break;
            out.write(buf, 0, n);
            remaining -= n;
        }
        fis.close();
    }

    private void serveCamSnapshot(OutputStream out, String chText) throws Exception {
        int ch = 0;
        try { ch = Integer.parseInt(chText); } catch (Exception ignored) {}
        byte[] jpeg = null;
        for (int i = 0; i < 30 && jpeg == null; i++) {
            jpeg = CamLive.latestJpeg(this, ch);
            if (jpeg == null) Thread.sleep(200);
        }
        if (jpeg == null) {
            send(out, 502, "text/plain; charset=utf-8", "Sem imagem ainda");
            return;
        }
        String head = "HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\n"
                + "Cache-Control: no-store\r\nContent-Length: " + jpeg.length
                + "\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(jpeg);
    }

    private void serveCamLive(OutputStream out, String chText) throws Exception {
        int ch = 0;
        try { ch = Integer.parseInt(chText); } catch (Exception ignored) {}
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n"
                + "Cache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.flush();
        byte[] last = null;
        long end = System.currentTimeMillis() + 10 * 60 * 1000;
        while (System.currentTimeMillis() < end) {
            byte[] jpeg = CamLive.latestJpeg(this, ch);
            if (jpeg != null && jpeg != last) {
                last = jpeg;
                out.write(("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: "
                        + jpeg.length + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(jpeg);
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            Thread.sleep(100);
        }
    }

    private String camerasHtml() {
        return "<!doctype html><html lang='pt-BR'><head><meta charset='utf-8'>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<title>Meu Android Cam - Gravacoes</title><style>"
            + "body{font-family:sans-serif;background:#0b100c;color:#eef7ee;margin:0;padding:16px}"
            + "h1{font-size:24px}.card{background:#16201a;border-radius:16px;padding:16px;margin:14px 0}"
            + "button{background:#2ecc40;color:#fff;border:0;border-radius:12px;padding:10px 14px;margin:4px;font-size:15px}"
            + "button.alt{background:#243128}select,input{background:#243128;color:#fff;border:0;border-radius:10px;padding:10px;margin:4px}"
            + "video{width:100%;border-radius:12px;background:#000}"
            + "@media(min-width:900px){body{max-width:1100px;margin:0 auto;padding:24px}"
            + ".card{padding:24px}video{max-height:70vh}}"
            + "@media(max-width:600px){body{padding:10px}h1{font-size:20px}"
            + "button{padding:12px 10px}select,input{width:100%;box-sizing:border-box}}"
            + "#timeline{position:relative;height:54px;background:#243128;border-radius:10px;margin:12px 0;cursor:pointer}"
            + ".seg{position:absolute;top:8px;height:26px;background:#2ecc40;border-radius:5px}"
            + ".tick{position:absolute;top:38px;font-size:10px;color:#9db8a4;transform:translateX(-50%)}"
            + "#needle{position:absolute;top:0;width:3px;height:100%;background:#ff4040;display:none}"
            + ".rec{display:block;width:100%;text-align:left;background:#243128}"
            + "</style></head><body>"
            + "<h1>Meu Android Cam</h1>"
            + "<div class='card'><h2>Gravacoes</h2>"
            + "<label>Camera <select id='camSel'></select></label>"
            + "<label>Dia <input type='date' id='daySel'></label>"
            + "<div id='timeline'><div id='needle'></div></div>"
            + "<p id='storageInfo'></p>"
            + "<p id='needleInfo'>Toque na linha do tempo para escolher o horario. Os minutos fechados aparecem sozinhos enquanto grava.</p>"
            + "<video id='player' controls playsinline></video>"
            + "<div id='recList'></div></div>"
            + "<script>"
            + "let recs=[];const $=id=>document.getElementById(id);"
            + "function fmt(r){return r.file.replace('.mp4','').replace('_',' ');}"
            + "let current=null;"
            + "function play(r){current=r;$('player').src='/cam-file?f='+encodeURIComponent(r.cam+'/'+r.file);"
            + "$('player').play();$('needleInfo').textContent='Reproduzindo: '+r.cam+' '+fmt(r);}"
            + "function render(){const cam=$('camSel').value,day=$('daySel').value;"
            + "const dayRecs=recs.filter(r=>r.cam===cam&&r.file.startsWith(day));"
            + "const tl=$('timeline');tl.querySelectorAll('.seg,.tick').forEach(e=>e.remove());"
            + "for(let h=0;h<=24;h+=3){const t=document.createElement('div');t.className='tick';"
            + "t.style.left=(h/24*100)+'%';t.textContent=(h<10?'0':'')+h+'h';tl.appendChild(t);}"
            + "dayRecs.forEach(r=>{const p=r.file.split('_')[1].split('-');"
            + "const mins=+p[0]*60+ +p[1];const d=document.createElement('div');d.className='seg';"
            + "d.style.left=(mins/1440*100)+'%';d.style.width='0.6%';d.title=fmt(r);"
            + "d.onclick=e=>{e.stopPropagation();play(r);};tl.appendChild(d);});"
            + "const list=$('recList');list.innerHTML=dayRecs.length?'':'<p>Nenhuma gravacao neste dia.</p>';"
            + "dayRecs.slice().reverse().forEach(r=>{const b=document.createElement('button');"
            + "b.className='rec';b.textContent=fmt(r);b.onclick=()=>play(r);list.appendChild(b);});}"
            + "$('timeline').onclick=e=>{const rect=e.currentTarget.getBoundingClientRect();"
            + "const ratio=(e.clientX-rect.left)/rect.width;const mins=ratio*1440;"
            + "const nd=$('needle');nd.style.display='block';nd.style.left=(ratio*100)+'%';"
            + "const hh=String(Math.floor(mins/60)).padStart(2,'0'),mm=String(Math.floor(mins%60)).padStart(2,'0');"
            + "$('needleInfo').textContent='Agulha: '+hh+':'+mm;"
            + "const cam=$('camSel').value,day=$('daySel').value;let best=null,bd=1e9;"
            + "recs.filter(r=>r.cam===cam&&r.file.startsWith(day)).forEach(r=>{"
            + "const p=r.file.split('_')[1].split('-');const m=+p[0]*60+ +p[1];"
            + "if(Math.abs(m-mins)<bd){bd=Math.abs(m-mins);best=r;}});"
            + "if(best&&bd<=10)play(best);};"
            + "function ready(data){const byCam={};data.forEach(r=>{"
            + "(byCam[r.cam]=byCam[r.cam]||[]).push(r);});let out=[];"
            + "Object.values(byCam).forEach(list=>{list.sort((a,b)=>a.file<b.file?-1:1);"
            + "out=out.concat(list.slice(0,Math.max(0,list.length-3)));});return out;}"
            + "fetch('/cam-recordings').then(r=>r.json()).then(data=>{recs=ready(data);"
            + "if(recs.length)$('storageInfo').textContent='Armazenamento: '+recs[0].storage;"
            + "const cams=[...new Set(recs.map(r=>r.cam))];"
            + "$('camSel').innerHTML=cams.map(c=>'<option>'+c+'</option>').join('')||'<option>Sem cameras</option>';"
            + "const today=new Date().toISOString().slice(0,10);$('daySel').value=today;"
            + "if(recs.length&&!recs.some(r=>r.file.startsWith(today)))"
            + "$('daySel').value=recs[recs.length-1].file.slice(0,10);"
            + "render();});"
            + "$('player').onended=()=>{if(!current)return;"
            + "const sorted=recs.filter(r=>r.cam===current.cam)"
            + ".sort((a,b)=>a.file<b.file?-1:1);"
            + "const idx=sorted.findIndex(r=>r.file===current.file);"
            + "if(idx>=0&&idx+1<sorted.length)play(sorted[idx+1]);"
            + "else setTimeout(()=>{fetch('/cam-recordings').then(r=>r.json())"
            + ".then(d=>{recs=ready(d);const s2=recs.filter(r=>r.cam===current.cam)"
            + ".sort((a,b)=>a.file<b.file?-1:1);"
            + "const i2=s2.findIndex(r=>r.file===current.file);"
            + "if(i2>=0&&i2+1<s2.length)play(s2[i2+1]);});},5000);};"
            + "$('camSel').onchange=render;$('daySel').onchange=render;"
            + "setInterval(()=>{fetch('/cam-recordings').then(r=>r.json()).then(d=>{recs=ready(d);render();});},30000);"
            + "</script></body></html>";
    }

    private void handleBackupReceive(BufferedInputStream in, OutputStream out,
                                     Map<String, String> query, long contentLength)
            throws IOException {
        File target = backupReceivedFile(query.getOrDefault("dispositivo", ""),
                query.getOrDefault("caminho", ""));
        if (target == null || target.isDirectory()) {
            drain(in, contentLength);
            send(out, 400, "text/plain; charset=utf-8", "Destino inválido");
            return;
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        FileOutputStream fos = new FileOutputStream(target);
        byte[] buffer = new byte[65536];
        long remaining = contentLength;
        while (remaining > 0) {
            int n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (n < 0) break;
            fos.write(buffer, 0, n);
            remaining -= n;
        }
        fos.flush();
        fos.close();
        try {
            long modified = Long.parseLong(query.getOrDefault("modificado", "0"));
            if (modified > 0) target.setLastModified(modified);
        } catch (Exception ignored) {
        }
        send(out, 200, "text/plain; charset=utf-8", "OK");
    }

    private void handleUpload(BufferedInputStream in, OutputStream out,
                              Map<String, String> query, long contentLength) throws IOException {
        String dirPath = query.getOrDefault("path", "");
        String name = sanitizeName(query.getOrDefault("nome", ""));
        File dir = resolve(dirPath);
        if (dir == null || !dir.isDirectory() || name.isEmpty()) {
            drain(in, contentLength);
            send(out, 400, "text/plain; charset=utf-8", "Pasta ou nome inválido");
            return;
        }
        File target = new File(dir, name);
        int counter = 1;
        while (target.exists()) {
            String base = name;
            String ext = "";
            int dot = name.lastIndexOf('.');
            if (dot > 0) {
                base = name.substring(0, dot);
                ext = name.substring(dot);
            }
            target = new File(dir, base + " (" + counter + ")" + ext);
            counter++;
        }
        FileOutputStream fos = new FileOutputStream(target);
        byte[] buffer = new byte[65536];
        long remaining = contentLength;
        while (remaining > 0) {
            int n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (n < 0) break;
            fos.write(buffer, 0, n);
            remaining -= n;
        }
        fos.flush();
        fos.close();
        checkBackupControlFile(name);
        send(out, 200, "text/plain; charset=utf-8", "OK: " + target.getName());
    }

    // ---------- Arquivos ----------
    private File resolve(String relative) {
        try {
            String clean = relative == null ? "" : relative.replace("\\", "/");
            while (clean.startsWith("/")) clean = clean.substring(1);
            if (isProtectedRel(clean)) return null;
            if (isAllMode()) {
                if (clean.isEmpty()) {
                    return Environment.getExternalStorageDirectory().getCanonicalFile();
                }
                int slash = clean.indexOf('/');
                String label = slash < 0 ? clean : clean.substring(0, slash);
                String rest = slash < 0 ? "" : clean.substring(slash + 1);
                for (String[] volume : volumeEntries()) {
                    if (volume[0].equals(label)) {
                        File base = new File(volume[1]).getCanonicalFile();
                        File target = rest.isEmpty() ? base
                                : new File(base, rest).getCanonicalFile();
                        if (!target.getPath().equals(base.getPath())
                                && !target.getPath().startsWith(base.getPath() + File.separator)) {
                            return null;
                        }
                        return target;
                    }
                }
                return null;
            }
            File root = rootDir().getCanonicalFile();
            File target = clean.isEmpty() ? root : new File(root, clean).getCanonicalFile();
            if (!target.getPath().equals(root.getPath())
                    && !target.getPath().startsWith(root.getPath() + File.separator)) {
                return null;
            }
            return target;
        } catch (IOException e) {
            return null;
        }
    }

    private String relativePath(File file) {
        try {
            String root = rootDir().getCanonicalPath();
            String path = file.getCanonicalPath();
            if (path.equals(root)) return "";
            if (path.startsWith(root + File.separator)) {
                return path.substring(root.length() + 1).replace(File.separator, "/");
            }
        } catch (IOException ignored) {
        }
        return "";
    }

    private String parentPath(String path) {
        if (path == null) return "";
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(0, slash) : "";
    }

    private String sanitizeName(String name) {
        if (name == null) return "";
        String clean = name.replace("/", "").replace("\\", "").trim();
        if (clean.equals(".") || clean.equals("..")) return "";
        return clean.length() > 180 ? clean.substring(0, 180) : clean;
    }

    private boolean deleteRecursive(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursive(child);
            }
        }
        return file.delete();
    }

    private void serveFile(OutputStream out, String relative, boolean download, String range)
            throws IOException {
        serveFile(out, relative, download, range, false);
    }

    private void serveFile(OutputStream out, String relative, boolean download, String range,
                           boolean headOnly) throws IOException {
        File file = resolve(relative);
        if (file == null || !file.isFile()) {
            send(out, 404, "text/html; charset=utf-8", "<h1>Arquivo não encontrado</h1>");
            return;
        }
        long length = file.length();
        long start = 0;
        long end = length - 1;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            try {
                String spec = range.substring(6).trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    String s = spec.substring(0, dash).trim();
                    String e = spec.substring(dash + 1).trim();
                    if (!s.isEmpty()) start = Long.parseLong(s);
                    if (!e.isEmpty()) end = Long.parseLong(e);
                    if (start < 0) start = 0;
                    if (end >= length) end = length - 1;
                    partial = start <= end && length > 0;
                }
            } catch (Exception ignored) {
                partial = false;
                start = 0;
                end = length - 1;
            }
        }
        long count = length == 0 ? 0 : (end - start + 1);
        StringBuilder headers = new StringBuilder();
        headers.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        headers.append("Content-Type: ").append(mimeType(file.getName())).append("\r\n");
        headers.append("Content-Length: ").append(count).append("\r\n");
        headers.append("Accept-Ranges: bytes\r\n");
        if (partial) {
            headers.append("Content-Range: bytes ").append(start).append("-")
                    .append(end).append("/").append(length).append("\r\n");
        }
        if (download) {
            headers.append("Content-Disposition: attachment; filename*=UTF-8''")
                    .append(urlEncode(file.getName())).append("\r\n");
        }
        headers.append("Connection: close\r\n\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
        if (headOnly) return;

        FileInputStream fis = new FileInputStream(file);
        long skipped = 0;
        while (skipped < start) {
            long n = fis.skip(start - skipped);
            if (n <= 0) break;
            skipped += n;
        }
        byte[] buffer = new byte[65536];
        long remaining = count;
        while (remaining > 0) {
            int n = fis.read(buffer, 0, (int) Math.min(buffer.length, remaining));
            if (n < 0) break;
            out.write(buffer, 0, n);
            remaining -= n;
        }
        fis.close();
    }

    private void serveZip(OutputStream out, String relative) throws IOException {
        File dir = resolve(relative);
        if (dir == null || !dir.isDirectory()) {
            send(out, 404, "text/html; charset=utf-8", "<h1>Pasta não encontrada</h1>");
            return;
        }
        String zipName = (dir.getName().isEmpty() ? "MeuAndroidNAS" : dir.getName()) + ".zip";
        String headers = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: application/zip\r\n"
                + "Content-Disposition: attachment; filename*=UTF-8''" + urlEncode(zipName) + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        ZipOutputStream zip = new ZipOutputStream(out);
        addToZip(zip, dir, dir.getName(), relative == null ? "" : relative);
        zip.finish();
        zip.flush();
    }

    private void addToZip(ZipOutputStream zip, File file, String entryName, String rel) throws IOException {
        if (isProtectedRel(rel)) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null || children.length == 0) {
                zip.putNextEntry(new ZipEntry(entryName + "/"));
                zip.closeEntry();
                return;
            }
            for (File child : children) {
                addToZip(zip, child, entryName + "/" + child.getName(), rel.isEmpty() ? child.getName() : rel + "/" + child.getName());
            }
        } else {
            zip.putNextEntry(new ZipEntry(entryName));
            FileInputStream fis = new FileInputStream(file);
            byte[] buffer = new byte[65536];
            int n;
            while ((n = fis.read(buffer)) > 0) {
                zip.write(buffer, 0, n);
            }
            fis.close();
            zip.closeEntry();
        }
    }

    private String mimeType(String name) {
        String lower = name.toLowerCase(Locale.US);
        if (lower.endsWith(".html")) return "text/html; charset=utf-8";
        if (lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".log")) return "text/plain; charset=utf-8";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".ogg")) return "audio/ogg";
        if (lower.endsWith(".wav")) return "audio/wav";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".apk")) return "application/vnd.android.package-archive";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        return "application/octet-stream";
    }

    private String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        String[] units = {"KB", "MB", "GB", "TB"};
        double value = bytes;
        int unit = -1;
        while (value >= 1024 && unit < units.length - 1) {
            value /= 1024;
            unit++;
        }
        return String.format(Locale.forLanguageTag("pt-BR"), "%.1f %s", value, units[unit]);
    }

    private String iconFor(File file) {
        if (file.isDirectory()) return "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M3,5 Q3,3 5,3 L10,3 L12,5 L19,5 Q21,5 21,7 L21,17 Q21,19 19,19 L5,19 Q3,19 3,17 Z\"/></svg>";
        String lower = file.getName().toLowerCase(Locale.US);
        if (lower.matches(".*\\.(jpg|jpeg|png|gif|webp|bmp)$")) return "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M4,4 L20,4 Q21,4 21,5 L21,19 Q21,20 20,20 L4,20 Q3,20 3,19 L3,5 Q3,4 4,4 Z\"/><path fill=\"#FFFFFF\" d=\"M8.5,7 A1.8,1.8 0 1,0 8.5,10.6 A1.8,1.8 0 1,0 8.5,7 Z M5,18 L10,12 L13,15 L15.5,12.5 L19,18 Z\"/></svg>";
        if (lower.matches(".*\\.(mp4|mkv|webm|avi|mov)$")) return "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M4,5 L16,5 Q17,5 17,6 L17,18 Q17,19 16,19 L4,19 Q3,19 3,18 L3,6 Q3,5 4,5 Z M18,10.5 L22,8 L22,16 L18,13.5 Z\"/></svg>";
        if (lower.matches(".*\\.(mp3|ogg|wav|flac|m4a)$")) return "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M15,3 L21,5 L21,8 L15,6 Z M15,3 L15,16.5 A3.5,3 0 1,1 11.5,13.5 A3.5,3 0 0,1 15,16.5 Z\"/></svg>";
        if (lower.endsWith(".pdf")) return "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M7,2 L15,2 L19,6 L19,21 Q19,22 18,22 L7,22 Q6,22 6,21 L6,3 Q6,2 7,2 Z\"/><path fill=\"#FFFFFF\" d=\"M14,3 L14,7 L18,7 Z M9,12 L16,12 L16,14 L9,14 Z M9,16 L16,16 L16,18 L9,18 Z\"/></svg>";
        if (lower.matches(".*\\.(zip|rar|7z|tar|gz)$")) return "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M6,2 L18,2 Q19,2 19,3 L19,21 Q19,22 18,22 L6,22 Q5,22 5,21 L5,3 Q5,2 6,2 Z\"/><path fill=\"#FFFFFF\" d=\"M11,4 L13,4 L13,6 L11,6 Z M11,7 L13,7 L13,9 L11,9 Z M11,10 L13,10 L13,12 L11,12 Z\"/></svg>";
        if (lower.endsWith(".apk")) return "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M7,8 L17,8 Q18,8 18,9 L18,17 Q18,18 17,18 L7,18 Q6,18 6,17 L6,9 Q6,8 7,8 Z M9,5 L6,2.5 L7.5,1.5 L10,4.5 Z M15,5 L18,2.5 L16.5,1.5 L14,4.5 Z\"/><path fill=\"#FFFFFF\" d=\"M9.5,11 A1.3,1.3 0 1,0 9.5,13.6 A1.3,1.3 0 1,0 9.5,11 Z M14.5,11 A1.3,1.3 0 1,0 14.5,13.6 A1.3,1.3 0 1,0 14.5,11 Z\"/></svg>";
        if (lower.matches(".*\\.(doc|docx|txt|md|odt)$")) return "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M7,2 L15,2 L19,6 L19,21 Q19,22 18,22 L7,22 Q6,22 6,21 L6,3 Q6,2 7,2 Z\"/><path fill=\"#FFFFFF\" d=\"M14,3 L14,7 L18,7 Z M9,12 L16,12 L16,14 L9,14 Z M9,16 L16,16 L16,18 L9,18 Z\"/></svg>";
        return "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M7,2 L15,2 L19,6 L19,21 Q19,22 18,22 L7,22 Q6,22 6,21 L6,3 Q6,2 7,2 Z\"/></svg>";
    }

    // ---------- WebDAV (Explorador de Arquivos do Windows) ----------
    private boolean davAuthed(Map<String, String> headers) {
        String auth = headers.getOrDefault("authorization", "");
        if (!auth.toLowerCase(Locale.US).startsWith("basic ")) return false;
        try {
            String decoded = new String(android.util.Base64.decode(
                    auth.substring(6).trim(), android.util.Base64.DEFAULT), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            if (colon < 0) return false;
            String password = decoded.substring(colon + 1);
            if (pin(this).equals(password)) return true;
            String folder = folderForPassword(password);
            if (folder != null) {
                UNLOCKED.get().add(folder);
                return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    private void handleDav(BufferedInputStream in, OutputStream out, String method,
                           String path, Map<String, String> headers, long contentLength)
            throws IOException {
        if (!davAuthed(headers)) {
            drain(in, contentLength);
            String resp = "HTTP/1.1 401 Unauthorized\r\n"
                    + "WWW-Authenticate: Basic realm=\"Meu Android NAS\"\r\n"
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            return;
        }
        String rel = path.equals("/dav") ? "" : path.substring(5);
        try {
            rel = URLDecoder.decode(rel, "UTF-8");
        } catch (Exception ignored) {
        }
        while (rel.startsWith("/")) rel = rel.substring(1);
        File target = resolve(rel);

        if ("OPTIONS".equals(method)) {
            drain(in, contentLength);
            String resp = "HTTP/1.1 200 OK\r\n"
                    + "DAV: 1, 2\r\n"
                    + "Allow: OPTIONS, PROPFIND, GET, HEAD, PUT, DELETE, MKCOL, MOVE\r\n"
                    + "Content-Length: 0\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
        } else if ("PROPFIND".equals(method)) {
            drain(in, contentLength);
            if (target == null || !target.exists()) {
                send(out, 404, "text/plain; charset=utf-8", "Não encontrado");
                return;
            }
            int depth = "0".equals(headers.getOrDefault("depth", "1")) ? 0 : 1;
            StringBuilder xml = new StringBuilder();
            xml.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
                    .append("<D:multistatus xmlns:D=\"DAV:\">");
            appendDavEntry(xml, target, rel);
            if (depth == 1 && isAllMode() && rel.isEmpty()) {
                for (String[] volume : volumeEntries()) {
                    appendDavEntry(xml, new File(volume[1]), volume[0]);
                }
            } else if (depth == 1 && target.isDirectory()) {
                File[] children = target.listFiles();
                if (children != null) {
                    Arrays.sort(children, new Comparator<File>() {
                        @Override
                        public int compare(File a, File b) {
                            return a.getName().compareToIgnoreCase(b.getName());
                        }
                    });
                    for (File child : children) {
                        String childRel = rel.isEmpty() ? child.getName() : rel + "/" + child.getName();
                        appendDavEntry(xml, child, childRel);
                    }
                }
            }
            xml.append("</D:multistatus>");
            byte[] bytes = xml.toString().getBytes(StandardCharsets.UTF_8);
            String resp = "HTTP/1.1 207 Multi-Status\r\n"
                    + "Content-Type: application/xml; charset=utf-8\r\n"
                    + "Content-Length: " + bytes.length + "\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
            out.write(bytes);
        } else if ("GET".equals(method) || "HEAD".equals(method)) {
            drain(in, contentLength);
            if (target != null && target.isDirectory()) {
                sendRedirect(out, "/arquivos?path=" + urlEncode(rel), null);
            } else {
                serveFile(out, rel, false, headers.get("range"), "HEAD".equals(method));
            }
        } else if ("PUT".equals(method)) {
            if (target == null || target.isDirectory()) {
                drain(in, contentLength);
                send(out, 409, "text/plain; charset=utf-8", "Destino inválido");
                return;
            }
            boolean existed = target.exists();
            File parent = target.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileOutputStream fos = new FileOutputStream(target);
            byte[] buffer = new byte[65536];
            long remaining = contentLength;
            while (remaining > 0) {
                int n = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (n < 0) break;
                fos.write(buffer, 0, n);
                remaining -= n;
            }
            fos.flush();
            fos.close();
            checkBackupControlFile(target.getName());
            String resp = "HTTP/1.1 " + (existed ? "204 No Content" : "201 Created")
                    + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.UTF_8));
        } else if ("DELETE".equals(method)) {
            drain(in, contentLength);
            if (target == null || !target.exists() || rel.isEmpty()) {
                send(out, 404, "text/plain; charset=utf-8", "Não encontrado");
            } else {
                deleteRecursive(target);
                String resp = "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.UTF_8));
            }
        } else if ("MKCOL".equals(method)) {
            drain(in, contentLength);
            if (target == null) {
                send(out, 409, "text/plain; charset=utf-8", "Destino inválido");
            } else if (target.exists()) {
                send(out, 405, "text/plain; charset=utf-8", "Já existe");
            } else {
                target.mkdirs();
                String resp = "HTTP/1.1 201 Created\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.UTF_8));
            }
        } else if ("MOVE".equals(method)) {
            drain(in, contentLength);
            String destination = headers.getOrDefault("destination", "");
            int davIndex = destination.indexOf("/dav");
            String destRel = davIndex >= 0 ? destination.substring(davIndex + 4) : "";
            try {
                destRel = URLDecoder.decode(destRel, "UTF-8");
            } catch (Exception ignored) {
            }
            while (destRel.startsWith("/")) destRel = destRel.substring(1);
            File dest = resolve(destRel);
            if (target == null || !target.exists() || dest == null || destRel.isEmpty()) {
                send(out, 409, "text/plain; charset=utf-8", "Origem ou destino inválido");
            } else {
                boolean existed = dest.exists();
                if (existed) deleteRecursive(dest);
                File parent = dest.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                boolean ok = target.renameTo(dest);
                String resp = "HTTP/1.1 " + (ok ? (existed ? "204 No Content" : "201 Created")
                        : "500 Internal Server Error")
                        + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.UTF_8));
            }
        } else {
            drain(in, contentLength);
            send(out, 405, "text/plain; charset=utf-8", "Método não suportado");
        }
    }

    private void appendDavEntry(StringBuilder xml, File file, String rel) {
        String href = "/dav" + (rel.isEmpty() ? "/" : "/" + encodePath(rel)
                + (file.isDirectory() ? "/" : ""));
        String name = rel.isEmpty() ? "Meu Android NAS" : file.getName();
        SimpleDateFormat httpDate = new SimpleDateFormat(
                "EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        httpDate.setTimeZone(java.util.TimeZone.getTimeZone("GMT"));
        xml.append("<D:response><D:href>").append(escapeXml(href)).append("</D:href>")
                .append("<D:propstat><D:prop>")
                .append("<D:displayname>").append(escapeXml(name)).append("</D:displayname>");
        if (file.isDirectory()) {
            xml.append("<D:resourcetype><D:collection/></D:resourcetype>");
        } else {
            xml.append("<D:resourcetype/>")
                    .append("<D:getcontentlength>").append(file.length()).append("</D:getcontentlength>")
                    .append("<D:getcontenttype>").append(escapeXml(mimeType(file.getName())))
                    .append("</D:getcontenttype>");
        }
        xml.append("<D:getlastmodified>").append(httpDate.format(new Date(file.lastModified())))
                .append("</D:getlastmodified>")
                .append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>");
    }

    private String encodePath(String rel) {
        String[] segments = rel.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) sb.append("/");
            sb.append(urlEncode(segments[i]));
        }
        return sb.toString();
    }

    private String escapeXml(String value) {
        return escapeHtml(value);
    }

    // ---------- Páginas ----------
    // ---------- Páginas ----------
    private static final String[] PALETTE = {
            "#FFFFFF", "#E7E4FB", "#DCEBFD", "#FDEBD3",
            "#DDF3E4", "#FDE3EC", "#E0F2F1", "#FFF3C4"
    };

    private String folderColor(String path) {
        try {
            String raw = getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE)
                    .getString("cores", "{}");
            JSONObject cores = new JSONObject(raw == null ? "{}" : raw);
            String cor = cores.optString(path, "");
            for (String c : PALETTE) {
                if (c.equalsIgnoreCase(cor)) return c;
            }
        } catch (Exception ignored) {
        }
        return "#FFFFFF";
    }

    private void saveFolderColor(String path, String color) {
        boolean valid = false;
        for (String c : PALETTE) {
            if (c.equalsIgnoreCase(color)) valid = true;
        }
        if (!valid) return;
        try {
            SharedPreferences prefs = getSharedPreferences(NAS_PREFS, Context.MODE_PRIVATE);
            JSONObject cores = new JSONObject(prefs.getString("cores", "{}"));
            cores.put(path, color.toUpperCase(Locale.US));
            prefs.edit().putString("cores", cores.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private String style() {
        return "*{box-sizing:border-box}body{margin:0;font-family:system-ui,-apple-system,sans-serif;background:#EEF0F6;color:#181C28}"
                + "a{color:#3B5BDB;text-decoration:none}a:hover{text-decoration:underline}"
                + ".layout{display:flex;gap:20px;max-width:1280px;margin:0 auto;padding:20px;align-items:flex-start}"
                + "aside{width:232px;flex:0 0 232px;background:#fff;border-radius:20px;padding:22px 18px;position:sticky;top:20px;box-shadow:0 2px 14px rgba(20,24,40,.06)}"
                + ".logo{font-size:19px;font-weight:800;margin-bottom:22px;display:flex;align-items:center;gap:10px}"
                + ".logo img{width:38px;height:38px;border-radius:10px}"
                + ".grade-arquivos{display:grid;grid-template-columns:repeat(auto-fill,minmax(190px,1fr));gap:16px}"
                + ".arquivo{background:#fff;border-radius:18px;overflow:hidden;box-shadow:0 2px 10px rgba(20,24,40,.05);display:flex;flex-direction:column}"
                + ".previa{height:130px;background:#F1F3F9;display:flex;align-items:center;justify-content:center;font-size:44px;overflow:hidden}"
                + ".previa img,.previa video{width:100%;height:100%;object-fit:cover;display:block}"
                + ".arquivo .info{padding:12px 14px;display:flex;flex-direction:column;gap:4px;flex:1}"
                + "@media (max-width:760px){.grade-arquivos{grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:12px}.previa{height:104px}}"
                + ".nav a{display:block;padding:10px 12px;border-radius:12px;color:#333A4D;font-weight:600;margin-bottom:4px}"
                + ".nav a.ativo{background:#EEF2FF;color:#181C28}"
                + ".nav a:hover{background:#F3F5FB;text-decoration:none}"
                + ".lado-meta{color:#7A8499;font-size:13px;line-height:1.55;margin-top:20px}"
                + "main{flex:1;min-width:0}"
                + "h1{font-size:clamp(26px,4vw,36px);margin:4px 0 6px}"
                + "h2{font-size:20px;margin:28px 0 12px}h2 .qtd{color:#7A8499;font-weight:600;font-size:15px}"
                + ".meta{color:#7A8499;line-height:1.55}.erro{color:#C2410C;font-weight:700}"
                + ".busca{width:100%;border:1px solid #DFE3EE;border-radius:14px;background:#fff;padding:13px 16px;font:inherit;margin:14px 0 4px}"
                + ".trilha{margin:12px 0;font-size:16px;overflow-wrap:anywhere}"
                + ".cartao{background:#fff;border-radius:20px;padding:20px;margin-top:16px;box-shadow:0 2px 14px rgba(20,24,40,.06)}"
                + "label{display:block;font-weight:700;margin-bottom:8px}"
                + "input,textarea{width:100%;border:1px solid #DFE3EE;border-radius:12px;background:#F8F9FC;color:#181C28;padding:12px 14px;font:inherit;margin-bottom:14px}"
                + "textarea{min-height:110px;resize:vertical}"
                + "button,.botao{border:0;border-radius:12px;padding:10px 15px;background:#3B5BDB;color:#fff;font:inherit;font-weight:700;cursor:pointer;display:inline-block;font-size:14px}"
                + ".botao.secundario,button.secundario{background:#EDF0F7;color:#333A4D}"
                + ".botao.perigo,button.perigo{background:#FDECEC;color:#B42318}"
                + ".grade{display:grid;grid-template-columns:repeat(auto-fill,minmax(220px,1fr));gap:16px}"
                + ".pasta{border-radius:6px 20px 20px 20px;padding:20px;position:relative;min-height:150px;display:flex;flex-direction:column}"
                + ".pasta:before{content:'';position:absolute;top:-12px;left:0;width:46%;height:14px;background:inherit;border-radius:12px 16px 0 0;filter:brightness(.97)}"
                + ".pasta .nome{font-weight:700;font-size:17px;overflow-wrap:anywhere;color:#181C28}"
                + ".pasta .itens{color:#5F6B82;font-size:14px;margin-top:auto;padding-top:14px}"
                + ".acoes{display:flex;gap:8px;flex-wrap:wrap;margin-top:12px}.acoes form{margin:0}"
                + ".acoes .botao,.acoes button{padding:8px 11px;font-size:13px}"
                + ".cores{display:flex;gap:6px;margin-top:12px}.cores form{margin:0}"
                + ".cor{width:22px;height:22px;border-radius:50%;border:2px solid rgba(0,0,0,.12);padding:0;cursor:pointer}"
                + ".linha{display:flex;align-items:center;gap:12px;background:#fff;border-radius:16px;padding:14px 16px;margin-bottom:10px;box-shadow:0 2px 10px rgba(20,24,40,.05)}"
                + ".linha .nome{flex:1;min-width:0;overflow-wrap:anywhere;font-weight:600}"
                + ".barra{height:12px;background:#E4E8F2;border-radius:999px;overflow:hidden;margin-top:10px;display:none}"
                + ".barra>div{height:100%;width:0;background:#3B5BDB;transition:width .2s}"
                + ".centro{max-width:440px;margin:8vh auto;padding:0 16px}"
                + "@media (max-width:760px){.layout{flex-direction:column;padding:14px;gap:14px}"
                + "aside{width:100%;flex:none;position:static;padding:16px}.logo{margin-bottom:10px}"
                + ".nav{display:flex;gap:8px}.nav a{flex:1;text-align:center}.lado-meta{display:none}.lado-meta.bateria{display:block;margin-top:10px}"
                + ".grade{grid-template-columns:repeat(auto-fill,minmax(152px,1fr));gap:12px}"
                + ".linha{flex-wrap:wrap}}";
    }

    private String layoutStart(String title, String active) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>").append(escapeHtml(title)).append(" · Meu Android NAS</title>")
                .append("<style>").append(style()).append("</style></head><body>")
                .append("<div class=\"layout\"><aside>")
                .append("<div class=\"logo\"><img src=\"/icone.png\" alt=\"\">Meu Android NAS</div>")
                .append("<nav class=\"nav\">")
                .append("<a href=\"/arquivos\"").append("arquivos".equals(active) ? " class=\"ativo\"" : "")
                .append("><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M3,5 Q3,3 5,3 L10,3 L12,5 L19,5 Q21,5 21,7 L21,17 Q21,19 19,19 L5,19 Q3,19 3,17 Z\"/></svg> Arquivos</a>")
                .append("<a href=\"/mural\"").append("mural".equals(active) ? " class=\"ativo\"" : "")
                .append("><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M4,3 L20,3 Q21,3 21,4 L21,15 Q21,16 20,16 L10,16 L5,21 L5,16 L4,16 Q3,16 3,15 L3,4 Q3,3 4,3 Z\"/></svg> Mural</a>")
                .append("<a href=\"/backup\"").append("backup".equals(active) ? " class=\"ativo\"" : "")
                .append("><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M12,2 L20,5 L20,11 Q20,18 12,22 Q4,18 4,11 L4,5 Z\"/><path fill=\"#FFFFFF\" d=\"M10.5,15.5 L7,12 L8.4,10.6 L10.5,12.7 L15.6,7.6 L17,9 Z\"/></svg> Backup</a>")
                .append("<a href=\"/cameras\">")
                .append("><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M4,7 L14,7 L14,10 L20,7 L20,17 L14,14 L14,17 L4,17 Z\"/></svg> Camera Viewer</a></nav>");
        try {
            StatFs stat = new StatFs(rootDir().getPath());
            long total = stat.getTotalBytes();
            long free = stat.getAvailableBytes();
            sb.append("<p class=\"lado-meta\">Armazenamento do Dispositivo Android<br>")
                    .append(formatSize(total - free)).append(" usados de ").append(formatSize(total))
                    .append("<br>").append(formatSize(free)).append(" livres</p>");
        } catch (Exception ignored) {
        }
        sb.append(batteryHtml());
        sb.append("<p class=\"lado-meta\">By @thianmatos</p></aside><main>");
        return sb.toString();
    }

    private String layoutEnd() {
        return "</main></div></body></html>";
    }

    private String batteryHtml() {
        try {
            Intent battery = registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery == null) return "";
            int level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
            int status = battery.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
            if (level < 0 || scale <= 0) return "";
            int percent = Math.round(level * 100f / scale);
            boolean charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                    || status == android.os.BatteryManager.BATTERY_STATUS_FULL;
            String barColor = percent <= 20 && !charging ? "#D97706" : "#43C93F";
            return "<p class=\"lado-meta bateria\">"
                    + (charging ? "<svg width=\"13\" height=\"22\" viewBox=\"0 0 24 24\" style=\"vertical-align:-5px\"><path fill=\"#2ECC40\" d=\"M10,2 L14,2 L14,4 L16,4 Q17,4 17,5 L17,20 Q17,21 16,21 L8,21 Q7,21 7,20 L7,5 Q7,4 8,4 L10,4 Z\"/></svg> " : "<svg width=\"13\" height=\"22\" viewBox=\"0 0 24 24\" style=\"vertical-align:-5px\"><path fill=\"#2ECC40\" d=\"M10,2 L14,2 L14,4 L16,4 Q17,4 17,5 L17,20 Q17,21 16,21 L8,21 Q7,21 7,20 L7,5 Q7,4 8,4 L10,4 Z\"/></svg> ")
                    + "Bateria do Dispositivo Android<br><strong>" + percent + "%</strong>"
                    + (charging ? " · carregando" : "")
                    + "<span style=\"display:block;height:8px;background:#E4E8F2;border-radius:999px;"
                    + "overflow:hidden;margin-top:6px\"><span style=\"display:block;height:100%;width:"
                    + percent + "%;background:" + barColor + "\"></span></span></p>";
        } catch (Exception e) {
            return "";
        }
    }


    private String backupHtml() {
        boolean enabled = backupEnabled(this);
        String source = backupSource(this);
        List<String> destinations = backupDestinations(this);
        StringBuilder sb = new StringBuilder();
        sb.append(layoutStart("Backup", "backup"));
        sb.append("<h1><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M12,2 L20,5 L20,11 Q20,18 12,22 Q4,18 4,11 L4,5 Z\"/><path fill=\"#FFFFFF\" d=\"M10.5,15.5 L7,12 L8.4,10.6 L10.5,12.7 L15.6,7.6 L17,9 Z\"/></svg> Backup automático</h1>");
        sb.append("<p class=\"meta\">Copia a pasta de origem para um ou mais armazenamentos ")
                .append("(pendrive, cartão SD, HD externo), só os arquivos novos ou alterados, ")
                .append("sem apagar nada dos destinos.</p>");
        sb.append("<div class=\"cartao\"><p><strong>Status:</strong> ")
                .append(enabled ? "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M12,2 A10,10 0 1,0 12,22 A10,10 0 1,0 12,2 Z\"/><path fill=\"#FFFFFF\" d=\"M10.5,15.5 L7,12 L8.4,10.6 L10.5,12.7 L15.6,7.6 L17,9 Z\"/></svg> ativado" : "<svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M12,2 A10,10 0 1,0 12,22 A10,10 0 1,0 12,2 Z\"/><path fill=\"#FFFFFF\" d=\"M9,8 L11,8 L11,16 L9,16 Z M13,8 L15,8 L15,16 L13,16 Z\"/></svg> desativado")
                .append("<br><span class=\"meta\">").append(escapeHtml(backupStatus(this)))
                .append("</span></p><div class=\"acoes\">");
        if (enabled) {
            sb.append("<form method=\"post\" action=\"/backup\">")
                    .append("<input type=\"hidden\" name=\"acao\" value=\"desativar\">")
                    .append("<button class=\"perigo\" type=\"submit\">Desativar backup</button></form>");
        } else {
            sb.append("<form method=\"post\" action=\"/backup\">")
                    .append("<input type=\"hidden\" name=\"acao\" value=\"ativar\">")
                    .append("<button type=\"submit\">Ativar backup</button></form>");
        }
        sb.append("<form method=\"post\" action=\"/backup\">")
                .append("<input type=\"hidden\" name=\"acao\" value=\"agora\">")
                .append("<button class=\"secundario\" type=\"submit\">Fazer backup agora</button></form>");
        sb.append("</div></div>");

        sb.append("<div class=\"cartao\"><form method=\"post\" action=\"/backup\">")
                .append("<input type=\"hidden\" name=\"acao\" value=\"salvar\">")
                .append("<label>Pasta de origem</label>")
                .append("<select name=\"origem\" style=\"width:100%;border:1px solid #DFE3EE;")
                .append("border-radius:12px;background:#F8F9FC;padding:12px 14px;font:inherit;margin-bottom:14px\">");
        File internal = Environment.getExternalStorageDirectory();
        List<String[]> sources = new ArrayList<>();
        sources.add(new String[]{"Armazenamento do Dispositivo Android (tudo)", internal.getAbsolutePath()});
        File[] children = internal.listFiles();
        if (children != null) {
            Arrays.sort(children, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            for (File child : children) {
                if (child.isDirectory() && !child.getName().startsWith(".")) {
                    sources.add(new String[]{child.getName(), child.getAbsolutePath()});
                }
            }
        }
        for (String[] option : sources) {
            sb.append("<option value=\"").append(escapeHtml(option[1])).append("\"")
                    .append(option[1].equals(source) ? " selected" : "")
                    .append(">").append(escapeHtml(option[0])).append("</option>");
        }
        sb.append("</select><label>Destinos (pode marcar vários)</label>");
        boolean anyVolume = false;
        for (String[] volume : storageVolumes(this)) {
            if (volume[1].isEmpty() || ROOT_ALL.equals(volume[1])) continue;
            anyVolume = true;
            sb.append("<label style=\"font-weight:600\"><input type=\"checkbox\" style=\"width:auto\" name=\"dest_")
                    .append(escapeHtml(volume[1])).append("\"")
                    .append(destinations.contains(volume[1]) ? " checked" : "")
                    .append("> ").append(escapeHtml(volume[0])).append("</label>");
        }
        if (!anyVolume) {
            sb.append("<p class=\"meta\">Nenhum armazenamento removível conectado agora. ")
                    .append("Conecte um pendrive, cartão SD ou HD (pode ser por hub USB) ")
                    .append("e ele aparece aqui automaticamente.</p>");
        }
        sb.append("<label>Repetir a cada (horas)</label>")
                .append("<input name=\"intervalo\" type=\"number\" min=\"1\" value=\"")
                .append(backupIntervalHours(this)).append("\">")
                .append("<button type=\"submit\">Salvar</button></form></div>");
        sb.append("<div class=\"cartao\"><h2 style=\"margin-top:0\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M8,2 L16,2 Q17,2 17,3 L17,21 Q17,22 16,22 L8,22 Q7,22 7,21 L7,3 Q7,2 8,2 Z\"/><path fill=\"#FFFFFF\" d=\"M10,19.5 A1.3,1.3 0 1,0 14,19.5 A1.3,1.3 0 1,0 10,19.5 Z\"/></svg> Backup deste Dispositivo</h2>")
                .append("<p class=\"meta\">Selecione uma pasta (ou vários arquivos) deste ")
                .append("Dispositivo conectado. Só sobe o que ainda não está no servidor; ")
                .append("depois o backup automático copia pros armazenamentos.</p>")
                .append("<label>Nome deste Dispositivo</label>")
                .append("<input id=\"bk-device\" value=\"Meu Dispositivo\">")
                .append("<label>Pasta ou arquivos</label>")
                .append("<input id=\"bk-files\" type=\"file\" multiple webkitdirectory>")
                .append("<button id=\"bk-send\" type=\"button\">Enviar backup deste Dispositivo</button>")
                .append("<p class=\"meta\" id=\"bk-status\"></p></div>")
                .append("<script>")
                .append("document.getElementById('bk-send').onclick=async function(){")
                .append("var files=document.getElementById('bk-files').files;")
                .append("var device=document.getElementById('bk-device').value||'Meu Dispositivo';")
                .append("var status=document.getElementById('bk-status');")
                .append("if(!files.length){status.textContent='Selecione uma pasta ou arquivos primeiro.';return;}")
                .append("var sent=0,skipped=0;")
                .append("for(var i=0;i<files.length;i++){var f=files[i];")
                .append("var rel=f.webkitRelativePath||f.name;")
                .append("status.textContent='Verificando '+(i+1)+' de '+files.length+': '+rel;")
                .append("var q='dispositivo='+encodeURIComponent(device)+'&caminho='+encodeURIComponent(rel);")
                .append("var check=await fetch('/backup-existe?'+q+'&tamanho='+f.size);")
                .append("if(check.ok){skipped++;continue;}")
                .append("status.textContent='Enviando '+(i+1)+' de '+files.length+': '+rel;")
                .append("await fetch('/backup-receber?'+q+'&modificado='+f.lastModified,{method:'POST',body:f});")
                .append("sent++;}")
                .append("await fetch('/backup-concluido',{method:'POST'});")
                .append("status.textContent='Backup concluído: '+sent+' enviados, '+skipped+' já estavam no servidor.';")
                .append("};")
                .append("</script>");
        sb.append("<p class=\"meta\">Também dá pra comandar pelos outros meios: no gerenciador ")
                .append("de arquivos (FTP) use SITE BACKUP ON/OFF, ou crie um arquivo chamado ")
                .append("backup-ativar.txt / backup-desativar.txt em qualquer pasta.</p>");
        sb.append(layoutEnd());
        return translate(this, sb.toString());
    }

    private String loginHtml(String error) {
        return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>Meu Android NAS</title><style>" + style() + "</style></head><body>"
                + "<div class=\"centro\"><div class=\"cartao\">"
                + "<img src=\"/icone.png\" alt=\"\" style=\"width:84px;height:84px;border-radius:20px\">"
                + "<h1>Meu Android NAS</h1>"
                + "<p class=\"meta\">Digite o PIN de 4 números que aparece no app "
                + "<strong>Meu Android NAS</strong> no Dispositivo Android para acessar os arquivos "
                + "deste Dispositivo.</p>"
                + (error.isEmpty() ? "" : "<p class=\"erro\">" + escapeHtml(error) + "</p>")
                + "<form method=\"post\" action=\"/login\">"
                + "<label for=\"pin\">Senha de acesso</label>"
                + "<input id=\"pin\" name=\"pin\" type=\"password\" autocomplete=\"current-password\" "
                + "placeholder=\"••••\" required autofocus>"
                + "<button type=\"submit\">Entrar</button></form>"
                + "<p class=\"meta\" style=\"margin-top:16px\">Só quer deixar um recado? "
                + "<a href=\"/mural\">Abrir o mural</a></p>"
                + "<p class=\"meta\">By @thianmatos</p>"
                + "</div></div></body></html>";
    }

    private String filesHtml(String relative) {
        if (isAllMode() && (relative == null || relative.isEmpty())) {
            return volumesHtml();
        }
        String protectedFolder = protectedFolderFor(relative);
        if (protectedFolder != null && !UNLOCKED.get().contains(protectedFolder)) {
            return unlockHtml(relative, "");
        }
        File dir = resolve(relative);
        StringBuilder html = new StringBuilder();
        html.append(layoutStart("Arquivos", "arquivos"));
        html.append("<h1>Arquivos</h1>")
                .append("<p class=\"meta\">Arquivos do Dispositivo Android, acessíveis neste Dispositivo.</p>")
                .append("<input class=\"busca\" id=\"busca\" type=\"search\" placeholder=\"Buscar nesta pasta…\">");

        if (!hasFileAccess(this)) {
            html.append("<div class=\"cartao\"><p class=\"erro\">O app ainda não tem permissão para ver os arquivos.</p>")
                    .append("<p class=\"meta\">No Dispositivo Android, abra o app <strong>Meu Android NAS</strong> e toque em ")
                    .append("<strong>“Permitir acesso aos arquivos”</strong>. Depois recarregue esta página.</p></div>");
        }

        if (dir == null || !dir.isDirectory()) {
            html.append("<div class=\"cartao\"><p class=\"erro\">Pasta não encontrada ou sem acesso.</p>")
                    .append("<p><a href=\"/arquivos\">Voltar para a pasta principal</a></p></div>")
                    .append(layoutEnd());
            return html.toString();
        }

        String rel = relative == null ? "" : relative.replace("\\", "/");
        while (rel.startsWith("/")) rel = rel.substring(1);
        while (rel.endsWith("/") && !rel.isEmpty()) rel = rel.substring(0, rel.length() - 1);

        html.append("<nav class=\"trilha\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M12,3 L22,12 L19,12 L19,21 L14,21 L14,15 L10,15 L10,21 L5,21 L5,12 L2,12 Z\"/></svg> <a href=\"/arquivos\">Dispositivo Android</a>");
        if (!rel.isEmpty()) {
            String[] crumbs = rel.split("/");
            StringBuilder acc = new StringBuilder();
            for (String crumb : crumbs) {
                if (acc.length() > 0) acc.append("/");
                acc.append(crumb);
                html.append(" / <a href=\"/arquivos?path=").append(urlEncode(acc.toString()))
                        .append("\">").append(escapeHtml(crumb)).append("</a>");
            }
        }
        html.append("</nav>");

        html.append("<div class=\"cartao\"><label for=\"arquivos\">Enviar arquivos para esta pasta</label>")
                .append("<input id=\"arquivos\" type=\"file\" multiple>")
                .append("<button id=\"enviar\" type=\"button\">Enviar</button>")
                .append("<div class=\"barra\" id=\"barra\"><div id=\"progresso\"></div></div>")
                .append("<p class=\"meta\" id=\"status\"></p>")
                .append("<form method=\"post\" action=\"/nova-pasta\" style=\"margin-top:14px\">")
                .append("<input type=\"hidden\" name=\"path\" value=\"").append(escapeHtml(rel)).append("\">")
                .append("<label for=\"nova\">Nova pasta</label>")
                .append("<input id=\"nova\" name=\"nome\" maxlength=\"80\" placeholder=\"Nome da pasta\">")
                .append("<button class=\"secundario\" type=\"submit\">Criar pasta</button></form></div>");

        File[] children = dir.listFiles();
        List<File> folders = new ArrayList<>();
        List<File> files = new ArrayList<>();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) folders.add(child);
                else files.add(child);
            }
        }
        Comparator<File> byName = new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        };
        Collections.sort(folders, byName);
        Collections.sort(files, byName);
        SimpleDateFormat dateFormat = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.forLanguageTag("pt-BR"));

        if (children == null) {
            html.append("<div class=\"cartao\"><p class=\"erro\">O Android não deixou ver o conteúdo desta pasta. ")
                    .append("Confira no Dispositivo Android se o app tem a permissão ")
                    .append("“Acesso a todos os arquivos”.</p></div>");
        }

        html.append("<h2>Pastas <span class=\"qtd\">").append(folders.size()).append("</span></h2>");
        if (!rel.isEmpty()) {
            html.append("<p><a class=\"botao secundario\" href=\"/arquivos?path=")
                    .append(urlEncode(parentPath(rel))).append("\">↩️ Voltar</a></p>");
        }
        if (folders.isEmpty()) {
            html.append("<p class=\"meta\">Nenhuma pasta aqui.</p>");
        } else {
            html.append("<div class=\"grade\">");
            for (File folder : folders) {
                String itemRel = rel.isEmpty() ? folder.getName() : rel + "/" + folder.getName();
                File[] inside = folder.listFiles();
                int count = inside == null ? 0 : inside.length;
                String countLabel = count == 0 ? "Pasta vazia"
                        : count == 1 ? "1 item" : count + " itens";
                html.append("<article class=\"pasta\" data-nome=\"")
                        .append(escapeHtml(folder.getName().toLowerCase(Locale.US)))
                        .append("\" style=\"background:").append(folderColor(itemRel)).append("\">")
                        .append("<a class=\"nome\" href=\"/arquivos?path=").append(urlEncode(itemRel))
                        .append("\"><svg width=\"18\" height=\"18\" viewBox=\"0 0 24 24\" style=\"vertical-align:-3px\"><path fill=\"#2ECC40\" d=\"M3,5 Q3,3 5,3 L10,3 L12,5 L19,5 Q21,5 21,7 L21,17 Q21,19 19,19 L5,19 Q3,19 3,17 Z\"/></svg> ").append(escapeHtml(folder.getName())).append("</a>")
                        .append("<div class=\"cores\" title=\"Cor da pasta\">");
                for (String cor : PALETTE) {
                    html.append("<form method=\"post\" action=\"/cor-pasta\">")
                            .append("<input type=\"hidden\" name=\"path\" value=\"").append(escapeHtml(itemRel)).append("\">")
                            .append("<input type=\"hidden\" name=\"voltar\" value=\"").append(escapeHtml(rel)).append("\">")
                            .append("<input type=\"hidden\" name=\"cor\" value=\"").append(cor).append("\">")
                            .append("<button class=\"cor\" type=\"submit\" style=\"background:").append(cor)
                            .append("\" aria-label=\"Mudar cor\"></button></form>");
                }
                html.append("</div>")
                        .append("<div class=\"itens\">").append(countLabel).append("</div>")
                        .append("<div class=\"acoes\">")
                        .append("<a class=\"botao\" href=\"/arquivos?path=").append(urlEncode(itemRel)).append("\">Abrir</a>")
                        .append("<a class=\"botao secundario\" href=\"/baixar-pasta?path=")
                        .append(urlEncode(itemRel)).append("\">Baixar .zip</a>")
                        .append(deleteForm(itemRel, folder.getName()))
                        .append("</div></article>");
            }
            html.append("</div>");
        }

        html.append("<h2>Arquivos <span class=\"qtd\">").append(files.size()).append("</span></h2>");
        if (files.isEmpty()) {
            html.append("<p class=\"meta\">Nenhum arquivo aqui.</p>");
        }
        if (!files.isEmpty()) {
            html.append("<div class=\"grade-arquivos\">");
            for (File file : files) {
                String itemRel = rel.isEmpty() ? file.getName() : rel + "/" + file.getName();
                String mime = mimeType(file.getName());
                html.append("<article class=\"arquivo\" data-nome=\"")
                        .append(escapeHtml(file.getName().toLowerCase(Locale.US))).append("\">")
                        .append("<a class=\"previa\" href=\"/abrir?path=").append(urlEncode(itemRel)).append("\">");
                if (mime.startsWith("image/")) {
                    html.append("<img loading=\"lazy\" src=\"/ver?path=").append(urlEncode(itemRel))
                            .append("\" alt=\"\">");
                } else if (mime.startsWith("video/")) {
                    html.append("<video preload=\"metadata\" muted playsinline src=\"/ver?path=")
                            .append(urlEncode(itemRel)).append("#t=0.1\"></video>");
                } else {
                    html.append(iconFor(file));
                }
                html.append("</a><div class=\"info\">")
                        .append("<a class=\"nome\" href=\"/abrir?path=").append(urlEncode(itemRel)).append("\">")
                        .append(escapeHtml(file.getName())).append("</a>")
                        .append("<span class=\"meta\">").append(formatSize(file.length())).append(" · ")
                        .append(dateFormat.format(new Date(file.lastModified()))).append("</span>")
                        .append("<span class=\"acoes\">")
                        .append("<a class=\"botao\" href=\"/abrir?path=").append(urlEncode(itemRel)).append("\">Abrir</a>")
                        .append("<a class=\"botao secundario\" href=\"/baixar?path=")
                        .append(urlEncode(itemRel)).append("\">Baixar</a>")
                        .append(deleteForm(itemRel, file.getName()))
                        .append("</span></div></article>");
            }
            html.append("</div>");
        }

        html.append("<script>")
                .append("const pasta=").append(JSONObject.quote(rel)).append(";")
                .append("document.getElementById('busca').addEventListener('input',e=>{")
                .append("const q=e.target.value.toLowerCase();")
                .append("document.querySelectorAll('[data-nome]').forEach(el=>{")
                .append("el.style.display=el.dataset.nome.includes(q)?'':'none';});});")
                .append("document.getElementById('enviar').onclick=async()=>{")
                .append("const input=document.getElementById('arquivos');")
                .append("const status=document.getElementById('status');")
                .append("const barra=document.getElementById('barra');")
                .append("const progresso=document.getElementById('progresso');")
                .append("if(!input.files.length){status.textContent='Escolha pelo menos um arquivo.';return;}")
                .append("barra.style.display='block';")
                .append("for(let i=0;i<input.files.length;i++){const f=input.files[i];")
                .append("status.textContent='Enviando '+(i+1)+' de '+input.files.length+': '+f.name;")
                .append("await new Promise((resolve,reject)=>{const xhr=new XMLHttpRequest();")
                .append("xhr.open('POST','/upload?path='+encodeURIComponent(pasta)+'&nome='+encodeURIComponent(f.name));")
                .append("xhr.upload.onprogress=e=>{if(e.lengthComputable)progresso.style.width=(e.loaded/e.total*100)+'%';};")
                .append("xhr.onload=()=>xhr.status===200?resolve():reject(new Error(xhr.responseText));")
                .append("xhr.onerror=()=>reject(new Error('falha de rede'));")
                .append("xhr.send(f);});}")
                .append("status.textContent='Pronto! Recarregando…';location.reload();};")
                .append("</script>");
        html.append(layoutEnd());
        return html.toString();
    }

    private void serveIcon(OutputStream out) throws IOException {
        int id = getResources().getIdentifier("splash_icon", "drawable", getPackageName());
        if (id == 0) {
            send(out, 404, "text/plain; charset=utf-8", "Sem ícone");
            return;
        }
        java.io.InputStream raw = getResources().openRawResource(id);
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        int n;
        while ((n = raw.read(chunk)) >= 0) buffer.write(chunk, 0, n);
        raw.close();
        byte[] bytes = buffer.toByteArray();
        String headers = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: public, max-age=86400\r\nConnection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
    }

    private String viewerHtml(String rel, File file, String mime) {
        String src = "/ver?path=" + urlEncode(rel);
        String parent = parentPath(rel);
        StringBuilder media = new StringBuilder();
        if (mime.startsWith("image/")) {
            media.append("<div class=\"palco\" id=\"palco\"><img id=\"midia\" src=\"")
                    .append(src).append("\" alt=\"\"></div>")
                    .append("<p class=\"meta\" style=\"text-align:center\">Toque na foto para ampliar ou voltar ao tamanho da tela. ")
                    .append("Também dá pra usar a pinça com dois dedos.</p>");
        } else if (mime.startsWith("video/")) {
            media.append("<div class=\"palco\"><video id=\"midia\" controls playsinline src=\"")
                    .append(src).append("\"></video></div>");
        } else {
            media.append("<div class=\"palco\"><audio controls style=\"width:100%\" src=\"")
                    .append(src).append("\"></audio></div>");
        }
        return layoutStart(file.getName(), "arquivos")
                + "<p><a class=\"botao secundario\" href=\"/arquivos?path=" + urlEncode(parent)
                + "\">↩️ Voltar</a> <a class=\"botao\" href=\"/baixar?path=" + urlEncode(rel)
                + "\">Baixar</a></p>"
                + "<h1 style=\"font-size:clamp(20px,3vw,28px);overflow-wrap:anywhere\">"
                + escapeHtml(file.getName()) + "</h1>"
                + "<style>.palco{background:#111;border-radius:18px;overflow:auto;text-align:center;"
                + "max-height:calc(100dvh - 230px);display:flex;align-items:center;justify-content:center}"
                + ".palco img,.palco video{max-width:100%;max-height:calc(100dvh - 230px);"
                + "width:auto;height:auto;object-fit:contain;display:block;margin:auto}"
                + ".palco.ampliado{display:block;max-height:calc(100dvh - 230px)}"
                + ".palco.ampliado img{max-width:none;max-height:none;cursor:zoom-out}"
                + ".palco img{cursor:zoom-in}</style>"
                + media.toString()
                + "<script>const palco=document.getElementById('palco');"
                + "const midia=document.getElementById('midia');"
                + "if(palco&&midia&&midia.tagName==='IMG'){midia.addEventListener('click',()=>{"
                + "palco.classList.toggle('ampliado');});}</script>"
                + layoutEnd();
    }

    private String deleteForm(String itemRel, String name) {
        return "<form method=\"post\" action=\"/excluir\" onsubmit=\"return confirm('Excluir "
                + escapeHtml(name).replace("'", "\\'")
                + " do Dispositivo Android?')\">"
                + "<input type=\"hidden\" name=\"path\" value=\"" + escapeHtml(itemRel) + "\">"
                + "<button class=\"perigo\" type=\"submit\">Excluir</button></form>";
    }

    private String pageHtml() {
        JSONArray messages = loadMessages();
        StringBuilder mural = new StringBuilder();
        if (messages.length() == 0) {
            mural.append("<p class=\"meta\">Nenhuma mensagem ainda. Seja o primeiro!</p>");
        } else {
            List<JSONObject> items = new ArrayList<>();
            for (int i = 0; i < messages.length(); i++) {
                JSONObject item = messages.optJSONObject(i);
                if (item != null) items.add(item);
            }
            Collections.reverse(items);
            for (JSONObject item : items) {
                mural.append("<article class=\"cartao\"><strong>")
                        .append(escapeHtml(item.optString("nome")))
                        .append("</strong><p>")
                        .append(escapeHtml(item.optString("mensagem")))
                        .append("</p><span class=\"meta\">")
                        .append(escapeHtml(item.optString("data")))
                        .append("</span></article>");
            }
        }

        return layoutStart("Mural", "mural")
                + "<h1>Mural</h1>"
                + "<p class=\"meta\">As mensagens ficam salvas no Dispositivo Android.</p>"
                + "<form class=\"cartao\" method=\"post\" action=\"/mensagens\">"
                + "<label for=\"nome\">Seu nome</label>"
                + "<input id=\"nome\" name=\"nome\" maxlength=\"60\" placeholder=\"Ex.: Christian\" required>"
                + "<label for=\"mensagem\">Mensagem</label>"
                + "<textarea id=\"mensagem\" name=\"mensagem\" maxlength=\"500\" placeholder=\"Funcionou!\" required></textarea>"
                + "<button type=\"submit\">Enviar para o mural</button></form>"
                + "<h2>Mensagens</h2>"
                + mural.toString()
                + layoutEnd();
    }
    // ---------- Utilidades ----------
    private void send(OutputStream out, int status, String contentType, String body) throws IOException {
        if (contentType.startsWith("text/html")) body = translate(this, body);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String reason = status == 200 ? "OK" : status == 204 ? "No Content"
                : status == 400 ? "Bad Request" : status == 401 ? "Unauthorized"
                : status == 405 ? "Method Not Allowed" : status == 409 ? "Conflict" : "Not Found";
        String headers = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.UTF_8));
        out.write(bytes);
    }

    private void sendRedirect(OutputStream out, String location, String cookie) throws IOException {
        StringBuilder headers = new StringBuilder();
        headers.append("HTTP/1.1 303 See Other\r\n")
                .append("Location: ").append(location).append("\r\n");
        if (cookie != null) {
            headers.append("Set-Cookie: ").append(cookie).append("\r\n");
        }
        headers.append("Content-Length: 0\r\n")
                .append("Cache-Control: no-store\r\n")
                .append("Connection: close\r\n\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
    }

    private Map<String, String> parseForm(String body) {
        Map<String, String> result = new HashMap<>();
        if (body == null || body.isEmpty()) return result;
        String[] pairs = body.split("&");
        for (String pair : pairs) {
            int equals = pair.indexOf('=');
            try {
                if (equals >= 0) {
                    String key = URLDecoder.decode(pair.substring(0, equals), "UTF-8");
                    String value = URLDecoder.decode(pair.substring(equals + 1), "UTF-8");
                    result.put(key, value);
                }
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    private String urlEncode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return "";
        }
    }

    private String trimLimit(String value, int max) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }

    private synchronized JSONArray loadMessages() {
        SharedPreferences prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_MESSAGES, "[]");
        try {
            return new JSONArray(raw == null ? "[]" : raw);
        } catch (JSONException e) {
            return new JSONArray();
        }
    }

    private synchronized void addMessage(String name, String text) {
        JSONArray messages = loadMessages();
        JSONObject item = new JSONObject();
        try {
            item.put("nome", name);
            item.put("mensagem", text);
            item.put("data", new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.forLanguageTag("pt-BR"))
                    .format(new Date()));
        } catch (JSONException ignored) {
        }
        JSONArray trimmed = new JSONArray();
        int start = Math.max(0, messages.length() - 99);
        for (int i = start; i < messages.length(); i++) {
            trimmed.put(messages.opt(i));
        }
        trimmed.put(item);
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MESSAGES, trimmed.toString())
                .apply();
    }

    private String escapeHtml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
