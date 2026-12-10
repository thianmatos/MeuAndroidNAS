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
    private TextView mineStatusView;
    private TextView mineAddressView;
    private TextView mineLogView;
    private Button mineToggleButton;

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
            refreshUi();
            if (mineMode) refreshMineUi();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        darkMode = getSharedPreferences("nas", MODE_PRIVATE).getBoolean("tema_escuro", false);
        mineMode = getSharedPreferences("nas", MODE_PRIVATE).getBoolean("modo_mine", false);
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
        int iconId = mineMode ? R.drawable.mine_icon : (darkMode ? R.drawable.splash_icon_dark : R.drawable.splash_icon);
        if (iconId != 0) headerIcon.setImageResource(iconId);
        header.addView(headerIcon, new LinearLayout.LayoutParams(dp(58), dp(58)));
        LinearLayout headerTexts = new LinearLayout(this);
        headerTexts.setOrientation(LinearLayout.VERTICAL);
        headerTexts.setPadding(dp(14), 0, 0, 0);
        TextView title = text(mineMode ? "Meu Android Mine" : "Meu Android NAS", 27, DARK, true);
        TextView subtitle = text(mineMode ? "Servidor Minecraft Bedrock local" : "Seus arquivos na sua rede Wi-Fi", 15, MUTED, false);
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

        TextView splashTitle = text(mineMode ? "Meu Android Mine" : "Meu Android NAS", 30, DARK, true);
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
        frame.addView(splash, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(frame);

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
        String log = MineServer.log();
        if (!log.contentEquals(mineLogView.getText())) mineLogView.setText(log);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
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

    private void showSettings() {
        final String[] options = {
                ServerService.translate(this, "Idioma") + "  🇧🇷 🇺🇸 🇪🇸",
                ServerService.translate(this, "Criar senha de acesso"),
                ServerService.translate(this, "Verificar atualizações"),
                ServerService.translate(this, darkMode ? "Modo claro" : "Modo escuro"),
                mineMode ? "NAS?" : "Mine?"
        };
        new AlertDialog.Builder(this)
                .setTitle(ServerService.translate(this, "Configurações"))
                .setItems(options, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                            showLanguageDialog();
                        } else if (which == 3) {
                            getSharedPreferences("nas", MODE_PRIVATE).edit()
                                    .putBoolean("tema_escuro", !darkMode).apply();
                            recreate();
                        } else if (which == 4) {
                            getSharedPreferences("nas", MODE_PRIVATE).edit()
                                    .putBoolean("modo_mine", !mineMode).apply();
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
        } else {
            statusView.setText(ServerService.translate(this, "○ Servidor desligado"));
            statusView.setTextColor(Color.rgb(217, 119, 6));
            if (ServerService.lastError != null && !ServerService.lastError.isEmpty()) {
                addressView.setText(ServerService.lastError);
            } else {
                addressView.setText(ServerService.translate(this, "Toque em “Ligar servidor” para começar."));
            }
            toggleButton.setText(ServerService.translate(this, "Ligar servidor"));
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
