package com.christian.servidortablet;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int GREEN = Color.rgb(46, 204, 64);
    private static int DARK = Color.rgb(20, 26, 22);
    private static int MUTED = Color.rgb(95, 110, 100);
    private static int BG = Color.rgb(244, 247, 244);
    private static int CARD = Color.WHITE;
    private static int SOFT = Color.rgb(238, 245, 238);
    private static boolean darkMode = false;
    private boolean mineMode = false;
    private boolean camMode = false;
    private TextView camStatusView;
    private TextView camLogView;
    private Button camToggleButton;
    private EditText camNameField;
    private EditText camIpField;
    private EditText camUserField;
    private EditText camPassField;
    private EditText camStreamField;
    private int camChannel = 0;
    private android.widget.VideoView camLiveView;
    private android.widget.VideoView camRecView;
    private TextView camLiveStatus;
    private LinearLayout camRecordingsList;
    private RadioGroup camStorageGroup;
    private LinearLayout camChannelList;
    private TextView camEditTitle;
    private TextView camSiteView;
    private String camListSignature = "";
    private android.widget.CheckBox camMotionCheck;
    private android.widget.CheckBox camPinCheck;
    private TextView mineStatusView;
    private TextView mineAddressView;
    private TextView mineLogView;
    private Button mineToggleButton;
    private Button bdsToggleButton;
    private TextView bdsStatusView;
    private TextView minePlayersView;
    private LinearLayout mineModsList;
    private String mineModsSignature = "";

    private TextView statusView;
    private TextView addressView;
    private TextView pinView;
    private TextView accessView;
    private TextView clockView;
    private TextView batteryView;
    private TextView storageTextView;
    private DonutView donutView;
    private Button toggleButton;
    private Button permissionButton;
    private LinearLayout storageOptionsView;
    private LinearLayout protectedListView;
    private TextView backupStatusView;
    private Button backupToggleButton;
    private int lastVolumeCount = -1;
    private EditText clientServerField;
    private EditText clientPasswordField;
    private EditText clientNameField;
    private TextView clientSourceView;
    private TextView clientStatusView;
    private Button clientToggleButton;
    private String clientSourcePath = "";
    private int clientInterval = 24;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            try {
                refreshUi();
                if (mineMode) refreshMineUi();
                if (camMode) refreshCamUi();
            } catch (Exception ignored) {
            }
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        final android.content.SharedPreferences crashPrefs =
                getSharedPreferences("nas", MODE_PRIVATE);
        String lastCrash = crashPrefs.getString("ultimo_erro", "");
        if (lastCrash != null && !lastCrash.isEmpty()) {
            crashPrefs.edit().remove("ultimo_erro").apply();
            Toast.makeText(this, "Ultimo erro: " + lastCrash, Toast.LENGTH_LONG).show();
        }
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                crashPrefs.edit().putString("ultimo_erro",
                        e.getClass().getSimpleName() + ": " + e.getMessage()).apply();
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        });
        super.onCreate(savedInstanceState);
        darkMode = getSharedPreferences("nas", MODE_PRIVATE).getBoolean("tema_escuro", false);
        int modo = getSharedPreferences("nas", MODE_PRIVATE).getInt("modo", -1);
        if (modo < 0) modo = getSharedPreferences("nas", MODE_PRIVATE).getBoolean("modo_mine", false) ? 1 : 0;
        mineMode = modo == 1;
        camMode = modo == 2;
        if (isModIntent(getIntent())) {
            mineMode = true;
            camMode = false;
            getSharedPreferences("nas", MODE_PRIVATE).edit().putInt("modo", 1).apply();
        }
        if (darkMode) {
            DARK = Color.rgb(240, 247, 240);
            MUTED = Color.rgb(160, 175, 165);
            BG = Color.rgb(10, 14, 11);
            CARD = Color.rgb(22, 30, 24);
            SOFT = Color.rgb(30, 40, 32);
        } else {
            DARK = Color.rgb(20, 26, 22);
            MUTED = Color.rgb(95, 110, 100);
            BG = Color.rgb(244, 247, 244);
            CARD = Color.WHITE;
            SOFT = Color.rgb(238, 245, 238);
        }

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        int pad = dp(20);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, dp(110));
        root.setBackgroundColor(BG);

        // Cabeçalho
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView headerIcon = new ImageView(this);
        int iconId = camMode ? R.drawable.cam_icon : mineMode ? R.drawable.mine_icon : (darkMode ? R.drawable.splash_icon_dark : R.drawable.splash_icon);
        if (iconId != 0) headerIcon.setImageResource(iconId);
        headerIcon.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showModePicker(); }
        });
        header.addView(headerIcon, new LinearLayout.LayoutParams(dp(58), dp(58)));
        LinearLayout headerTexts = new LinearLayout(this);
        headerTexts.setOrientation(LinearLayout.VERTICAL);
        headerTexts.setPadding(dp(14), 0, 0, 0);
        TextView title = text(camMode ? "Meu Android Cam" : mineMode ? "Meu Android Mine" : "Meu Android NAS", 27, DARK, true);
        TextView subtitle = text(camMode ? "NVR para cameras ONVIF" : mineMode ? "Servidor Minecraft Bedrock local" : "Seus arquivos na sua rede Wi-Fi", 15, MUTED, false);
        headerTexts.addView(title);
        headerTexts.addView(subtitle);
        header.addView(headerTexts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button settingsButton = new Button(this);
        settingsButton.setText("");
        settingsButton.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_settings, 0, 0, 0);
        settingsButton.setTextSize(22);
        GradientDrawable settingsBg = new GradientDrawable();
        settingsBg.setColor(CARD);
        settingsBg.setCornerRadius(dp(16));
        settingsButton.setBackground(settingsBg);
        settingsButton.setContentDescription(ServerService.translate(this, "Configurações"));
        settingsButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettings();
            }
        });
        header.addView(settingsButton, new LinearLayout.LayoutParams(dp(54), dp(54)));
        root.addView(header);

        // Relógio e bateria
        LinearLayout clockCard = card();
        LinearLayout clockRow = new LinearLayout(this);
        clockRow.setOrientation(LinearLayout.HORIZONTAL);
        clockRow.setGravity(Gravity.CENTER_VERTICAL);
        clockView = text("--:--:--", 30, DARK, true);
        batteryView = text("--%", 19, DARK, true);
        batteryView.setCompoundDrawablesWithIntrinsicBounds(0, 0, R.drawable.ic_battery, 0);
        batteryView.setCompoundDrawablePadding(dp(6));
        batteryView.setGravity(Gravity.END);
        clockRow.addView(clockView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        clockRow.addView(batteryView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        clockCard.addView(clockRow);
        root.addView(clockCard);

        // Armazenamento
        LinearLayout storageCard = card();
        storageCard.addView(text("Armazenamento", 20, DARK, true));
        LinearLayout storageRow = new LinearLayout(this);
        storageRow.setOrientation(LinearLayout.HORIZONTAL);
        storageRow.setGravity(Gravity.CENTER_VERTICAL);
        donutView = new DonutView();
        storageRow.addView(donutView, new LinearLayout.LayoutParams(dp(150), dp(150)));
        storageTextView = text("", 16, MUTED, false);
        storageTextView.setPadding(dp(16), 0, 0, 0);
        storageRow.addView(storageTextView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        storageCard.addView(storageRow);
        root.addView(storageCard);

        // Servidor
        LinearLayout serverCard = card();
        serverCard.addView(text("Servidor", 20, DARK, true));
        statusView = text("", 19, GREEN, true);
        statusView.setPadding(0, dp(10), 0, 0);
        serverCard.addView(statusView);
        addressView = text("", 20, DARK, true);
        addressView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        addressView.setTextIsSelectable(true);
        addressView.setPadding(0, dp(8), 0, 0);
        serverCard.addView(addressView);
        pinView = text("", 18, GREEN, true);
        pinView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pinView.setPadding(0, dp(6), 0, dp(14));
        serverCard.addView(pinView);

        permissionButton = button("Permitir acesso aos arquivos", false);
        permissionButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestFileAccess();
            }
        });
        serverCard.addView(permissionButton);

        toggleButton = button("Ligar servidor", true);
        toggleButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (ServerService.running) {
                    stopService(new Intent(MainActivity.this, ServerService.class));
                    Toast.makeText(MainActivity.this, ServerService.translate(MainActivity.this, "Servidor desligado"), Toast.LENGTH_SHORT).show();
                } else {
                    Intent intent = new Intent(MainActivity.this, ServerService.class);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startForegroundService(intent);
                    } else {
                        startService(intent);
                    }
                    Toast.makeText(MainActivity.this, ServerService.translate(MainActivity.this, "Ligando servidor…"), Toast.LENGTH_SHORT).show();
                }
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        refreshUi();
                    }
                }, 600);
            }
        });
        serverCard.addView(toggleButton);

        Button openButton = button("Abrir o site neste Dispositivo Android", false);
        openButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!ServerService.running) {
                    Toast.makeText(MainActivity.this, ServerService.translate(MainActivity.this, "Ligue o servidor primeiro"), Toast.LENGTH_SHORT).show();
                    return;
                }
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("http://127.0.0.1:" + ServerService.PORT)));
            }
        });
        serverCard.addView(openButton);
        root.addView(serverCard);

        // Formas de acesso
        LinearLayout accessCard = card();
        accessCard.addView(text("Formas de acesso", 20, DARK, true));
        accessView = text("", 15, MUTED, false);
        accessView.setPadding(0, dp(10), 0, 0);
        accessView.setTextIsSelectable(true);
        accessCard.addView(accessView);
        root.addView(accessCard);

        // Aba Armazenamento
        LinearLayout storageTabRoot = new LinearLayout(this);
        storageTabRoot.setOrientation(LinearLayout.VERTICAL);
        storageTabRoot.setPadding(pad, pad, pad, dp(110));
        storageTabRoot.setBackgroundColor(BG);
        storageTabRoot.addView(text("Armazenamento", 27, DARK, true));
        java.util.List<LinearLayout> backupTabCards = new java.util.ArrayList<>();

        // Escolha do armazenamento
        LinearLayout choiceCard = card();
        choiceCard.addView(text("Armazenamento disponível na rede", 20, DARK, true));
        TextView choiceNote = text("Escolha o que o servidor vai mostrar: o armazenamento do "
                + "Dispositivo Android, um cartão SD, um pendrive conectado, ou todos de uma vez.",
                15, MUTED, false);
        choiceNote.setPadding(0, dp(8), 0, dp(8));
        choiceCard.addView(choiceNote);
        storageOptionsView = new LinearLayout(this);
        storageOptionsView.setOrientation(LinearLayout.VERTICAL);
        choiceCard.addView(storageOptionsView);
        Button refreshStorages = button("Atualizar lista de armazenamentos", false);
        refreshStorages.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                buildStorageOptions();
                buildProtectedList();
                refreshStorage();
                Toast.makeText(MainActivity.this, ServerService.translate(MainActivity.this, "Lista atualizada"), Toast.LENGTH_SHORT).show();
            }
        });
        choiceCard.addView(refreshStorages);
        storageTabRoot.addView(choiceCard);

        // Pastas com senha
        LinearLayout protectedCard = card();
        protectedCard.addView(text("Pastas com senha", 20, DARK, true));
        TextView protectedNote = text("Uma pasta com senha fica bloqueada na rede: ela não abre "
                + "pelo site, pelo Windows nem pelo gerenciador de arquivos até você tirar a senha aqui no app.",
                15, MUTED, false);
        protectedNote.setPadding(0, dp(8), 0, dp(8));
        protectedCard.addView(protectedNote);
        protectedListView = new LinearLayout(this);
        protectedListView.setOrientation(LinearLayout.VERTICAL);
        protectedCard.addView(protectedListView);
        storageTabRoot.addView(protectedCard);


        // Backup automático
        LinearLayout backupCard = card();
        backupCard.addView(text("Backup automático", 20, DARK, true));
        TextView backupNote = text("Copia a pasta de origem para um ou mais armazenamentos "
                + "(pendrive, cartão SD, HD externo — pode ser por hub USB), só o que mudou, "
                + "sem apagar nada dos destinos.", 15, MUTED, false);
        backupNote.setPadding(0, dp(8), 0, dp(8));
        backupCard.addView(backupNote);
        backupStatusView = text("", 15, MUTED, false);
        backupCard.addView(backupStatusView);
        backupToggleButton = button("Ativar backup", true);
        backupToggleButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean enable = !ServerService.backupEnabled(MainActivity.this);
                ServerService.setBackupEnabled(MainActivity.this, enable);
                if (enable) ServerService.runBackupAsync(MainActivity.this);
                refreshBackupUi();
            }
        });
        backupCard.addView(backupToggleButton);
        Button backupNow = button("Fazer backup agora", false);
        backupNow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ServerService.runBackupAsync(MainActivity.this);
                refreshBackupUi();
            }
        });
        backupCard.addView(backupNow);
        Button backupConfig = button("Configurar backup", false);
        backupConfig.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showBackupConfig();
            }
        });
        backupCard.addView(backupConfig);
        backupTabCards.add(backupCard);

        TextView note = text("Dicas: mantenha o Dispositivo Android ligado, na tomada e conectado ao Wi-Fi. "
                + "O Dispositivo que vai acessar precisa estar na mesma rede. Se o Android fechar o app, "
                + "desative a otimização de bateria para ele.\n\nBy @thianmatos", 15, MUTED, false);
        note.setPadding(dp(4), dp(18), dp(4), 0);
        root.addView(note);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);

        // Tela de inicialização
        final LinearLayout splash = new LinearLayout(this);
        splash.setOrientation(LinearLayout.VERTICAL);
        splash.setGravity(Gravity.CENTER);
        splash.setBackgroundColor(BG);
        splash.setPadding(pad, pad, pad, pad);

        ImageView splashIcon = new ImageView(this);
        if (iconId != 0) splashIcon.setImageResource(iconId);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(150), dp(150));
        iconParams.gravity = Gravity.CENTER_HORIZONTAL;
        splashIcon.setLayoutParams(iconParams);
        splash.addView(splashIcon);

        TextView splashTitle = text(camMode ? "Meu Android Cam" : mineMode ? "Meu Android Mine" : "Meu Android NAS", 30, DARK, true);
        splashTitle.setGravity(Gravity.CENTER);
        splashTitle.setPadding(0, dp(24), 0, dp(8));
        splash.addView(splashTitle);

        TextView splashBy = text("By @thianmatos", 18, MUTED, false);
        splashBy.setGravity(Gravity.CENTER);
        splash.addView(splashBy);


        // ----- Aba Backup (este Dispositivo -> outro NAS servidor) -----
        LinearLayout backupRoot = new LinearLayout(this);
        backupRoot.setOrientation(LinearLayout.VERTICAL);
        backupRoot.setPadding(pad, pad, pad, dp(110));
        backupRoot.setBackgroundColor(BG);
        backupRoot.addView(text("Backup", 27, DARK, true));
        for (LinearLayout c : backupTabCards) backupRoot.addView(c);
        backupRoot.addView(text("Backup para outro servidor", 22, DARK, true));
        TextView backupIntro = text("Conecte este Dispositivo a outro Dispositivo Android "
                + "com o Meu Android NAS rodando como servidor e faça backup automático "
                + "pra ele, sem precisar do navegador.", 15, MUTED, false);
        backupIntro.setPadding(0, dp(8), 0, dp(4));
        backupRoot.addView(backupIntro);

        LinearLayout clientCard = card();
        clientCard.addView(text("Servidor de destino", 20, DARK, true));
        TextView serverLabel = text("Endereço do servidor (ex.: 192.168.0.10:8080)", 15, MUTED, false);
        serverLabel.setPadding(0, dp(10), 0, dp(4));
        clientCard.addView(serverLabel);
        clientServerField = new EditText(this);
        clientServerField.setSingleLine(true);
        clientServerField.setText(ServerService.clientServer(this));
        clientCard.addView(clientServerField);
        TextView passwordLabel = text("Senha de acesso do servidor", 15, MUTED, false);
        passwordLabel.setPadding(0, dp(6), 0, dp(4));
        clientCard.addView(passwordLabel);
        clientPasswordField = new EditText(this);
        clientPasswordField.setSingleLine(true);
        clientPasswordField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        clientPasswordField.setText(ServerService.clientPassword(this));
        clientCard.addView(clientPasswordField);
        TextView nameLabel = text("Nome deste Dispositivo", 15, MUTED, false);
        nameLabel.setPadding(0, dp(6), 0, dp(4));
        clientCard.addView(nameLabel);
        clientNameField = new EditText(this);
        clientNameField.setSingleLine(true);
        clientNameField.setText(ServerService.clientDeviceName(this));
        clientCard.addView(clientNameField);
        backupRoot.addView(clientCard);

        LinearLayout clientSourceCard = card();
        clientSourceCard.addView(text("O que enviar", 20, DARK, true));
        clientSourcePath = ServerService.clientSource(this);
        clientInterval = ServerService.clientIntervalHours(this);
        clientSourceView = text("", 15, MUTED, false);
        clientSourceView.setPadding(0, dp(8), 0, dp(4));
        clientSourceCard.addView(clientSourceView);
        Button chooseSource = button("Escolher pasta de origem", false);
        chooseSource.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showClientSource();
            }
        });
        clientSourceCard.addView(chooseSource);
        Button chooseInterval = button("Intervalo do backup automático", false);
        chooseInterval.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showClientInterval();
            }
        });
        clientSourceCard.addView(chooseInterval);
        backupRoot.addView(clientSourceCard);

        LinearLayout clientActionCard = card();
        clientStatusView = text("", 15, MUTED, false);
        clientActionCard.addView(clientStatusView);
        clientToggleButton = button("Ativar backup automático", true);
        clientToggleButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveClientFields();
                boolean enable = !ServerService.clientBackupEnabled(MainActivity.this);
                ServerService.setClientBackupEnabled(MainActivity.this, enable);
                if (enable) {
                    startBackupOnlyService();
                    ServerService.runClientBackupAsync(MainActivity.this);
                }
                refreshClientUi();
            }
        });
        clientActionCard.addView(clientToggleButton);
        Button clientNow = button("Fazer backup agora", false);
        clientNow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveClientFields();
                ServerService.runClientBackupAsync(MainActivity.this);
                refreshClientUi();
            }
        });
        clientActionCard.addView(clientNow);
        backupRoot.addView(clientActionCard);

        final ScrollView storageScroll = new ScrollView(this);
        storageScroll.addView(storageTabRoot);
        storageScroll.setVisibility(View.GONE);
        final ScrollView backupScroll = new ScrollView(this);
        backupScroll.addView(backupRoot);
        backupScroll.setVisibility(View.GONE);

        // Barra de abas
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setPadding(dp(14), dp(10), dp(14), dp(14));
        GradientDrawable tabBg = new GradientDrawable();
        tabBg.setColor(CARD);
        tabBg.setCornerRadius(dp(24));
        tabBar.setBackground(tabBg);
        final Button serverTab = button("", true);
        serverTab.setContentDescription(ServerService.translate(this, "Início"));
        final Button storageTab = button("", false);
        storageTab.setContentDescription(ServerService.translate(this, "Armazenamento"));
        final Button backupTab = button("", false);
        backupTab.setContentDescription(ServerService.translate(this, "Backup"));
        serverTab.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_home, 0, 0);
        storageTab.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_storage, 0, 0);
        backupTab.setCompoundDrawablesWithIntrinsicBounds(0, R.drawable.ic_backup, 0, 0);
        serverTab.setCompoundDrawablePadding(dp(6));
        storageTab.setCompoundDrawablePadding(dp(6));
        backupTab.setCompoundDrawablePadding(dp(6));
        LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tabParams.topMargin = 0;
        serverTab.setLayoutParams(tabParams);
        LinearLayout.LayoutParams tabParams2 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tabParams2.topMargin = 0;
        tabParams2.leftMargin = dp(10);
        backupTab.setLayoutParams(tabParams2);
        LinearLayout.LayoutParams tabParams3 = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tabParams3.topMargin = 0;
        tabParams3.leftMargin = dp(10);
        storageTab.setLayoutParams(tabParams3);
        tabBar.addView(serverTab);
        tabBar.addView(storageTab);
        tabBar.addView(backupTab);
        final FrameLayout.LayoutParams tabBarParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        tabBarParams.gravity = Gravity.BOTTOM;
        tabBarParams.leftMargin = dp(16);
        tabBarParams.rightMargin = dp(16);
        tabBarParams.bottomMargin = dp(16);
        final Button[] tabs = {serverTab, storageTab, backupTab};
        final ScrollView[] pages = {scroll, storageScroll, backupScroll};
        final int[] tabIcons = {R.drawable.ic_home, R.drawable.ic_storage, R.drawable.ic_backup};
        final String[] tabLabels = {
                ServerService.translate(this, "Início"),
                ServerService.translate(this, "Armazenamento"),
                ServerService.translate(this, "Backup")};
        final boolean bigScreen = getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density >= 600;
        final java.util.function.IntConsumer selectTab = new java.util.function.IntConsumer() {
            @Override
            public void accept(int idx) {
                for (int j = 0; j < tabs.length; j++) {
                    boolean selected = j == idx;
                    pages[j].setVisibility(selected ? View.VISIBLE : View.GONE);
                    tabs[j].setBackgroundColor(selected ? GREEN : SOFT);
                    tabs[j].setTextColor(selected ? Color.BLACK : DARK);
                    tabs[j].setText(bigScreen ? tabLabels[j] : "");
                    android.graphics.drawable.Drawable icon =
                            getResources().getDrawable(tabIcons[j]).mutate();
                    icon.setTint(selected ? Color.BLACK : GREEN);
                    tabs[j].setCompoundDrawablesWithIntrinsicBounds(null, icon, null, null);
                }
                if (idx == 2) refreshClientUi();
            }
        };
        for (int i = 0; i < tabs.length; i++) {
            final int idx = i;
            tabs[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectTab.accept(idx);
                }
            });
        }
        selectTab.accept(0);


        // ----- Modo Mine (servidor Minecraft Bedrock) -----
        final ScrollView mineScroll = new ScrollView(this);
        mineScroll.setBackgroundColor(BG);
        mineScroll.setFillViewport(true);
        if (mineMode) {
            LinearLayout mineRoot = new LinearLayout(this);
            mineRoot.setOrientation(LinearLayout.VERTICAL);
            mineRoot.setPadding(pad, pad, pad, pad);
            mineRoot.setBackgroundColor(BG);
            LinearLayout mineHeader = new LinearLayout(this);
            mineHeader.setOrientation(LinearLayout.HORIZONTAL);
            mineHeader.setGravity(Gravity.CENTER_VERTICAL);
            ImageView mineIcon = new ImageView(this);
            mineIcon.setImageResource(R.drawable.mine_icon);
            mineIcon.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showModePicker(); }
            });
            mineHeader.addView(mineIcon, new LinearLayout.LayoutParams(dp(58), dp(58)));
            LinearLayout mineTexts = new LinearLayout(this);
            mineTexts.setOrientation(LinearLayout.VERTICAL);
            mineTexts.setPadding(dp(14), 0, 0, 0);
            mineTexts.addView(text("Meu Android Mine", 27, DARK, true));
            mineTexts.addView(text("Servidor Minecraft Bedrock local", 15, MUTED, false));
            mineHeader.addView(mineTexts, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button mineSettings = new Button(this);
            mineSettings.setText("");
            mineSettings.setBackgroundColor(SOFT);
            mineSettings.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_settings, 0, 0, 0);
            mineSettings.setPadding(dp(14), dp(10), dp(14), dp(10));
            mineSettings.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showSettings();
                }
            });
            mineHeader.addView(mineSettings);
            mineRoot.addView(mineHeader);

            LinearLayout mineCard = card();
            mineCard.addView(text("Servidor Bedrock", 20, DARK, true));
            mineStatusView = text("Desligado", 16, MUTED, false);
            mineStatusView.setPadding(0, dp(8), 0, dp(4));
            mineCard.addView(mineStatusView);
            mineAddressView = text("", 17, DARK, true);
            mineAddressView.setPadding(0, dp(4), 0, dp(4));
            mineCard.addView(mineAddressView);
            mineCard.addView(text("Para entrar: no Minecraft, aba Servidores > Adicionar servidor, "
                    + "com o endereco deste Dispositivo Android e a porta 19132. "
                    + "Todo mundo precisa estar no mesmo Wi-Fi.", 15, MUTED, false));
            mineToggleButton = button("Ligar servidor Mine", true);
            mineToggleButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (MineServer.isRunning() || MineServer.starting) {
                        MineServer.stop();
                    } else {
                        MineServer.start(MainActivity.this);
                    }
                    refreshMineUi();
                }
            });
            mineCard.addView(mineToggleButton);
            bdsStatusView = text("Servidor oficial: desligado", 16, MUTED, false);
            bdsStatusView.setPadding(0, dp(8), 0, dp(4));
            mineCard.addView(bdsStatusView);
            FrameLayout bdsLockWrap = new FrameLayout(this);
            bdsToggleButton = button("Ligar servidor oficial da Mojang", false);
            bdsToggleButton.setEnabled(false);
            bdsToggleButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    refreshMineUi();
                }
            });
            bdsLockWrap.addView(bdsToggleButton, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER));
            android.widget.ImageView bdsPlaque = new android.widget.ImageView(this);
            bdsPlaque.setImageResource(R.drawable.placa_novidade);
            bdsPlaque.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            bdsPlaque.setAdjustViewBounds(true);
            bdsPlaque.setClickable(false);
            bdsLockWrap.addView(bdsPlaque, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.CENTER));
            mineCard.addView(bdsLockWrap);
            Button bdsCleanupButton = button("Limpar dados do servidor oficial", false);
            bdsCleanupButton.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    new android.app.AlertDialog.Builder(MainActivity.this)
                            .setTitle("Limpar dados do servidor oficial?")
                            .setMessage("Apaga as bibliotecas, o servidor baixado e o mundo do servidor oficial (MeuAndroidMine) para liberar espaco. O servidor Mine, o NAS e as cameras nao sao afetados.")
                            .setPositiveButton("Limpar", new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(android.content.DialogInterface d, int w) {
                                    BdsServer.cleanup(MainActivity.this);
                                    android.widget.Toast.makeText(MainActivity.this, "Dados do servidor oficial apagados.", android.widget.Toast.LENGTH_LONG).show();
                                    refreshMineUi();
                                }
                            })
                            .setNegativeButton("Cancelar", null)
                            .show();
                }
            });
            mineCard.addView(bdsCleanupButton);
            mineCard.addView(text("Aparelhos conectados", 17, DARK, true));
            minePlayersView = text("Nenhum aparelho conectado", 15, MUTED, false);
            minePlayersView.setPadding(0, dp(6), 0, dp(4));
            mineCard.addView(minePlayersView);
            Button importWorld = button("Importar mundo (.mcworld)", false);
            importWorld.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.setType("*/*");
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, 77);
                }
            });
            mineCard.addView(importWorld);
            Button mcpedl = button("Abrir MCPEDL (mods)", false);
            mcpedl.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startActivity(new Intent(Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://mcpedl.com/")));
                }
            });
            mineCard.addView(mcpedl);
            Button installMod = button("Instalar mod (.mcpack/.mcaddon)", false);
            installMod.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.setType("*/*");
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, 78);
                }
            });
            mineCard.addView(installMod);
            mineCard.addView(text("Mods no servidor", 17, DARK, true));
            mineModsList = new LinearLayout(this);
            mineModsList.setOrientation(LinearLayout.VERTICAL);
            mineCard.addView(mineModsList);
            mineCard.addView(text("Addons e plugins: coloque os arquivos nas pastas "
                    + "resource_packs e plugins dentro da pasta do servidor, pelo NAS. "
                    + "Na primeira vez que ligar, o app baixa o motor do servidor "
                    + "(PocketMine-MP) da internet.", 14, MUTED, false));
            mineRoot.addView(mineCard);

            LinearLayout logCard = card();
            logCard.addView(text("Console", 20, DARK, true));
            mineLogView = text("", 13, MUTED, false);
            mineLogView.setPadding(0, dp(8), 0, 0);
            logCard.addView(mineLogView);
            mineRoot.addView(logCard);
            mineRoot.addView(text("Dicas: deixe o Dispositivo Android na tomada e no Wi-Fi. "
                    + "Desative a otimizacao de bateria para o app.\n\nBy @thianmatos", 15, MUTED, false));
            mineScroll.addView(mineRoot);
        }


        // ----- Modo Cam (cadastro de canais; assistir e pelo site) -----
        final ScrollView camScroll = new ScrollView(this);
        camScroll.setBackgroundColor(BG);
        camScroll.setFillViewport(true);
        if (camMode) {
            final android.content.SharedPreferences prefs = getSharedPreferences("nas", MODE_PRIVATE);
            LinearLayout camRoot = new LinearLayout(this);
            camRoot.setOrientation(LinearLayout.VERTICAL);
            camRoot.setPadding(pad, pad, pad, pad);
            camRoot.setBackgroundColor(BG);
            LinearLayout camHeader = new LinearLayout(this);
            camHeader.setOrientation(LinearLayout.HORIZONTAL);
            camHeader.setGravity(Gravity.CENTER_VERTICAL);
            ImageView camIcon = new ImageView(this);
            camIcon.setImageResource(R.drawable.cam_icon);
            camIcon.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showModePicker(); }
            });
            camHeader.addView(camIcon, new LinearLayout.LayoutParams(dp(58), dp(58)));
            LinearLayout camTexts = new LinearLayout(this);
            camTexts.setOrientation(LinearLayout.VERTICAL);
            camTexts.setPadding(dp(14), 0, 0, 0);
            camTexts.addView(text("Meu Android Cam", 27, DARK, true));
            camTexts.addView(text("Cadastro de cameras ONVIF", 15, MUTED, false));
            camHeader.addView(camTexts, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button camSettings = new Button(this);
            camSettings.setText("");
            camSettings.setBackgroundColor(SOFT);
            camSettings.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_settings, 0, 0, 0);
            camSettings.setPadding(dp(14), dp(10), dp(14), dp(10));
            camSettings.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showSettings(); }
            });
            camHeader.addView(camSettings);
            camRoot.addView(camHeader);

            LinearLayout siteCard = card();
            siteCard.addView(text("Assistir pelo site local", 20, DARK, true));
            camSiteView = text("", 16, MUTED, false);
            camSiteView.setPadding(0, dp(8), 0, 0);
            siteCard.addView(camSiteView);
            siteCard.addView(text("Ligue o servidor na aba NAS e abra esse endereco em outro "
                    + "Dispositivo: la fica so o ao vivo. "
                    + "Aqui no app ficam so o cadastro dos canais e o acompanhamento.",
                    14, MUTED, false));
            camRoot.addView(siteCard);
            final LinearLayout camTabs = new LinearLayout(this);
            camTabs.setOrientation(LinearLayout.HORIZONTAL);
            final Button tabChannels = button("Canais", true);
            final Button tabRecordings = button("Gravações", false);
            camTabs.addView(tabChannels, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            camTabs.addView(tabRecordings, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            camRoot.addView(camTabs);
            final LinearLayout recordingsCard = card();
            recordingsCard.addView(text("Gravações", 20, DARK, true));
            final LinearLayout recordingsList = new LinearLayout(this);
            recordingsList.setOrientation(LinearLayout.VERTICAL);
            recordingsCard.addView(recordingsList);
            recordingsCard.setVisibility(View.GONE);

            final LinearLayout listCard = card();
            listCard.addView(text("Canais", 20, DARK, true));
            camChannelList = new LinearLayout(this);
            camChannelList.setOrientation(LinearLayout.VERTICAL);
            listCard.addView(camChannelList);
            camRoot.addView(listCard);

            final LinearLayout editCard = card();
            camEditTitle = text("Canal 1", 20, DARK, true);
            editCard.addView(camEditTitle);
            camStatusView = text("Parado", 16, MUTED, false);
            camStatusView.setPadding(0, dp(6), 0, dp(4));
            editCard.addView(camStatusView);
            camNameField = camField(editCard, "Nome da camera", "", false);
            camIpField = camField(editCard, "IP da camera (ex.: 192.168.10.50)", "", false);
            camUserField = camField(editCard, "Usuario", "admin", false);
            camPassField = camField(editCard, "Senha da conexao NVR", "", true);
            camPinCheck = new android.widget.CheckBox(this);
            camPinCheck.setText("Fixar senha");
            camPinCheck.setTextColor(DARK);
            editCard.addView(camPinCheck);
            editCard.addView(text("Com a senha fixada, o canal segue a camera mesmo que o IP mude: "
                    + "na reconexao ele procura na rede a camera que aceita esta senha. "
                    + "Se varias cameras tiverem a mesma senha, vale tambem a identidade da camera.",
                    14, MUTED, false));
            camStreamField = camField(editCard, "Stream (onvif1 = qualidade alta, onvif2 = leve)", "onvif1", false);
            editCard.addView(text("Na camera Yoosee: app Yoosee, configuracoes da camera, "
                    + "ative a conexao NVR/ONVIF e defina a senha.", 14, MUTED, false));
            camMotionCheck = new android.widget.CheckBox(this);
            camMotionCheck.setText("Gravar so com movimento (descarta segmentos parados)");
            camMotionCheck.setTextColor(DARK);
            editCard.addView(camMotionCheck);
            camToggleButton = button("Iniciar gravacao", true);
            camToggleButton.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    int ch = camChannel;
                    saveCamChannel(ch);
                    if (CamRecorder.session(ch).running || CamRecorder.session(ch).starting) {
                        CamRecorder.stop(ch);
                    } else {
                        CamRecorder.session(ch).motionOnly = camMotionCheck.isChecked();
                        CamRecorder.start(MainActivity.this, ch,
                                camNameField.getText().toString().trim(),
                                camIpField.getText().toString().trim(),
                                camUserField.getText().toString().trim(),
                                camPassField.getText().toString(),
                                camStreamField.getText().toString().trim(),
                                prefs.getString("cam_storage", ""));
                    }
                    refreshCamUi();
                }
            });
            editCard.addView(camToggleButton);
            camRoot.addView(editCard);

            final LinearLayout camStorageCard = card();
            camStorageCard.addView(text("Local de gravacao", 20, DARK, true));
            camStorageCard.addView(text("Interno, cartao SD, pendrive ou HD externo "
                    + "(pode ser por hub USB).", 14, MUTED, false));
            camStorageGroup = new RadioGroup(this);
            camStorageCard.addView(camStorageGroup);
            Button refreshCamStorages = button("Atualizar lista de armazenamentos", false);
            refreshCamStorages.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { buildCamStorageOptions(); }
            });
            camStorageCard.addView(refreshCamStorages);
            camRoot.addView(camStorageCard);

            final LinearLayout camLogCard = card();
            camLogCard.addView(text("Registro do canal", 20, DARK, true));
            camLogView = text("", 13, MUTED, false);
            camLogView.setPadding(0, dp(8), 0, 0);
            camLogCard.addView(camLogView);
            camRoot.addView(camLogCard);
            camRoot.addView(recordingsCard);
            tabChannels.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    styleButton(tabChannels, true);
                    styleButton(tabRecordings, false);
                    recordingsCard.setVisibility(View.GONE);
                    listCard.setVisibility(View.VISIBLE);
                    editCard.setVisibility(View.VISIBLE);
                    camStorageCard.setVisibility(View.VISIBLE);
                    camLogCard.setVisibility(View.VISIBLE);
                }
            });
            tabRecordings.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    styleButton(tabRecordings, true);
                    styleButton(tabChannels, false);
                    recordingsCard.setVisibility(View.VISIBLE);
                    listCard.setVisibility(View.GONE);
                    editCard.setVisibility(View.GONE);
                    camStorageCard.setVisibility(View.GONE);
                    camLogCard.setVisibility(View.GONE);
                    buildRecordingsList(recordingsList);
                }
            });
            camRoot.addView(text("Dicas: deixe o Dispositivo Android na tomada e no Wi-Fi. "
                    + "Desative a otimizacao de bateria para o app.\n\nBy @thianmatos", 15, MUTED, false));
            camScroll.addView(camRoot);
            loadCamChannel(0);
            buildCamStorageOptions();
            refreshCamChannelList();
        }

        final FrameLayout frame = new FrameLayout(this);
        frame.addView(scroll);
        frame.addView(storageScroll);
        frame.addView(backupScroll);
        frame.addView(tabBar, tabBarParams);
        if (mineMode) {
            tabBar.setVisibility(View.GONE);
            frame.addView(mineScroll, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        if (camMode) {
            tabBar.setVisibility(View.GONE);
            frame.addView(camScroll, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        frame.addView(splash, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(frame);
        handleModIntent(getIntent());

        splashIcon.setAlpha(0f);
        splashIcon.setScaleX(0.7f);
        splashIcon.setScaleY(0.7f);
        splashTitle.setAlpha(0f);
        splashBy.setAlpha(0f);
        splashBy.setTranslationY(dp(24));
        splashIcon.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(600).start();
        splashTitle.animate().alpha(1f).setStartDelay(350).setDuration(500).start();
        splashBy.animate().alpha(1f).translationY(0f).setStartDelay(750).setDuration(550).start();

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                splash.animate().alpha(0f).setDuration(400).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        frame.removeView(splash);
                    }
                }).start();
            }
        }, 2800);

        buildStorageOptions();
        buildProtectedList();
        refreshUi();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                checkForUpdates(false);
        if (!getSharedPreferences("nas", MODE_PRIVATE).getBoolean("tutorial_visto", false)) {
            showTutorial(0);
        }
            }
        }, 3300);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(refresher);
        buildProtectedList();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        super.onPause();
    }

    // ---------- Construção de telas ----------
    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(24));
        card.setBackground(bg);
        card.setPadding(dp(20), dp(18), dp(20), dp(18));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(16);
        card.setLayoutParams(params);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            card.setElevation(dp(2));
        }
        return card;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(ServerService.translate(this, value));
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private void styleButton(Button button, boolean primary) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        if (primary) {
            bg.setColor(GREEN);
            button.setTextColor(Color.WHITE);
        } else {
            bg.setColor(SOFT);
            bg.setStroke(dp(1), darkMode ? Color.rgb(45,60,48) : Color.rgb(215,228,215));
            button.setTextColor(DARK);
        }
        button.setBackground(bg);
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(ServerService.translate(this, label));
        button.setTextSize(16);
        button.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(16));
        if (primary) {
            bg.setColor(GREEN);
            button.setTextColor(Color.WHITE);
        } else {
            bg.setColor(SOFT);
            bg.setStroke(dp(1), darkMode ? Color.rgb(45,60,48) : Color.rgb(215,228,215));
            button.setTextColor(DARK);
        }
        button.setBackground(bg);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(10);
        button.setLayoutParams(params);
        return button;
    }


    private EditText camField(LinearLayout parent, String label, String value, boolean password) {
        TextView labelView = text(label, 15, MUTED, false);
        labelView.setPadding(0, dp(10), 0, dp(4));
        parent.addView(labelView);
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setText(value);
        if (password) field.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        parent.addView(field);
        return field;
    }

    private void saveCamChannel(int ch) {
        if (camNameField == null) return;
        getSharedPreferences("nas", MODE_PRIVATE).edit()
                .putString("cam_ch" + ch + "_nome", camNameField.getText().toString().trim())
                .putString("cam_ch" + ch + "_ip", camIpField.getText().toString().trim())
                .putString("cam_ch" + ch + "_user", camUserField.getText().toString().trim())
                .putString("cam_ch" + ch + "_pass", camPassField.getText().toString())
                .putString("cam_ch" + ch + "_stream", camStreamField.getText().toString().trim())
                .putBoolean("cam_ch" + ch + "_motion", camMotionCheck != null && camMotionCheck.isChecked())
                .putBoolean("cam_ch" + ch + "_pin_password", camPinCheck != null && camPinCheck.isChecked())
                .apply();
    }

    private void loadCamChannel(int ch) {
        android.content.SharedPreferences prefs = getSharedPreferences("nas", MODE_PRIVATE);
        String nome = prefs.getString("cam_ch" + ch + "_nome", null);
        if (nome == null && ch == 0) nome = prefs.getString("cam_nome", "Camera 1");
        camNameField.setText(nome == null ? "Camera " + (ch + 1) : nome);
        String ip = prefs.getString("cam_ch" + ch + "_ip", null);
        if (ip == null && ch == 0) ip = prefs.getString("cam_ip", "");
        camIpField.setText(ip == null ? "" : ip);
        String user = prefs.getString("cam_ch" + ch + "_user", null);
        if (user == null && ch == 0) user = prefs.getString("cam_user", "admin");
        camUserField.setText(user == null ? "admin" : user);
        String pass = prefs.getString("cam_ch" + ch + "_pass", null);
        if (pass == null && ch == 0) pass = prefs.getString("cam_pass", "");
        camPassField.setText(pass == null ? "" : pass);
        String stream = prefs.getString("cam_ch" + ch + "_stream", null);
        if (stream == null && ch == 0) stream = prefs.getString("cam_stream", "onvif1");
        camStreamField.setText(stream == null ? "onvif1" : stream);
        if (camMotionCheck != null)
            camMotionCheck.setChecked(prefs.getBoolean("cam_ch" + ch + "_motion", false));
        if (camPinCheck != null)
            camPinCheck.setChecked(prefs.getBoolean("cam_ch" + ch + "_pin_password", false));
    }

    private void playLive(int ch) {
        android.content.SharedPreferences prefs = getSharedPreferences("nas", MODE_PRIVATE);
        String ip = prefs.getString("cam_ch" + ch + "_ip", ch == 0 ? prefs.getString("cam_ip", "") : "");
        String user = prefs.getString("cam_ch" + ch + "_user", "admin");
        String pass = prefs.getString("cam_ch" + ch + "_pass", ch == 0 ? prefs.getString("cam_pass", "") : "");
        if (ip == null || ip.isEmpty()) {
            camLiveStatus.setText("Canal " + (ch + 1) + " nao configurado. Configure na aba Canais.");
            return;
        }
        // ao vivo usa o stream leve (onvif2) pra nao pesar
        String url = "rtsp://" + user + ":" + pass + "@" + ip + ":554/onvif2";
        camLiveStatus.setText("Conectando no canal " + (ch + 1) + "...");
        camLiveView.setVideoURI(Uri.parse(url));
        camLiveView.setOnPreparedListener(new android.media.MediaPlayer.OnPreparedListener() {
            @Override public void onPrepared(android.media.MediaPlayer mp) {
                camLiveStatus.setText("Ao vivo.");
                camLiveView.start();
            }
        });
        camLiveView.setOnErrorListener(new android.media.MediaPlayer.OnErrorListener() {
            @Override public boolean onError(android.media.MediaPlayer mp, int what, int extra) {
                camLiveStatus.setText("Nao consegui mostrar ao vivo (a camera pode usar H.265). "
                        + "A gravacao continua funcionando na aba Canais.");
                return true;
            }
        });
        camLiveView.requestFocus();
        camLiveView.start();
    }

    private void buildCamStorageOptions() {
        if (camStorageGroup == null) return;
        camStorageGroup.removeAllViews();
        final android.content.SharedPreferences prefs = getSharedPreferences("nas", MODE_PRIVATE);
        String selected = prefs.getString("cam_storage", "");
        for (final String[] volume : ServerService.storageVolumes(this)) {
            if (volume[1].equals("ALL")) continue;
            RadioButton radio = new RadioButton(this);
            radio.setText(volume[0]);
            radio.setTextColor(DARK);
            radio.setChecked(volume[1].equals(selected));
            radio.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    prefs.edit().putString("cam_storage", volume[1]).apply();
                }
            });
            camStorageGroup.addView(radio);
        }
    }

    private void refreshRecordings() {
        if (camRecordingsList == null) return;
        camRecordingsList.removeAllViews();
        String base = getSharedPreferences("nas", MODE_PRIVATE).getString("cam_storage", "");
        File root = new File(base == null || base.isEmpty()
                ? Environment.getExternalStorageDirectory() : new File(base), "MeuAndroidCam");
        java.util.List<File> files = new java.util.ArrayList<>();
        File[] camDirs = root.listFiles();
        if (camDirs != null) {
            for (File dir : camDirs) {
                File[] mp4s = dir.listFiles();
                if (mp4s == null) continue;
                for (File f : mp4s) if (f.getName().endsWith(".mp4")) files.add(f);
            }
        }
        java.util.Collections.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        if (files.isEmpty()) {
            camRecordingsList.addView(text("Nenhuma gravacao neste local ainda.", 15, MUTED, false));
            return;
        }
        for (final File file : files) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = text(file.getParentFile().getName() + "  " + file.getName()
                    + "  (" + (file.length() / 1024 / 1024) + " MB)", 14, DARK, false);
            row.addView(label, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button play = new Button(this);
            play.setText("Assistir");
            play.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    camRecView.setVideoPath(file.getAbsolutePath());
                    camRecView.setMediaController(new android.widget.MediaController(MainActivity.this));
                    camRecView.requestFocus();
                    camRecView.start();
                }
            });
            row.addView(play, new LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.WRAP_CONTENT));
            Button delete = new Button(this);
            delete.setText("Excluir");
            delete.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    file.delete();
                }
            });
            row.addView(delete);
            camRecordingsList.addView(row);
        }
    }

    private void refreshCamChannelList() {
        if (camChannelList == null) return;
        StringBuilder sig = new StringBuilder().append(camChannel);
        for (int i = 0; i < CamRecorder.MAX_CHANNELS; i++) {
            CamRecorder.Session ss = CamRecorder.session(i);
            sig.append('|').append(ss.running).append(ss.starting);
        }
        if (sig.toString().equals(camListSignature) && camChannelList.getChildCount() > 0) return;
        camListSignature = sig.toString();
        camChannelList.removeAllViews();
        android.content.SharedPreferences prefs = getSharedPreferences("nas", MODE_PRIVATE);
        for (int i = 0; i < CamRecorder.MAX_CHANNELS; i++) {
            final int ch = i;
            String nome = prefs.getString("cam_ch" + ch + "_nome",
                    ch == 0 ? prefs.getString("cam_nome", "Camera 1") : "Camera " + (ch + 1));
            String ip = prefs.getString("cam_ch" + ch + "_ip",
                    ch == 0 ? prefs.getString("cam_ip", "") : "");
            CamRecorder.Session session = CamRecorder.session(ch);
            String estado = session.running ? "gravando"
                    : session.starting ? "conectando" : "parado";
            Button row = new Button(this);
            row.setText("Canal " + (ch + 1) + " - " + nome
                    + (ip == null || ip.isEmpty() ? " (sem camera)" : " - " + ip)
                    + " - " + estado);
            row.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            row.setBackgroundColor(ch == camChannel ? GREEN : SOFT);
            row.setTextColor(ch == camChannel ? Color.BLACK : DARK);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rp.topMargin = dp(6);
            row.setLayoutParams(rp);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    saveCamChannel(camChannel);
                    camChannel = ch;
                    loadCamChannel(ch);
                    refreshCamUi();
                }
            });
            camChannelList.addView(row);
        }
    }

    private void buildRecordingsList(LinearLayout list) {
        list.removeAllViews();
        String storage = getSharedPreferences("nas", MODE_PRIVATE)
                .getString("cam_storage", "");
        java.io.File base = storage == null || storage.isEmpty()
                ? android.os.Environment.getExternalStorageDirectory()
                : new java.io.File(storage);
        java.util.List<java.io.File> files = new java.util.ArrayList<java.io.File>();
        java.util.List<java.io.File> roots = new java.util.ArrayList<java.io.File>();
        roots.add(new java.io.File(base, "MeuAndroidCam"));
        java.io.File internal = new java.io.File(
                android.os.Environment.getExternalStorageDirectory(), "MeuAndroidCam");
        if (!roots.get(0).getAbsolutePath().equals(internal.getAbsolutePath())) {
            roots.add(internal);
        }
        StringBuilder searched = new StringBuilder();
        for (java.io.File root : roots) {
            searched.append(root.getAbsolutePath()).append("\n");
            java.io.File[] cams = root.listFiles();
            if (cams == null) continue;
            for (java.io.File cam : cams) {
                if (cam.isFile() && cam.getName().endsWith(".mp4")) files.add(cam);
                java.io.File[] mp4s = cam.listFiles();
                if (mp4s == null) continue;
                for (java.io.File f : mp4s) {
                    if (f.getName().endsWith(".mp4")) files.add(f);
                }
            }
        }
        java.util.Collections.sort(files, new java.util.Comparator<java.io.File>() {
            @Override public int compare(java.io.File a, java.io.File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        if (files.isEmpty()) {
            list.addView(text("Nenhuma gravação encontrada em:\n" + searched
                    + "Se a pasta existe mas nao abre, permita o acesso a todos "
                    + "os arquivos para o app nas configuracoes do Android.",
                    15, MUTED, false));
            return;
        }
        for (final java.io.File f : files) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView label = text(f.getParentFile().getName() + "\n" + f.getName(),
                    14, DARK, false);
            row.addView(label, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button play = button("Assistir", true);
            play.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    try {
                        android.net.Uri uri = new android.net.Uri.Builder()
                                .scheme("content")
                                .authority("com.christian.servidortablet.files")
                                .appendPath("video.mp4")
                                .appendQueryParameter("path", f.getAbsolutePath())
                                .build();
                        android.content.Intent intent = new android.content.Intent(
                                android.content.Intent.ACTION_VIEW);
                        intent.setDataAndType(uri, "video/mp4");
                        intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(android.content.Intent.createChooser(
                                intent, "Escolha um reprodutor"));
                    } catch (Exception e) {
                        Toast.makeText(MainActivity.this,
                                "Nenhum player de video encontrado",
                                Toast.LENGTH_SHORT).show();
                    }
                }
            });
            row.addView(play, new LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.WRAP_CONTENT));
            Button del = button("Excluir", false);
            del.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    f.delete();
                    buildRecordingsList(list);
                }
            });
            row.addView(del, new LinearLayout.LayoutParams(dp(90), LinearLayout.LayoutParams.WRAP_CONTENT));
            list.addView(row);
        }
    }

    private void refreshCamUi() {
        if (camStatusView == null) return;
        CamRecorder.Session session = CamRecorder.session(camChannel);
        camStatusView.setText("Canal " + (camChannel + 1) + ": "
                + (session.starting ? "Conectando..."
                : session.running ? "Gravando: " + session.currentFile : "Parado"));
        camToggleButton.setText(session.running || session.starting
                ? "Parar gravação" : "Iniciar gravação");
        styleButton(camToggleButton, session.running || session.starting);
        String log = CamRecorder.log(camChannel);
        if (!log.contentEquals(camLogView.getText())) camLogView.setText(log);
        if (camEditTitle != null) camEditTitle.setText("Canal " + (camChannel + 1));
        if (camSiteView != null) {
            String ip = ServerService.localAddress();
            camSiteView.setText(ip.isEmpty() ? "Endereco: (Wi-Fi nao detectado)"
                    : "http://" + ip + ":8080/cameras");
        }
        refreshCamChannelList();
    }

    private boolean isModIntent(Intent intent) {
        if (intent == null) return false;
        android.net.Uri data = intent.getData();
        if (data == null && Intent.ACTION_SEND.equals(intent.getAction())) {
            data = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        }
        if (data == null) return false;
        String name = displayName(data).toLowerCase();
        return name.endsWith(".mcpack") || name.endsWith(".mcaddon")
                || name.endsWith(".mcworld") || Intent.ACTION_VIEW.equals(intent.getAction());
    }

    private String displayName(android.net.Uri uri) {
        String name = uri.getLastPathSegment();
        try {
            android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && cursor.getString(idx) != null) name = cursor.getString(idx);
                cursor.close();
            }
        } catch (Exception ignored) {
        }
        return name == null ? "mod.mcpack" : name;
    }

    private void handleModIntent(Intent intent) {
        if (!isModIntent(intent)) return;
        android.net.Uri data = intent.getData();
        if (data == null) data = intent.getParcelableExtra(Intent.EXTRA_STREAM);
        if (data == null) return;
        try {
            String name = displayName(data);
            java.io.InputStream input = getContentResolver().openInputStream(data);
            if (name.toLowerCase().endsWith(".mcworld")) {
                MineServer.importWorld(this, input,
                        "importado-" + System.currentTimeMillis() % 100000);
                Toast.makeText(this, "Importando mundo " + name + "...", Toast.LENGTH_LONG).show();
            } else {
                MineServer.installMod(this, input, name);
                Toast.makeText(this, "Instalando mod " + name + " no servidor...",
                        Toast.LENGTH_LONG).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "Erro ao importar: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleModIntent(intent);
    }

    private void refreshModsPanel() {
        if (mineModsList == null) return;
        java.util.List<String[]> mods = MineServer.listMods(this);
        StringBuilder sig = new StringBuilder();
        for (String[] m : mods) sig.append(m[0]).append(m[1]).append(";");
        if (sig.toString().equals(mineModsSignature)) return;
        mineModsSignature = sig.toString();
        mineModsList.removeAllViews();
        if (mods.isEmpty()) {
            mineModsList.addView(text("Nenhum mod instalado ainda.", 14, MUTED, false));
            return;
        }
        for (final String[] mod : mods) {
            final boolean active = "1".equals(mod[1]);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            row.addView(text(mod[0] + (active ? "  (ativo)" : "  (desativado)"),
                    15, DARK, true));
            LinearLayout buttons = new LinearLayout(this);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            Button toggle = button(active ? "Desativar" : "Ativar", active);
            toggle.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            toggle.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    MineServer.setModActive(MainActivity.this, mod[0], !active);
                    mineModsSignature = "";
                    refreshModsPanel();
                    Toast.makeText(MainActivity.this,
                            "Reinicie o servidor para aplicar.", Toast.LENGTH_SHORT).show();
                }
            });
            buttons.addView(toggle);
            Button delete = button("Apagar", false);
            delete.setLayoutParams(new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            delete.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    new android.app.AlertDialog.Builder(MainActivity.this)
                            .setTitle("Apagar mod?")
                            .setMessage(mod[0])
                            .setPositiveButton("Apagar", new android.content.DialogInterface.OnClickListener() {
                                @Override public void onClick(android.content.DialogInterface d, int w) {
                                    MineServer.deleteMod(MainActivity.this, mod[0]);
                                    mineModsSignature = "";
                                    refreshModsPanel();
                                }
                            })
                            .setNegativeButton("Cancelar", null)
                            .show();
                }
            });
            buttons.addView(delete);
            row.addView(buttons);
            mineModsList.addView(row);
        }
    }

    private void refreshMineUi() {
        if (mineStatusView == null) return;
        boolean running = MineServer.isRunning();
        String mineIp = ServerService.localAddress();
        if (mineAddressView != null) {
            mineAddressView.setText(mineIp.isEmpty() ? "Endereco: (Wi-Fi nao detectado)"
                    : "Endereco: " + mineIp + "   Porta: 19132");
        }
        mineStatusView.setText(MineServer.starting ? "Ligando..."
                : running ? "Ligado - porta 19132" : "Desligado");
        mineToggleButton.setText(running || MineServer.starting
                ? "Desligar servidor Mine" : "Ligar servidor Mine");
        styleButton(mineToggleButton, running && !MineServer.starting);
        if (bdsStatusView != null) {
            bdsStatusView.setText(BdsServer.starting ? "Servidor oficial: ligando/baixando..."
                    : BdsServer.isRunning() ? "Servidor oficial: ligado - porta 19132"
                    : "Servidor oficial: desligado");
        }
        if (bdsToggleButton != null) {
            bdsToggleButton.setText("Ligar servidor oficial da Mojang");
            bdsToggleButton.setEnabled(false);
            styleButton(bdsToggleButton, false);
        }
        if (minePlayersView != null) {
            String players = MineServer.connectedPlayers();
            if (!players.contentEquals(minePlayersView.getText())) {
                minePlayersView.setText(players);
            }
        }
        refreshModsPanel();
        String log = MineServer.log();
        if (!log.contentEquals(mineLogView.getText())) mineLogView.setText(log);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 78 && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try {
                java.io.InputStream input = getContentResolver().openInputStream(data.getData());
                String name = "mod-" + System.currentTimeMillis() % 100000 + ".mcpack";
                android.database.Cursor cursor = getContentResolver().query(data.getData(),
                        null, null, null, null);
                if (cursor != null && cursor.moveToFirst()) {
                    int idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0 && cursor.getString(idx) != null) name = cursor.getString(idx);
                    cursor.close();
                }
                MineServer.installMod(this, input, name);
                Toast.makeText(this, "Instalando mod...", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Erro: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
        if (requestCode == 77 && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try {
                java.io.InputStream input = getContentResolver().openInputStream(data.getData());
                String name = "importado-" + System.currentTimeMillis() % 100000;
                MineServer.importWorld(this, input, name);
                Toast.makeText(this, "Importando mundo...", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "Erro: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void showModePicker() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(16), dp(16), dp(16), dp(8));
        final android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        int[] icons = {darkMode ? R.drawable.splash_icon_dark : R.drawable.splash_icon,
                R.drawable.mine_icon, R.drawable.cam_icon};
        String[] names = {"NAS", "Mine", "Cam"};
        for (int i = 0; i < 3; i++) {
            final int mode = i;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER);
            ImageView img = new ImageView(this);
            img.setImageResource(icons[i]);
            cell.addView(img, new LinearLayout.LayoutParams(dp(84), dp(84)));
            TextView label = text(names[i], 16, DARK, true);
            label.setGravity(Gravity.CENTER);
            cell.addView(label);
            cell.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (holder[0] != null) holder[0].dismiss();
                    getSharedPreferences("nas", MODE_PRIVATE).edit()
                            .putInt("modo", mode).apply();
                    recreate();
                }
            });
            row.addView(cell, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        holder[0] = new android.app.AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Escolha o modo"))
                .setView(row)
                .show();
    }

    private void showTutorial(final int page) {
        final String[][] pages = {
            {"Bem-vindo ao Meu Android NAS",
             "Transforme um celular Android antigo em servidor da sua casa: "
             + "arquivos, backup, Minecraft e cameras de seguranca, tudo na sua rede Wi-Fi.\n\nBy @thianmatos"},
            {"Modo NAS: seus arquivos",
             "Ligue o servidor e acesse os arquivos pelo navegador de outro Dispositivo, "
             + "pelo Windows (Explorador de Arquivos) ou por gerenciador de arquivos do celular (FTP/WebDAV)."},
            {"Armazenamentos e senhas",
             "Escolha o que fica disponivel na rede: memoria interna, cartao SD, pendrive "
             + "ou HD externo (ate por hub USB), ou todos de uma vez. Coloque senha nas pastas que quiser proteger."},
            {"Backup automatico",
             "O servidor copia uma pasta para pendrives/HDs sozinho, e outro celular com o app "
             + "pode fazer backup automatico para ele, sem navegador."},
            {"Trocar de modo",
             "Toque no logo no canto superior esquerdo: abre um pop-up com os logos "
             + "NAS, Mine e Cam. Toque no logo do modo que voce quer."},
            {"Modo Mine: Minecraft Bedrock",
             "Servidor local de Minecraft Bedrock na sua Wi-Fi. Ligue, adicione o servidor "
             + "no jogo com o endereco mostrado e a porta 19132 (entre logado na conta Microsoft/Xbox). "
             + "Da para importar mundo .mcworld."},
            {"Modo Cam: cameras ONVIF",
             "Cadastre ate 10 cameras (ex.: Yoosee com conexao NVR ativada), escolha onde gravar "
             + "e inicie a gravacao de cada canal. Grava de 1 em 1 minuto, reconecta sozinho "
             + "se cair a rede/energia e apaga as gravacoes antigas quando o armazenamento enche."},
            {"Assistir as gravacoes",
             "No site local, menu Camera Viewer: escolha a camera e o dia, use a linha do tempo "
             + "com agulha e assista em sequencia, quase ao vivo. No app, aba Gravacoes "
             + "permite assistir escolhendo um reprodutor."},
            {"Configuracoes",
             "Na engrenagem: idioma (portugues, ingles, espanhol), senha de acesso, "
             + "modo escuro, verificar atualizacoes e este tutorial."}
        };
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(8));
        box.addView(text(pages[page][0], 22, DARK, true));
        TextView body = text(pages[page][1], 16, MUTED, false);
        body.setPadding(0, dp(12), 0, dp(12));
        box.addView(body);
        box.addView(text((page + 1) + " / " + pages.length, 13, MUTED, false));
        final android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button skip = button("Pular", false);
        skip.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                getSharedPreferences("nas", MODE_PRIVATE).edit()
                        .putBoolean("tutorial_visto", true).apply();
                if (holder[0] != null) holder[0].dismiss();
            }
        });
        Button next = button(page + 1 >= pages.length ? "Concluir" : "Próxima", true);
        next.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (holder[0] != null) holder[0].dismiss();
                if (page + 1 >= pages.length) {
                    getSharedPreferences("nas", MODE_PRIVATE).edit()
                            .putBoolean("tutorial_visto", true).apply();
                } else {
                    showTutorial(page + 1);
                }
            }
        });
        buttons.addView(skip, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        buttons.addView(next, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(buttons);
        holder[0] = new android.app.AlertDialog.Builder(this).setView(box)
                .setCancelable(false).show();
    }

    private void showSettings() {
        final String[] options = {
                ServerService.translate(this, "Idioma") + "  🇧🇷 🇺🇸 🇪🇸",
                ServerService.translate(this, "Criar senha de acesso"),
                ServerService.translate(this, "Verificar atualizações"),
                ServerService.translate(this, darkMode ? "Modo claro" : "Modo escuro"),
                "Tutorial"
        };
        new AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Configurações"))
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 4) {
                            showTutorial(0);
                        } else if (which == 0) {
                            showLanguageDialog();
                        } else if (which == 3) {
                            getSharedPreferences("nas", MODE_PRIVATE).edit()
                                    .putBoolean("tema_escuro", !darkMode).apply();
                            recreate();
                        } else if (which == 2) {
                            checkForUpdates(true);
                        } else {
                            askPassword(
                                    ServerService.translate(MainActivity.this, "Criar senha de acesso"),
                                    ServerService.translate(MainActivity.this,
                                            "Essa senha será pedida para quem acessar pelo site, pelo Windows e pelo gerenciador de arquivos."),
                                    new PasswordCallback() {
                                        @Override
                                        public void onPassword(String password) {
                                            if (password.length() < 4) {
                                                Toast.makeText(MainActivity.this,
                                                        ServerService.translate(MainActivity.this,
                                                                "Use pelo menos 4 caracteres"),
                                                        Toast.LENGTH_SHORT).show();
                                                return;
                                            }
                                            ServerService.setAccessPassword(MainActivity.this, password);
                                            Toast.makeText(MainActivity.this,
                                                    ServerService.translate(MainActivity.this,
                                                            "Senha de acesso alterada"),
                                                    Toast.LENGTH_SHORT).show();
                                            refreshUi();
                                        }
                                    });
                        }
                    }
                })
                .show();
    }


    // ---------- Atualizações pelo GitHub ----------
    private void checkForUpdates(final boolean manual) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                String latest = null;
                String downloadUrl = null;
                try {
                    // Sem API (sem limite de consultas): o GitHub redireciona
                    // /releases/latest para /releases/tag/vX.Y
                    HttpURLConnection conn = (HttpURLConnection) new URL(
                            "https://github.com/thianmatos/MeuAndroidNAS/releases/latest")
                            .openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setConnectTimeout(8000);
                    conn.setReadTimeout(8000);
                    conn.setRequestProperty("User-Agent", "MeuAndroidNAS");
                    String location = conn.getHeaderField("Location");
                    conn.disconnect();
                    if (location != null && location.contains("/tag/")) {
                        latest = location.substring(location.lastIndexOf("/tag/") + 5);
                        String clean = latest.replace("v", "").trim();
                        String asset = "https://github.com/thianmatos/MeuAndroidNAS/releases/download/v"
                                + clean + "/Meu.Android.NAS.v" + clean + ".apk";
                        try {
                            HttpURLConnection head = (HttpURLConnection) new URL(asset).openConnection();
                            head.setRequestMethod("HEAD");
                            head.setConnectTimeout(8000);
                            head.setReadTimeout(8000);
                            head.setRequestProperty("User-Agent", "MeuAndroidNAS");
                            if (head.getResponseCode() == 200) downloadUrl = asset;
                            head.disconnect();
                        } catch (Exception ignored) {
                        }
                        if (downloadUrl == null) downloadUrl = location;
                    }
                } catch (Exception ignored) {
                }
                final String latestVersion = latest;
                final String url = downloadUrl;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        String current = currentVersion();
                        if (latestVersion == null) {
                            if (manual) {
                                Toast.makeText(MainActivity.this,
                                        ServerService.translate(MainActivity.this,
                                                "Não consegui verificar atualizações agora"),
                                        Toast.LENGTH_LONG).show();
                            }
                            return;
                        }
                        String clean = latestVersion.replace("v", "").trim();
                        if (compareVersions(clean, current) > 0) {
                            final String target = url != null ? url
                                    : "https://github.com/thianmatos/MeuAndroidNAS/releases";
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle(ServerService.translate(MainActivity.this,
                                            "Atualização disponível"))
                                    .setMessage(ServerService.translate(MainActivity.this,
                                            "Nova versão do Meu Android NAS: v") + clean
                                            + ServerService.translate(MainActivity.this,
                                                    "\nVocê está na v") + current
                                            + ServerService.translate(MainActivity.this,
                                                    "\nBaixe e instale por cima; seus dados e configurações ficam."))
                                    .setPositiveButton(ServerService.translate(MainActivity.this, "Baixar"),
                                            new DialogInterface.OnClickListener() {
                                                @Override
                                                public void onClick(DialogInterface d, int w) {
                                                    try {
                                                        startActivity(new Intent(Intent.ACTION_VIEW,
                                                                Uri.parse(target)));
                                                    } catch (Exception ignored) {
                                                    }
                                                }
                                            })
                                    .setNegativeButton(ServerService.translate(MainActivity.this, "Depois"), null)
                                    .show();
                        } else if (manual) {
                            Toast.makeText(MainActivity.this,
                                    ServerService.translate(MainActivity.this,
                                            "Você já está na versão mais recente") + " (v" + current + ")",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
            }
        }).start();
    }

    private String currentVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    private static String jsonValue(String json, String key) {
        String marker = "\"" + key + "\":\"";
        int start = json.indexOf(marker);
        if (start < 0) return null;
        start += marker.length();
        int end = json.indexOf('"', start);
        return end > start ? json.substring(start, end) : null;
    }

    private static int compareVersions(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        int len = Math.max(pa.length, pb.length);
        for (int i = 0; i < len; i++) {
            int va = i < pa.length ? parseIntSafe(pa[i]) : 0;
            int vb = i < pb.length ? parseIntSafe(pb[i]) : 0;
            if (va != vb) return va - vb;
        }
        return 0;
    }

    private static int parseIntSafe(String value) {
        try {
            return Integer.parseInt(value.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return 0;
        }
    }


    private void refreshBackupUi() {
        if (backupStatusView == null) return;
        boolean enabled = ServerService.backupEnabled(this);
        backupStatusView.setText(ServerService.translate(this,
                (enabled ? "Backup ativado" : "Backup desativado") + "\n"
                        + ServerService.backupStatus(this)));
        if (backupToggleButton != null) {
            backupToggleButton.setText(ServerService.translate(this,
                    enabled ? "Desativar backup" : "Ativar backup"));
        }
    }

    private void showBackupConfig() {
        final String[] items = {ServerService.translate(this, "Pasta de origem"), ServerService.translate(this, "Destinos do backup"), ServerService.translate(this, "Intervalo do backup")};
        new AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Configurar backup"))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) showBackupSource();
                        else if (which == 1) showBackupDestinations();
                        else showBackupInterval();
                    }
                })
                .show();
    }

    private void showBackupSource() {
        File internal = Environment.getExternalStorageDirectory();
        final java.util.List<String> labels = new java.util.ArrayList<>();
        final java.util.List<String> paths = new java.util.ArrayList<>();
        labels.add(ServerService.translate(this, "Armazenamento do Dispositivo Android (tudo)"));
        paths.add(internal.getAbsolutePath());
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
                    labels.add(child.getName());
                    paths.add(child.getAbsolutePath());
                }
            }
        }
        int checked = Math.max(0, paths.indexOf(ServerService.backupSource(this)));
        new AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Pasta de origem"))
                .setSingleChoiceItems(labels.toArray(new String[0]), checked,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                ServerService.setBackupSource(MainActivity.this, paths.get(which));
                                dialog.dismiss();
                                refreshBackupUi();
                            }
                        })
                .setNegativeButton(ServerService.translate(this, "Cancelar"), null)
                .show();
    }

    private void showBackupDestinations() {
        final java.util.List<String> labels = new java.util.ArrayList<>();
        final java.util.List<String> paths = new java.util.ArrayList<>();
        for (String[] volume : ServerService.storageVolumes(this)) {
            if (volume[1].isEmpty() || ServerService.ROOT_ALL.equals(volume[1])) continue;
            labels.add(volume[0]);
            paths.add(volume[1]);
        }
        if (paths.isEmpty()) {
            Toast.makeText(this, ServerService.translate(this,
                    "Nenhum armazenamento removível conectado agora"), Toast.LENGTH_LONG).show();
            return;
        }
        java.util.List<String> current = ServerService.backupDestinations(this);
        final boolean[] checked = new boolean[paths.size()];
        for (int i = 0; i < paths.size(); i++) checked[i] = current.contains(paths.get(i));
        new AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Destinos do backup"))
                .setMultiChoiceItems(labels.toArray(new String[0]), checked,
                        new DialogInterface.OnMultiChoiceClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which, boolean isChecked) {
                                checked[which] = isChecked;
                            }
                        })
                .setPositiveButton(ServerService.translate(this, "Salvar"),
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                java.util.List<String> chosen = new java.util.ArrayList<>();
                                for (int i = 0; i < paths.size(); i++) {
                                    if (checked[i]) chosen.add(paths.get(i));
                                }
                                ServerService.setBackupDestinations(MainActivity.this, chosen);
                                refreshBackupUi();
                            }
                        })
                .setNegativeButton(ServerService.translate(this, "Cancelar"), null)
                .show();
    }

    private void showBackupInterval() {
        final int[] hours = {1, 6, 12, 24, 72};
        String[] labels = new String[hours.length];
        int checked = 3;
        for (int i = 0; i < hours.length; i++) {
            labels[i] = ServerService.translate(this, "A cada ") + hours[i] + "h";
            if (hours[i] == ServerService.backupIntervalHours(this)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Intervalo do backup"))
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        ServerService.setBackupIntervalHours(MainActivity.this, hours[which]);
                        dialog.dismiss();
                        refreshBackupUi();
                    }
                })
                .setNegativeButton(ServerService.translate(this, "Cancelar"), null)
                .show();
    }


    private void saveClientFields() {
        ServerService.saveClientConfig(this,
                clientServerField.getText().toString(),
                clientPasswordField.getText().toString(),
                clientNameField.getText().toString(),
                clientSourcePath, clientInterval);
    }

    private void startBackupOnlyService() {
        Intent intent = new Intent(this, ServerService.class);
        intent.putExtra("backup_only", true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
    }

    private void refreshClientUi() {
        if (clientStatusView == null) return;
        boolean enabled = ServerService.clientBackupEnabled(this);
        clientStatusView.setText(ServerService.translate(this,
                (enabled ? "Backup automático ativado" : "Backup automático desativado")
                        + "\n" + ServerService.clientBackupStatus(this)));
        if (clientToggleButton != null) {
            clientToggleButton.setText(ServerService.translate(this,
                    enabled ? "Desativar backup automático" : "Ativar backup automático"));
        }
        if (clientSourceView != null) {
            clientSourceView.setText(ServerService.translate(this,
                    "Pasta de origem: " + new File(clientSourcePath).getName()
                            + "\nRepetir a cada " + clientInterval + "h"));
        }
    }

    private void showClientSource() {
        File internal = Environment.getExternalStorageDirectory();
        final java.util.List<String> labels = new java.util.ArrayList<>();
        final java.util.List<String> paths = new java.util.ArrayList<>();
        labels.add(ServerService.translate(this, "Armazenamento deste Dispositivo (tudo)"));
        paths.add(internal.getAbsolutePath());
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
                    labels.add(child.getName());
                    paths.add(child.getAbsolutePath());
                }
            }
        }
        int checked = Math.max(0, paths.indexOf(clientSourcePath));
        new AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Pasta de origem"))
                .setSingleChoiceItems(labels.toArray(new String[0]), checked,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface dialog, int which) {
                                clientSourcePath = paths.get(which);
                                dialog.dismiss();
                                refreshClientUi();
                            }
                        })
                .setNegativeButton(ServerService.translate(this, "Cancelar"), null)
                .show();
    }

    private void showClientInterval() {
        final int[] hours = {1, 6, 12, 24, 72};
        String[] labels = new String[hours.length];
        int checked = 3;
        for (int i = 0; i < hours.length; i++) {
            labels[i] = ServerService.translate(this, "A cada ") + hours[i] + "h";
            if (hours[i] == clientInterval) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Intervalo do backup automático"))
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        clientInterval = hours[which];
                        dialog.dismiss();
                        refreshClientUi();
                    }
                })
                .setNegativeButton(ServerService.translate(this, "Cancelar"), null)
                .show();
    }

    private void showLanguageDialog() {
        final String[] labels = {"🇧🇷 Português", "🇺🇸 English", "🇪🇸 Español"};
        final String[] codes = {"pt", "en", "es"};
        String current = ServerService.language(this);
        int checked = 0;
        for (int i = 0; i < codes.length; i++) {
            if (codes[i].equals(current)) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Idioma"))
                .setSingleChoiceItems(labels, checked, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        ServerService.setLanguage(MainActivity.this, codes[which]);
                        dialog.dismiss();
                        recreate();
                    }
                })
                .setNegativeButton(ServerService.translate(this, "Cancelar"), null)
                .show();
    }

    private void buildStorageOptions() {
        if (storageOptionsView == null) return;
        storageOptionsView.removeAllViews();
        final RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        String selected = ServerService.selectedRoot(this);
        List<String[]> volumes = ServerService.storageVolumes(this);
        for (final String[] volume : volumes) {
            RadioButton radio = new RadioButton(this);
            String detail = "";
            if (!ServerService.ROOT_ALL.equals(volume[1])) {
                try {
                    StatFs stat = new StatFs(volume[1]);
                    detail = "\n" + formatSize(stat.getAvailableBytes()) + " livres de "
                            + formatSize(stat.getTotalBytes());
                } catch (Exception ignored) {
                }
            }
            radio.setText(ServerService.translate(this, volume[0] + detail));
            radio.setTextSize(16);
            radio.setTextColor(DARK);
            radio.setPadding(dp(6), dp(10), dp(6), dp(10));
            radio.setChecked(volume[1].equals(selected));
            radio.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    ServerService.setSelectedRoot(MainActivity.this, volume[1]);
                    buildProtectedList();
                    refreshStorage();
                    Toast.makeText(MainActivity.this,
                            ServerService.translate(MainActivity.this, "Armazenamento alterado: ") + ServerService.translate(MainActivity.this, volume[0]), Toast.LENGTH_LONG).show();
                }
            });
            group.addView(radio);
        }
        storageOptionsView.addView(group);
    }

    private void buildProtectedList() {
        if (protectedListView == null) return;
        protectedListView.removeAllViews();
        File rootDir = ServerService.rootDirFor(this);
        File[] children = rootDir == null ? null : rootDir.listFiles();
        if (children == null) {
            protectedListView.addView(text("Não consegui listar as pastas. Confira a permissão "
                    + "de acesso aos arquivos.", 15, MUTED, false));
            return;
        }
        Arrays.sort(children, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        int shown = 0;
        for (final File child : children) {
            if (!child.isDirectory()) continue;
            shown++;
            final String rel = child.getName();
            final boolean locked = ServerService.isProtectedFolder(this, rel);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            TextView name = text(rel, 16, DARK, false);
            name.setCompoundDrawablesWithIntrinsicBounds(locked ? R.drawable.ic_lock : R.drawable.ic_storage, 0, 0, 0);
            name.setCompoundDrawablePadding(dp(8));
            row.addView(name, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button action = new Button(this);
            action.setText(ServerService.translate(this, locked ? "Tirar senha" : "Colocar senha"));
            action.setAllCaps(false);
            action.setTextSize(14);
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(12));
            bg.setColor(locked ? Color.rgb(253, 236, 236) : Color.rgb(232, 248, 230));
            action.setBackground(bg);
            action.setTextColor(locked ? Color.rgb(180, 35, 24) : Color.rgb(35, 120, 30));
            action.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (locked) {
                        askPassword(ServerService.translate(MainActivity.this, "Tirar a senha de “") + rel + "”",
                                ServerService.translate(MainActivity.this, "Digite a senha atual da pasta."), new PasswordCallback() {
                                    @Override
                                    public void onPassword(String password) {
                                        if (ServerService.removeFolderPassword(
                                                MainActivity.this, rel, password)) {
                                            Toast.makeText(MainActivity.this,
                                                    ServerService.translate(MainActivity.this, "Senha removida de ") + rel, Toast.LENGTH_SHORT).show();
                                            buildProtectedList();
                                        } else {
                                            Toast.makeText(MainActivity.this,
                                                    ServerService.translate(MainActivity.this, "Senha incorreta"), Toast.LENGTH_SHORT).show();
                                        }
                                    }
                                });
                    } else {
                        askPassword(ServerService.translate(MainActivity.this, "Colocar senha em “") + rel + "”",
                                ServerService.translate(MainActivity.this, "Crie uma senha para esta pasta. Guarde bem: sem ela, a pasta continua bloqueada na rede."),
                                new PasswordCallback() {
                                    @Override
                                    public void onPassword(String password) {
                                        if (password.length() < 4) {
                                            Toast.makeText(MainActivity.this,
                                                    ServerService.translate(MainActivity.this, "Use pelo menos 4 caracteres"), Toast.LENGTH_SHORT).show();
                                            return;
                                        }
                                        ServerService.setFolderPassword(
                                                MainActivity.this, rel, password);
                                        Toast.makeText(MainActivity.this,
                                                ServerService.translate(MainActivity.this, "Pasta ") + rel + ServerService.translate(MainActivity.this, " protegida"), Toast.LENGTH_SHORT).show();
                                        buildProtectedList();
                                    }
                                });
                    }
                }
            });
            row.addView(action);
            protectedListView.addView(row);
        }
        if (shown == 0) {
            protectedListView.addView(text("Nenhuma pasta neste armazenamento.", 15, MUTED, false));
        }
    }

    private interface PasswordCallback {
        void onPassword(String password);
    }

    private void askPassword(String title, String message, final PasswordCallback callback) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(ServerService.translate(this, "Senha"));
        int pad = dp(20);
        LinearLayout wrapper = new LinearLayout(this);
        wrapper.setPadding(pad, dp(8), pad, 0);
        wrapper.addView(input, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setView(wrapper)
                .setPositiveButton(ServerService.translate(this, "Confirmar"), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        callback.onPassword(input.getText().toString());
                    }
                })
                .setNegativeButton(ServerService.translate(this, "Cancelar"), null)
                .show();
    }

    // ---------- Atualização ----------
    private void requestFileAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (Environment.isExternalStorageManager()) {
                Toast.makeText(this, ServerService.translate(this, "Acesso aos arquivos já permitido"), Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
        } else {
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
        }
    }

    private void refreshUi() {
        refreshBackupUi();
        refreshClientUi();
        int volumeCount = ServerService.storageVolumes(this).size();
        if (lastVolumeCount >= 0 && volumeCount != lastVolumeCount) {
            buildStorageOptions();
            buildProtectedList();
        }
        lastVolumeCount = volumeCount;
        if (statusView == null) return;
        SimpleDateFormat clockFormat = new SimpleDateFormat("HH:mm:ss", Locale.forLanguageTag("pt-BR"));
        String lang = ServerService.language(this);
        Locale locale = "en".equals(lang) ? Locale.US
                : "es".equals(lang) ? Locale.forLanguageTag("es") : Locale.forLanguageTag("pt-BR");
        SimpleDateFormat dateFormat = new SimpleDateFormat("EEE, dd/MM/yyyy", locale);
        Date now = new Date();
        clockView.setText(clockFormat.format(now) + "\n" + dateFormat.format(now));
        clockView.setTextSize(24);

        try {
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int percent = scale > 0 ? Math.round(level * 100f / scale) : -1;
                boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL;
                batteryView.setText((charging ? "" : "") + percent + "%"
                        + (charging ? "\n" + ServerService.translate(this, "carregando") : ""));
            }
        } catch (Exception ignored) {
        }

        refreshStorage();

        pinView.setText(ServerService.translate(this, "Senha de acesso") + ": " + ServerService.pin(this));
        boolean hasAccess = ServerService.hasFileAccess(this);
        permissionButton.setVisibility(hasAccess ? View.GONE : View.VISIBLE);
        String ip = ServerService.localAddress();
        if (ServerService.running) {
            statusView.setText(ServerService.translate(this, "● Servidor ligado"));
            statusView.setTextColor(GREEN);
            if (ip.isEmpty()) {
                addressView.setText("http://127.0.0.1:" + ServerService.PORT
                        + "\n(IP do Wi-Fi não detectado)");
            } else {
                addressView.setText("http://" + ip + ":" + ServerService.PORT);
            }
            toggleButton.setText(ServerService.translate(this, "Desligar servidor"));
            styleButton(toggleButton, true);
        } else {
            statusView.setText(ServerService.translate(this, "○ Servidor desligado"));
            statusView.setTextColor(Color.rgb(217, 119, 6));
            if (ServerService.lastError != null && !ServerService.lastError.isEmpty()) {
                addressView.setText(ServerService.lastError);
            } else {
                addressView.setText(ServerService.translate(this, "Toque em “Ligar servidor” para começar."));
            }
            toggleButton.setText(ServerService.translate(this, "Ligar servidor"));
            styleButton(toggleButton, false);
        }

        String host = ip.isEmpty() ? "IP-do-Dispositivo-Android" : ip;
        accessView.setText(ServerService.translate(this, "Site no navegador do Dispositivo:\nhttp://" + host + ":" + ServerService.PORT
                + "\n\nWindows (Explorador de Arquivos → Mapear unidade de rede):\nhttp://"
                + host + ":" + ServerService.PORT + "/dav"
                + "\n\nGerenciador de arquivos do celular (FTP ou WebDAV, em “armazenamento de rede/remoto”):\nftp://"
                + host + ":" + ServerService.FTP_PORT
                + "\n\nUsuário: nas · Senha: o PIN acima"));
    }

    private void refreshStorage() {
        if (donutView == null) return;
        File rootDir = ServerService.rootDirFor(this);
        try {
            long total;
            long free;
            if (ServerService.ROOT_ALL.equals(ServerService.selectedRoot(this))) {
                total = 0;
                free = 0;
                for (String[] volume : ServerService.storageVolumes(this)) {
                    if (ServerService.ROOT_ALL.equals(volume[1])) continue;
                    String path = volume[1].isEmpty()
                            ? android.os.Environment.getExternalStorageDirectory().getAbsolutePath()
                            : volume[1];
                    try {
                        StatFs stat = new StatFs(path);
                        total += stat.getTotalBytes();
                        free += stat.getAvailableBytes();
                    } catch (Exception ignored) {
                    }
                }
            } else {
                StatFs stat = new StatFs(rootDir.getPath());
                total = stat.getTotalBytes();
                free = stat.getAvailableBytes();
            }
            long used = total - free;
            int percent = total > 0 ? Math.round(used * 100f / total) : 0;
            donutView.setPercent(percent);
            storageTextView.setText(ServerService.translate(this, "● " + formatSize(used) + " usados\n"
                    + "○ " + formatSize(free) + " livres\n"
                    + "Total: " + formatSize(total) + "\n\n"
                    + "Disponível na rede:\n" + ServerService.selectedRootLabel(this)));
        } catch (Exception e) {
            donutView.setPercent(0);
            storageTextView.setText(ServerService.translate(this, "Não consegui ler o armazenamento selecionado."));
        }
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

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // Gráfico de rosca do armazenamento
    private class DonutView extends View {
        private int percent = 0;
        private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DonutView() {
            super(MainActivity.this);
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeCap(Paint.Cap.ROUND);
            textPaint.setColor(DARK);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextAlign(Paint.Align.CENTER);
            subPaint.setColor(MUTED);
            subPaint.setTextAlign(Paint.Align.CENTER);
        }

        void setPercent(int value) {
            if (value != percent) {
                percent = value;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float size = Math.min(getWidth(), getHeight());
            float stroke = size * 0.11f;
            float inset = stroke / 2f + dp(4);
            RectF oval = new RectF(inset, inset, size - inset, size - inset);
            ringPaint.setStrokeWidth(stroke);
            ringPaint.setColor(darkMode ? Color.rgb(40,52,42) : Color.rgb(226,238,226));
            canvas.drawArc(oval, 0, 360, false, ringPaint);
            ringPaint.setColor(percent >= 90 ? Color.rgb(217, 119, 6) : GREEN);
            canvas.drawArc(oval, -90, percent * 3.6f, false, ringPaint);
            textPaint.setTextSize(size * 0.24f);
            canvas.drawText(percent + "%", size / 2f, size / 2f + size * 0.04f, textPaint);
            subPaint.setTextSize(size * 0.11f);
            canvas.drawText(ServerService.translate(MainActivity.this, "usado"), size / 2f, size / 2f + size * 0.18f, subPaint);
        }
    }
}
