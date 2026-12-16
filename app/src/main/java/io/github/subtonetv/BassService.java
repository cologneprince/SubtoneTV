package io.github.subtonetv;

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
import android.graphics.drawable.Icon;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.audiofx.AudioEffect;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.regex.Pattern;

import io.github.subtonetv.audio.BassEngine;

/** Main-thread commands and UI state. All effect operations run on the audio worker. */
public final class BassService extends Service {
    private static final String TAG = "BassService";
    private static final String CHANNEL = "bass_processing";
    private static final String STOP = "io.github.subtonetv.STOP";
    private static final String REQUEST = "request";
    private static final String GAIN = "gainDb", PLAYERS = "players";
    private static final int MAX_GAIN_DB = 9;
    private static final int NOTIFICATION_ID = 1;
    private static final int MAX_SESSIONS = 8;
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:[.][A-Za-z][A-Za-z0-9_]*)+");
    private static final String WAIT = "Заново откройте фильм или музыку в совместимом плеере.";
    private static final String AUTO_WAIT = "Общий микс оставлен без изменений. Заново откройте фильм или музыку в совместимом плеере.";

    public enum Status { OFF, STARTING, WAITING, ACTIVE, ERROR }

    private static final class Config {
        final int gain;
        final boolean players;

        Config(int gain, boolean players) {
            this.gain = gain;
            this.players = players;
        }
    }

    public static final class State {
        public final Status status;
        public final boolean running, active, players, direct;
        public final int gainDb, sessions;
        public final float effectiveGainDb;
        public final String mode, detail;

        private State(Status status, Config config, String detail, BassEngine.Result result, int count) {
            this.status = status;
            this.running = status != Status.OFF && status != Status.ERROR;
            this.active = status == Status.ACTIVE;
            this.players = config != null && config.players;
            this.direct = status == Status.WAITING || count > 0;
            this.gainDb = config == null ? 0 : config.gain;
            this.detail = detail;
            this.sessions = count;
            this.mode = result == null ? "Off" : result.mode;
            this.effectiveGainDb = result == null ? 0 : result.gainDb;
        }
    }

    public interface Listener {
        void onState(State state);
    }

    private static final State OFF = new State(Status.OFF, null, "Обработка выключена.", null, 0);
    private static final Set<Listener> listeners = new CopyOnWriteArraySet<>();
    private static State current = OFF;
    private static long latestRequest;

    public static State state() { return current; }

    public static void listen(Listener listener) {
        listeners.add(listener);
        listener.onState(current);
    }

    public static void unlisten(Listener listener) { listeners.remove(listener); }

    private static void publish(State state) {
        current = state;
        for (Listener listener : listeners) listener.onState(state);
    }

    public static void configure(Context context, int gainDb, boolean players) {
        if (gainDb <= 0) {
            stop(context);
            return;
        }
        Config config = new Config(Math.min(gainDb, MAX_GAIN_DB), players);
        Intent intent = new Intent(context, BassService.class).putExtra(REQUEST, ++latestRequest)
                .putExtra(GAIN, config.gain).putExtra(PLAYERS, players);
        try {
            if (current.running) context.startService(intent);
            else context.startForegroundService(intent);
        } catch (RuntimeException e) {
            Log.e(TAG, "Cannot start processing", e);
            context.stopService(intent);
            publish(new State(Status.ERROR, config, "Android не разрешил запуск службы.", null, 0));
            return;
        }
        if (!current.running || current.players != players) {
            publish(new State(Status.STARTING, config, "Подключение эффекта…", null, 0));
        }
    }

    public static void stop(Context context) {
        ++latestRequest;
        if (current.running) {
            // Queue after any pending foreground start, even on a very fast double press.
            try {
                context.startService(new Intent(context, BassService.class).setAction(STOP));
            } catch (RuntimeException e) {
                Log.w(TAG, "Cannot queue stop", e);
                context.stopService(new Intent(context, BassService.class));
            }
        }
        publish(OFF);
    }

    // A rapid off/on cycle must release the old effects before attaching the new ones.
    private static HandlerThread audioThread;
    private static int serviceCount;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Handler worker;
    private AudioManager audio;
    private boolean registered;
    private String notificationText;
    private int lastStart;
    private long request;
    private volatile Config requested;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        if (audioThread == null) {
            audioThread = new HandlerThread("SubtoneAudio");
            audioThread.start();
        }
        serviceCount++;
        worker = new Handler(audioThread.getLooper());
        audio = getSystemService(AudioManager.class);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStart = startId;
        if (intent != null && STOP.equals(intent.getAction())) {
            request = latestRequest;
            finish(OFF);
            return START_NOT_STICKY;
        }
        request = intent == null ? latestRequest : intent.getLongExtra(REQUEST, 0);
        // A queued command can also arrive after the process has been recreated.
        latestRequest = Math.max(latestRequest, request);
        SharedPreferences saved = getSharedPreferences(CHANNEL, MODE_PRIVATE);
        Config next = intent == null
                ? new Config(saved.getInt(GAIN, 0), saved.getBoolean(PLAYERS, false))
                : new Config(intent.getIntExtra(GAIN, 0), intent.getBooleanExtra(PLAYERS, false));
        if (next.gain < 1 || next.gain > MAX_GAIN_DB) {
            finish(OFF);
            return START_NOT_STICKY;
        }
        try {
            if (notificationText == null) {
                NotificationChannel channel = new NotificationChannel(CHANNEL,
                        "Обработка звука", NotificationManager.IMPORTANCE_LOW);
                getSystemService(NotificationManager.class).createNotificationChannel(channel);
                foreground("Подключение эффекта…");
                outputs = outputIds();
                audio.registerAudioDeviceCallback(devices, main);
            }
            // Register before probing the mix, so an OPEN arriving during the
            // probe is queued on the same worker and cannot be missed.
            listenForPlayers(true);
        } catch (RuntimeException e) {
            Log.e(TAG, "Service setup failed", e);
            finish(new State(Status.ERROR, next, "Не удалось запустить обработку звука.", null, 0));
            return START_NOT_STICKY;
        }
        // Restore the active settings only on a system-initiated sticky-service restart.
        saved.edit().putInt(GAIN, next.gain).putBoolean(PLAYERS, next.players).apply();
        requested = next;
        worker.post(configureEffects);
        return START_STICKY;
    }

    private void foreground(String text) {
        if (text.equals(notificationText)) return;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, BassService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat).setContentTitle(getString(R.string.app_name))
                .setContentText(text).setContentIntent(open)
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this,
                        android.R.drawable.ic_delete), "Выключить", stop).build());
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        Notification notification = builder.build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
        notificationText = text;
    }

    private void finish(State terminal) {
        if (!stopSelfResult(lastStart)) return; // A newer command is already in transit.
        requested = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        publish(terminal);
    }

    @Override public void onDestroy() {
        requested = null;
        listenForPlayers(false);
        if (audio != null) audio.unregisterAudioDeviceCallback(devices);
        main.removeCallbacksAndMessages(null);
        worker.removeCallbacksAndMessages(null);
        worker.post(() -> {
            releaseAll();
            main.post(() -> {
                if (--serviceCount == 0) {
                    audioThread.quitSafely();
                    audioThread = null;
                }
            });
        });
        if (current.running && request == latestRequest) publish(OFF);
        super.onDestroy();
    }

    private Set<Integer> outputs;

    private Set<Integer> outputIds() {
        Set<Integer> ids = new HashSet<>();
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            ids.add(device.getId());
        }
        return ids;
    }

    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { changed(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { changed(); }

        private void changed() {
            if (requested == null) return;
            Set<Integer> next = outputIds();
            if (next.equals(outputs)) return; // Also filters the initial device snapshot.
            outputs = next;
            worker.removeCallbacks(reconnect);
            worker.postDelayed(reconnect, 450);
        }
    };

    private void listenForPlayers(boolean enable) {
        if (enable == registered) return;
        if (enable) {
            IntentFilter filter = new IntentFilter(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
            filter.addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
            int flags = Build.VERSION.SDK_INT >= 33 ? RECEIVER_EXPORTED : 0;
            registerReceiver(receiver, filter, flags);
        } else {
            unregisterReceiver(receiver);
        }
        registered = enable;
    }

    // These broadcasts are public. They cannot start the service or change the gain.
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        private long window;
        private int opened;

        @Override public void onReceive(Context context, Intent intent) {
            if (!registered || isInitialStickyBroadcast()) return;
            boolean open = AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION.equals(intent.getAction());
            if (!open && !AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION.equals(intent.getAction())) return;
            int id;
            String owner;
            try {
                id = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0);
                owner = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME);
                if (id <= 0 || owner == null || owner.length() > 255 || !PACKAGE.matcher(owner).matches()) return;
                if (Build.VERSION.SDK_INT >= 34) {
                    String sender = getSentFromPackage();
                    if (sender != null && !sender.equals(owner)) return;
                }
            } catch (RuntimeException malformedExtras) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (now - window >= 2000) {
                opened = 0;
                window = now;
            }
            if (open && ++opened > 2 * MAX_SESSIONS) return;
            worker.post(() -> playerEvent(id, owner, open));
        }
    };

    // Everything below runs on the audio worker, except the explicit main.post callback.
    private static final class Session {
        final String owner;
        BassEngine engine = new BassEngine();
        BassEngine.Result result;

        Session(String owner) { this.owner = owner; }
    }

    private final Map<Integer, Session> sessions = new LinkedHashMap<>();
    private Config applied;

    private void releaseAll() {
        for (Session session : sessions.values()) session.engine.close();
        sessions.clear();
    }

    private final Runnable configureEffects = () -> {
        Config next = requested;
        // Consume the latest slider position without postponing earlier player open/close events.
        if (next == null || next == applied) return;
        if (applied == null || next.players != applied.players) {
            // Keep live player IDs across mode changes. Their OPEN event may
            // never be repeated until the current track has finished.
            if (sessions.containsKey(0)) releaseAll();
            if (!next.players && sessions.isEmpty()) sessions.put(0, new Session(""));
        }
        applied = next;
        update(false);
    };

    private final Runnable reconnect = () -> {
        if (requested == null || applied == null) return;
        if (!sessions.isEmpty()) update(true);
        else if (!applied.players) {
            sessions.put(0, new Session(""));
            update(false);
        }
    };

    private void playerEvent(int id, String owner, boolean open) {
        // There is either one mix effect or a set of player effects, never both.
        if (requested == null || applied == null || sessions.containsKey(0)) return;
        Session existing = sessions.get(id);
        if (open) {
            if (existing != null || sessions.size() >= MAX_SESSIONS) return;
            Session session = new Session(owner);
            String error = apply(id, session);
            if (error == null) sessions.put(id, session);
            report(error);
        } else if (existing != null && owner.equals(existing.owner)) {
            sessions.remove(id).engine.close();
            report(null);
        }
    }

    private String apply(int id, Session session) {
        session.result = session.engine.apply(id, applied.gain);
        if (session.result.active) return null;
        session.engine.close();
        return session.result.detail;
    }

    private void update(boolean reset) {
        String error = null;
        Iterator<Map.Entry<Integer, Session>> it = sessions.entrySet().iterator();
        while (it.hasNext()) {
            // Skip stale slider work between sessions. A route change still needs every rebind.
            if (requested == null || (!reset && requested != applied)) return;
            Map.Entry<Integer, Session> entry = it.next();
            Session session = entry.getValue();
            if (reset) {
                session.engine.close();
                session.engine = new BassEngine();
            }
            int id = entry.getKey();
            String failure = apply(id, session);
            if (failure != null) {
                it.remove();
                // The mix is optional. Keep listening for direct player
                // sessions even on Android 8 and devices without static EQ.
                if (id != 0) error = failure;
            }
        }
        report(error);
    }

    private final Runnable healthCheck = new Runnable() {
        @Override public void run() {
            if (requested == null) return;
            int before = sessions.size();
            Iterator<Session> it = sessions.values().iterator();
            while (it.hasNext()) {
                Session session = it.next();
                if (!session.engine.isActive()) {
                    session.engine.close();
                    it.remove();
                }
            }
            if (sessions.size() != before) report("Android отключил эффект. Проверьте другие эквалайзеры.");
            else if (before > 0) worker.postDelayed(this, 5000);
        }
    };

    private void report(String error) {
        worker.removeCallbacks(healthCheck);
        Config config = applied;
        State state;
        if (sessions.isEmpty()) {
            state = new State(Status.WAITING, config,
                    error == null ? (config.players ? WAIT : AUTO_WAIT) : error, null, 0);
        } else {
            worker.postDelayed(healthCheck, 5000);
            BassEngine.Result result = sessions.values().iterator().next().result;
            int players = sessions.containsKey(0) ? 0 : sessions.size();
            state = new State(Status.ACTIVE, config, result.detail, result, players);
        }
        main.post(() -> {
            if (config != requested || request != latestRequest) return;
            if (!state.running) {
                finish(state);
                return;
            }
            try {
                foreground(!state.active ? "Ожидание плеера" : state.direct
                        ? "Подключено сеансов — " + state.sessions : "Эффект подключён к общему миксу");
            } catch (RuntimeException e) {
                Log.e(TAG, "Cannot maintain foreground service", e);
                finish(new State(Status.ERROR, config, "Служба остановлена системой.", null, 0));
                return;
            }
            publish(state);
        });
    }
}
