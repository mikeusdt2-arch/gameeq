package th.geq;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.Random;

public class MainActivity extends Activity {

    private static final String[] BAND_NAMES = {
            "60 Hz (ซับเบส)", "230 Hz (เบส)", "910 Hz (กลาง)",
            "3.6 kHz (ความชัด)", "14 kHz (แหลม)"};

    private static final String[] PRESET_NAMES = {
            "ปกติ", "เกม: ฟังฝีเท้า", "เบสแน่น", "เสียงพูดชัด", "แหลมสดใส"};

    // tenths of dB for 60, 230, 910, 3600, 14000 Hz
    private static final int[][] PRESETS = {
            {0, 0, 0, 0, 0},
            {-40, -20, 0, 40, 30},
            {60, 40, 0, 0, 0},
            {-40, -20, 20, 40, 0},
            {0, 0, 0, 30, 50}};

    private SharedPreferences sp;
    private float density;
    private TextView status;
    private final SeekBar[] bars = new SeekBar[EqService.BANDS];
    private final TextView[] labels = new TextView[EqService.BANDS];
    private Button btnNoise;
    private AudioTrack noise;
    private SharedPreferences.OnSharedPreferenceChangeListener statusListener;

    private int dp(float v) {
        return Math.round(v * density);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences(EqService.PREFS, MODE_PRIVATE);
        density = getResources().getDisplayMetrics().density;

        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(36), dp(16), dp(32));
        sv.addView(root);
        setContentView(sv);

        TextView title = new TextView(this);
        title.setText("EQ เกม");
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(13);
        status.setPadding(0, dp(8), 0, dp(8));
        root.addView(status);

        Switch sw = new Switch(this);
        sw.setText("เปิด EQ");
        sw.setTextSize(18);
        sw.setPadding(0, dp(8), 0, dp(8));
        sw.setChecked(sp.getBoolean(EqService.K_ENABLED, false));
        sw.setOnCheckedChangeListener((v, checked) -> {
            sp.edit().putBoolean(EqService.K_ENABLED, checked).apply();
            Intent i = new Intent(this, EqService.class);
            if (checked) {
                startForegroundService(i);
            } else {
                stopService(i);
            }
        });
        root.addView(sw);
        if (sw.isChecked()) {
            startForegroundService(new Intent(this, EqService.class));
        }

        TextView modeTitle = new TextView(this);
        modeTitle.setText("วิธีที่ใช้ปรับเสียง");
        modeTitle.setTextSize(15);
        modeTitle.setTypeface(Typeface.DEFAULT_BOLD);
        modeTitle.setPadding(0, dp(12), 0, 0);
        root.addView(modeTitle);

        String[] modeNames = {
                "อัตโนมัติ (ลองทุกวิธีตามลำดับ)",
                "วิธี 1: DynamicsProcessing ทั้งเครื่อง",
                "วิธี 2: Equalizer ทั้งเครื่อง",
                "วิธี 3: ต่อทีละแอพ"};
        RadioGroup rg = new RadioGroup(this);
        for (int i = 0; i < modeNames.length; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setId(100 + i);
            rb.setText(modeNames[i]);
            rg.addView(rb);
        }
        rg.check(100 + sp.getInt(EqService.K_MODE, 0));
        rg.setOnCheckedChangeListener((g, id) ->
                sp.edit().putInt(EqService.K_MODE, id - 100).apply());
        root.addView(rg);

        TextView presetTitle = new TextView(this);
        presetTitle.setText("พรีซ็ต");
        presetTitle.setTextSize(15);
        presetTitle.setTypeface(Typeface.DEFAULT_BOLD);
        presetTitle.setPadding(0, dp(12), 0, 0);
        root.addView(presetTitle);

        HorizontalScrollView hs = new HorizontalScrollView(this);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < PRESET_NAMES.length; i++) {
            final int[] p = PRESETS[i];
            Button pb = new Button(this);
            pb.setText(PRESET_NAMES[i]);
            pb.setOnClickListener(v -> setGains(p));
            row.addView(pb);
        }
        hs.addView(row);
        root.addView(hs);

        for (int i = 0; i < EqService.BANDS; i++) {
            final int idx = i;
            TextView lb = new TextView(this);
            lb.setTextSize(14);
            lb.setPadding(0, dp(10), 0, 0);
            SeekBar sb = new SeekBar(this);
            sb.setMax(300);
            int g = sp.getInt(EqService.K_GAIN + i, 0);
            sb.setProgress(g + 150);
            labels[i] = lb;
            bars[i] = sb;
            updateLabel(i, g);
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                    int val = progress - 150;
                    updateLabel(idx, val);
                    if (fromUser) {
                        sp.edit().putInt(EqService.K_GAIN + idx, val).apply();
                    }
                }

                @Override
                public void onStartTrackingTouch(SeekBar s) {
                }

                @Override
                public void onStopTrackingTouch(SeekBar s) {
                }
            });
            root.addView(lb);
            root.addView(sb);
        }

        Button reset = new Button(this);
        reset.setText("รีเซ็ตทุกแถบเป็น 0");
        reset.setOnClickListener(v -> setGains(PRESETS[0]));
        root.addView(reset);

        btnNoise = new Button(this);
        btnNoise.setText("▶ เล่นเสียงทดสอบ");
        btnNoise.setOnClickListener(v -> {
            if (noise != null) {
                stopNoise();
            } else {
                startNoise();
            }
        });
        root.addView(btnNoise);

        TextView help = new TextView(this);
        help.setTextSize(13);
        help.setPadding(0, dp(16), 0, 0);
        help.setText("วิธีทดสอบว่า EQ ทำงานบนเครื่องนี้ไหม\n"
                + "1) เปิดสวิตช์ EQ แล้วดูสถานะด้านบน\n"
                + "2) กด \"เล่นเสียงทดสอบ\" (เสียงซ่า) เบาเสียงมือถือก่อน\n"
                + "3) ดันแถบ 60 Hz ขึ้นสุด แล้วฟังว่าเสียงเปลี่ยนไหม ลองแถบ 14 kHz ด้วย\n"
                + "4) ถ้าไม่เปลี่ยน ให้สลับวิธีด้านบนทีละแบบ\n\n"
                + "ถ้าเสียงแตก ให้ลดแถบที่ดันขึ้น\n"
                + "ค่าพรีซ็ตเป็นค่าเริ่มต้นที่กะไว้ ไม่ได้มาจากการวัดเสียงของเกมใด ปรับตามหูตัวเอง\n"
                + "ถ้าระบบปิดแอพนี้ใน background EQ จะหยุด ให้ตั้งแบตเตอรี่ของแอพเป็น \"ไม่จำกัด\"");
        root.addView(help);
    }

    @Override
    protected void onResume() {
        super.onResume();
        statusListener = (p, key) -> {
            if (EqService.K_STATUS.equals(key)) {
                runOnUiThread(this::showStatus);
            }
        };
        sp.registerOnSharedPreferenceChangeListener(statusListener);
        showStatus();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (statusListener != null) {
            sp.unregisterOnSharedPreferenceChangeListener(statusListener);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopNoise();
    }

    private void showStatus() {
        status.setText(sp.getString(EqService.K_STATUS, "ยังไม่ได้เริ่ม เปิดสวิตช์ EQ ด้านล่าง"));
    }

    private void updateLabel(int i, int tenths) {
        labels[i].setText(BAND_NAMES[i] + ": "
                + String.format(Locale.US, "%+.1f dB", tenths / 10f));
    }

    private void setGains(int[] g) {
        SharedPreferences.Editor ed = sp.edit();
        for (int i = 0; i < EqService.BANDS; i++) {
            ed.putInt(EqService.K_GAIN + i, g[i]);
            bars[i].setProgress(g[i] + 150);
            updateLabel(i, g[i]);
        }
        ed.apply();
    }

    private void startNoise() {
        try {
            int rate = 44100;
            int frames = rate * 2;
            short[] pcm = new short[frames];
            Random r = new Random(1);
            for (int i = 0; i < frames; i++) {
                pcm[i] = (short) ((r.nextFloat() * 2f - 1f) * 6000f);
            }
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(frames * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build();
            t.write(pcm, 0, frames);
            t.setLoopPoints(0, frames, -1);
            t.play();
            noise = t;
            btnNoise.setText("■ หยุดเสียงทดสอบ");
        } catch (Throwable e) {
            Toast.makeText(this, "เล่นเสียงทดสอบไม่ได้: " + e.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void stopNoise() {
        if (noise == null) return;
        try {
            noise.stop();
            noise.release();
        } catch (Throwable ignored) {
        }
        noise = null;
        if (btnNoise != null) btnNoise.setText("▶ เล่นเสียงทดสอบ");
    }
}
