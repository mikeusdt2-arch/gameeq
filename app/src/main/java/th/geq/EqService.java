package th.geq;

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
import android.content.pm.ServiceInfo;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.Equalizer;
import android.os.Build;
import android.os.IBinder;

import java.util.HashMap;
import java.util.Map;

public class EqService extends Service
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    static final String PREFS = "gameeq";
    static final String K_ENABLED = "enabled";
    static final String K_MODE = "mode";       // 0 auto, 1 DynamicsProcessing, 2 Equalizer global, 3 per-app
    static final String K_STATUS = "status";
    static final String K_GAIN = "g";          // g0..g4, in tenths of dB

    static final int BANDS = 5;
    static final float[] CENTER_HZ = {60f, 230f, 910f, 3600f, 14000f};
    static final float[] CUTOFF_HZ = {120f, 480f, 1900f, 7000f, 20000f};

    private static final String CHANNEL = "eq";

    private SharedPreferences sp;
    private DynamicsProcessing dp;
    private Equalizer geq;
    private final Map<Integer, Equalizer> sessionEq = new HashMap<>();
    private BroadcastReceiver sessionReceiver;
    private final StringBuilder trace = new StringBuilder();

    static int[] readGains(SharedPreferences prefs) {
        int[] g = new int[BANDS];
        for (int i = 0; i < BANDS; i++) {
            g[i] = Math.max(-150, Math.min(150, prefs.getInt(K_GAIN + i, 0)));
        }
        return g;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onCreate() {
        super.onCreate();
        sp = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.registerOnSharedPreferenceChangeListener(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startAsForeground();
        rebuild();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        try {
            sp.unregisterOnSharedPreferenceChangeListener(this);
        } catch (Throwable ignored) {
        }
        releaseAll();
        sp.edit().putString(K_STATUS, "EQ ปิดอยู่").apply();
        super.onDestroy();
    }

    private void startAsForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(new NotificationChannel(
                    CHANNEL, "EQ", NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setContentTitle("EQ เกม กำลังทำงาน")
                .setContentText("แตะเพื่อเปิดแอพ")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(1, n);
        }
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        if (key == null || K_STATUS.equals(key)) return;
        if (key.startsWith(K_GAIN)) {
            applyGains();
        } else if (K_ENABLED.equals(key) || K_MODE.equals(key)) {
            rebuild();
        }
    }

    private void setStatus(String s) {
        sp.edit().putString(K_STATUS, s).apply();
    }

    private void note(String s) {
        trace.append(s).append('\n');
    }

    // ------------------------------------------------------------------ engine

    private void rebuild() {
        releaseAll();
        trace.setLength(0);
        if (!sp.getBoolean(K_ENABLED, false)) {
            setStatus("EQ ปิดอยู่");
            return;
        }
        int mode = sp.getInt(K_MODE, 0);
        String used = null;
        if (mode == 0 || mode == 1) {
            if (tryDynamics()) used = "DynamicsProcessing (เสียงรวมทั้งเครื่อง)";
        }
        if (used == null && (mode == 0 || mode == 2)) {
            if (tryGlobalEqualizer()) used = "Equalizer (เสียงรวมทั้งเครื่อง)";
        }
        if (used == null && (mode == 0 || mode == 3)) {
            if (startSessionListener()) used = "Equalizer ต่อทีละแอพ (รอแอพส่งรหัสเสียง)";
        }
        String head = used != null
                ? "กำลังใช้: " + used
                : "ใช้งานไม่ได้ในวิธีที่เลือก";
        setStatus(head + "\n" + trace.toString().trim());
    }

    private void releaseAll() {
        if (dp != null) {
            try {
                dp.release();
            } catch (Throwable ignored) {
            }
            dp = null;
        }
        if (geq != null) {
            try {
                geq.release();
            } catch (Throwable ignored) {
            }
            geq = null;
        }
        for (Equalizer e : sessionEq.values()) {
            try {
                e.release();
            } catch (Throwable ignored) {
            }
        }
        sessionEq.clear();
        if (sessionReceiver != null) {
            try {
                unregisterReceiver(sessionReceiver);
            } catch (Throwable ignored) {
            }
            sessionReceiver = null;
        }
    }

    private void applyGains() {
        try {
            if (dp != null) applyDynamics(dp);
            if (geq != null) applyEqualizer(geq);
            for (Equalizer e : sessionEq.values()) applyEqualizer(e);
        } catch (Throwable t) {
            note("ปรับค่าไม่สำเร็จ: " + t.getMessage());
        }
    }

    // --- method 1: DynamicsProcessing on the global output mix (Android 9+)

    private boolean tryDynamics() {
        if (Build.VERSION.SDK_INT < 28) {
            note("DynamicsProcessing: ต้องใช้ Android 9 ขึ้นไป");
            return false;
        }
        DynamicsProcessing d = null;
        try {
            DynamicsProcessing.Config cfg = new DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION, 2,
                    true, BANDS, false, 0, false, 0, false).build();
            d = new DynamicsProcessing(0, 0, cfg);
            if (!d.hasControl()) {
                note("DynamicsProcessing: สร้างได้ แต่ไม่ได้สิทธิ์ควบคุม");
                d.release();
                return false;
            }
            applyDynamics(d);
            int r = d.setEnabled(true);
            if (r != AudioEffect.SUCCESS) {
                note("DynamicsProcessing: เปิดใช้ไม่สำเร็จ (รหัส " + r + ")");
                d.release();
                return false;
            }
            dp = d;
            note("DynamicsProcessing: สร้างและเปิดใช้สำเร็จ");
            return true;
        } catch (Throwable t) {
            note("DynamicsProcessing: ล้มเหลว (" + t.getClass().getSimpleName()
                    + ": " + t.getMessage() + ")");
            if (d != null) {
                try {
                    d.release();
                } catch (Throwable ignored) {
                }
            }
            return false;
        }
    }

    private void applyDynamics(DynamicsProcessing d) {
        int[] g = readGains(sp);
        for (int b = 0; b < BANDS; b++) {
            d.setPreEqBandAllChannelsTo(b,
                    new DynamicsProcessing.EqBand(true, CUTOFF_HZ[b], g[b] / 10f));
        }
    }

    // --- method 2: classic Equalizer on the global output mix (session 0)

    private boolean tryGlobalEqualizer() {
        Equalizer e = null;
        try {
            e = new Equalizer(0, 0);
            if (!e.hasControl()) {
                note("Equalizer ทั้งเครื่อง: สร้างได้ แต่ไม่ได้สิทธิ์ควบคุม");
                e.release();
                return false;
            }
            applyEqualizer(e);
            int r = e.setEnabled(true);
            if (r != AudioEffect.SUCCESS) {
                note("Equalizer ทั้งเครื่อง: เปิดใช้ไม่สำเร็จ (รหัส " + r + ")");
                e.release();
                return false;
            }
            geq = e;
            note("Equalizer ทั้งเครื่อง: สร้างและเปิดใช้สำเร็จ (" + e.getNumberOfBands() + " แถบในเครื่อง)");
            return true;
        } catch (Throwable t) {
            note("Equalizer ทั้งเครื่อง: ล้มเหลว (" + t.getClass().getSimpleName()
                    + ": " + t.getMessage() + ")");
            if (e != null) {
                try {
                    e.release();
                } catch (Throwable ignored) {
                }
            }
            return false;
        }
    }

    private static float gainAt(float hz, int[] g) {
        if (hz <= CENTER_HZ[0]) return g[0] / 10f;
        if (hz >= CENTER_HZ[BANDS - 1]) return g[BANDS - 1] / 10f;
        for (int i = 0; i < BANDS - 1; i++) {
            if (hz <= CENTER_HZ[i + 1]) {
                double t = (Math.log(hz) - Math.log(CENTER_HZ[i]))
                        / (Math.log(CENTER_HZ[i + 1]) - Math.log(CENTER_HZ[i]));
                return (float) ((g[i] * (1 - t) + g[i + 1] * t) / 10.0);
            }
        }
        return 0f;
    }

    private void applyEqualizer(Equalizer e) {
        int[] g = readGains(sp);
        short n = e.getNumberOfBands();
        short[] range = e.getBandLevelRange();
        for (short b = 0; b < n; b++) {
            float hz = e.getCenterFreq(b) / 1000f;
            int mb = Math.round(gainAt(hz, g) * 100f);
            mb = Math.max(range[0], Math.min(range[1], mb));
            e.setBandLevel(b, (short) mb);
        }
    }

    // --- method 3: attach to audio sessions that apps announce

    private boolean startSessionListener() {
        try {
            sessionReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent i) {
                    int sid = i.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1);
                    if (sid < 0) return;
                    String action = i.getAction();
                    if (AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION.equals(action)) {
                        attachSession(sid, i.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME));
                    } else if (AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION.equals(action)) {
                        detachSession(sid);
                    }
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
            f.addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(sessionReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(sessionReceiver, f);
            }
            note("ต่อทีละแอพ: กำลังรอรหัสเสียง (เกมส่วนใหญ่ไม่ส่ง)");
            return true;
        } catch (Throwable t) {
            note("ต่อทีละแอพ: ล้มเหลว (" + t.getMessage() + ")");
            sessionReceiver = null;
            return false;
        }
    }

    private void attachSession(int sid, String pkg) {
        if (sessionEq.containsKey(sid)) return;
        try {
            Equalizer e = new Equalizer(0, sid);
            applyEqualizer(e);
            e.setEnabled(true);
            sessionEq.put(sid, e);
            setStatus("กำลังใช้: Equalizer ต่อทีละแอพ\nเชื่อมแล้ว " + sessionEq.size()
                    + " แอพ (ล่าสุด " + pkg + ")");
        } catch (Throwable t) {
            note("เชื่อมกับ " + pkg + " ไม่ได้: " + t.getMessage());
        }
    }

    private void detachSession(int sid) {
        Equalizer e = sessionEq.remove(sid);
        if (e != null) {
            try {
                e.release();
            } catch (Throwable ignored) {
            }
        }
    }
          }
