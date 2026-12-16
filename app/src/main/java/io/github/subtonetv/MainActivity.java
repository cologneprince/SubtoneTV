package io.github.subtonetv;

import android.Manifest;
import android.app.Activity;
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
    private SharedPreferences prefs;
    private Dashboard panel;
    private BassCheck check;
    private int gain;
    private boolean players, testing;
    private String testMessage;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        gain = clamp(prefs.getInt("gain", 3), 1, 9);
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
        panel.render(BassService.state(), gain, players, testMessage);
    }

    private void applySettings() {
        prefs.edit().putInt("gain", gain).putBoolean("players", players).apply();
        if (BassService.state().running) BassService.configure(this, gain, players);
        render();
    }

    private void power(boolean turnOn) {
        if (turnOn == BassService.state().running) return;
        if (testing) check.stop();
        if (!turnOn) {
            BassService.stop(this);
        } else {
            BassService.configure(this, gain, players);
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
            case Dashboard.GAIN:
                // Compare against the original signal without losing the setting.
                if (direction == 0) {
                    power(!BassService.state().running);
                    return;
                }
                int value = clamp(gain + direction, 1, 9);
                if (gain == value) return;
                gain = value;
                break;
            default: return;
        }
        applySettings();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
