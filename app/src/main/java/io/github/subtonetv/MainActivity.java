package io.github.subtonetv;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Toast;

public final class MainActivity extends Activity implements BassService.Listener {
    private static final String[] PROFILES = {"Мягкий", "Баланс", "Кино", "Музыка", "Глубокий"};
    private static final int[] GAINS = {2, 3, 5, 4, 6};
    private static final int[] CUTOFFS = {70, 80, 80, 100, 60};
    private SharedPreferences prefs;
    private Dashboard panel;
    private BassCheck check;
    private int gain, frequency;
    private boolean players, testing;
    private String testMessage;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        gain = clamp(prefs.getInt("gain", 3), 1, 9);
        frequency = clamp(prefs.getInt("hz", 80) / 10, 4, 16) * 10;
        players = prefs.getBoolean("players", false);
        panel = new Dashboard(this);
        panel.setAction(this::select);
        check = new BassCheck(this, (playing, message) -> {
            testing = playing;
            testMessage = playing ? message : null;
            if (message != null && !message.isEmpty() && !playing) {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            }
            render();
        });
        setContentView(panel);
        render();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) return;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars != null) {
                bars.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                bars.hide(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @Override protected void onStart() {
        super.onStart();
        BassService.listen(this);
    }

    @Override protected void onStop() {
        check.stop();
        BassService.unlisten(this);
        super.onStop();
    }

    @Override public void onState(BassService.State state) { render(); }

    private void render() {
        int index = profileIndex();
        panel.render(BassService.state(), gain, frequency, players, testMessage,
                index < 0 ? "Свой" : PROFILES[index]);
    }

    private int profileIndex() {
        for (int i = 0; i < PROFILES.length; i++) {
            if (gain == GAINS[i] && frequency == CUTOFFS[i]) return i;
        }
        return -1;
    }

    private void applySettings() {
        prefs.edit().putInt("gain", gain).putInt("hz", frequency)
                .putBoolean("players", players).apply();
        if (BassService.state().running) BassService.configure(this, gain, frequency, players);
        render();
    }

    private void power(boolean turnOn) {
        if (turnOn == BassService.state().running) return;
        if (testing) check.stop();
        if (!turnOn) {
            BassService.stop(this);
        } else {
            BassService.configure(this, gain, frequency, players);
            if (Build.VERSION.SDK_INT >= 33 && !prefs.getBoolean("asked", false)
                    && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                       != PackageManager.PERMISSION_GRANTED) {
                prefs.edit().putBoolean("asked", true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        }
    }

    private void select(int row, int direction) {
        switch (row) {
            case Dashboard.POWER:
                power(direction == 0 ? !BassService.state().running : direction > 0);
                return;
            case Dashboard.CHECK:
                if (testing) check.stop();
                else check.start();
                return;
            case Dashboard.HELP:
                if (testing) check.stop();
                Guide.show(this);
                return;
            case Dashboard.MODE:
                boolean next = direction == 0 ? !players : direction > 0;
                if (players == next) return;
                if (testing) check.stop();
                players = next;
                break;
            case Dashboard.PROFILE:
                if (direction == 0) {
                    pick(row);
                    return;
                }
                int index = profileIndex();
                if (index < 0) index = direction > 0 ? 0 : PROFILES.length - 1;
                else index = Math.floorMod(index + direction, PROFILES.length);
                gain = GAINS[index];
                frequency = CUTOFFS[index];
                break;
            case Dashboard.GAIN:
            case Dashboard.FREQUENCY:
                if (direction == 0) {
                    pick(row);
                    return;
                }
                if (row == Dashboard.GAIN) gain = clamp(gain + direction, 1, 9);
                else frequency = clamp(frequency + direction * 10, 40, 160);
                break;
            default: return;
        }
        applySettings();
    }

    private void pick(int row) {
        boolean profile = row == Dashboard.PROFILE;
        boolean level = row == Dashboard.GAIN;
        String[] options = new String[profile ? PROFILES.length : level ? 9 : 13];
        for (int i = 0; i < options.length; i++) {
            options[i] = profile ? PROFILES[i] + "     +" + GAINS[i] + " дБ  ·  " + CUTOFFS[i] + " Гц"
                    : level ? "+" + (i + 1) + " дБ" : (40 + i * 10) + " Гц";
        }
        int current = profile ? profileIndex() : level ? gain - 1 : (frequency - 40) / 10;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(profile ? "Профиль" : level ? "Усиление баса" : "Частота среза")
                .setSingleChoiceItems(options, current, (d, i) -> {
                    if (profile) {
                        gain = GAINS[i];
                        frequency = CUTOFFS[i];
                    } else if (level) gain = i + 1;
                    else frequency = 40 + i * 10;
                    applySettings();
                    d.dismiss();
                }).create();
        dialog.show();
        dialog.getListView().requestFocus();
        dialog.getListView().setSelection(Math.max(0, current));
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
