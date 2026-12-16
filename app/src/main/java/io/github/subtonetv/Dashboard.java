package io.github.subtonetv;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import java.util.Locale;

/** TV layout in a 1280 x 720 design space with a 5% title-safe margin. */
final class Dashboard extends ViewGroup {
    static final int POWER = 0, GAIN = 1, MODE = 2, CHECK = 3, HELP = 4;
    private static final int WHITE = 0xfff5f8ff, DIM = 0xffa8bad0, MINT = 0xff65eadc,
            AMBER = 0xffffc47d, INK = 0xff092028;
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    private static final int[][] BOX = {
        {686, 138, 530, 87}, {686, 241, 530, 166}, {686, 423, 530, 93},
        {686, 532, 257, 82}, {959, 532, 257, 82}
    };
    private static final String[] LABELS = {"Обработка", "Усиление", "Режим", "Тест баса", "Подключение"};
    private static final String[] STATUS = {"Выключено", "Подключение", "Ожидание плеера",
            "Эффект включён", "Эффект недоступен"};

    interface Action { void select(int row, int direction); }
    private Action action;
    private final Tile[] tiles = new Tile[BOX.length];
    private final TextView note;
    private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path wave = new Path();
    private final Shader glow = new RadialGradient(306, 370, 480, 0xff112940, 0x000a1221, Shader.TileMode.CLAMP);
    private final Shader spectrum = new LinearGradient(0, 0, 670, 0,
            new int[]{0x0041dfdb,0xbe42edd6,0xff81f6e9,0xff4c9cf5,0xaa6f70fb,0x006365ec},
            new float[]{0,.15f,.38f,.63f,.85f,1}, Shader.TileMode.CLAMP);
    private float scale;
    private int dx, dy, gain;
    private boolean players, testing;
    private String testMessage;
    private BassService.State state;
    private int tone;
    private String title;

    Dashboard(Context context) {
        super(context);
        setWillNotDraw(false);
        setBackgroundColor(0xff080e19);
        note = new TextView(context);
        note.setTextColor(DIM);
        note.setIncludeFontPadding(false);
        note.setLineSpacing(0, 1.11f);
        note.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(note);
        for (int i = 0; i < tiles.length; i++) {
            tiles[i] = new Tile(context, i);
            addView(tiles[i]);
        }
        for (int i = 0; i < tiles.length; i++) {
            tiles[i].setNextFocusUpId(tiles[i == HELP ? MODE : Math.max(0, i - 1)].getId());
            tiles[i].setNextFocusDownId(tiles[i >= CHECK ? i : i + 1].getId());
            tiles[i].setNextFocusLeftId(tiles[i == HELP ? CHECK : i].getId());
            tiles[i].setNextFocusRightId(tiles[i == CHECK ? HELP : i].getId());
        }
        tiles[POWER].requestFocus();
    }

    void setAction(Action action) { this.action = action; }

    void render(BassService.State state, int gain, boolean players, String testMessage) {
        boolean rebuild = this.gain != gain;
        this.state = state;
        this.gain = gain;
        this.players = players;
        this.testMessage = testMessage;
        testing = testMessage != null;
        tone = state.active ? MINT : state.status == BassService.Status.ERROR ? AMBER : DIM;
        if (rebuild) shape();
        String text;
        if (testing) {
            title = testMessage;
            text = "Три тихих импульса. Сравните звучание с обработкой и без неё при одинаковой громкости.";
        } else if (state.status == BassService.Status.ERROR && players == state.players) {
            title = state.detail;
            text = "Проверьте настройки звука телевизора и включите обработку снова.";
        } else if (tiles[CHECK].isFocused()) {
            title = "Проверка звучания";
            text = "Уменьшите громкость перед тестом. Прозвучат три тихих импульса на 50, 70 и 90 Гц.";
        } else if (state.status == BassService.Status.WAITING) {
            title = players ? "Ожидание аудиосеанса" : "Авто   ·   Подключение к плеерам";
            text = state.detail;
        } else if (state.active && "Equalizer".equals(state.mode)) {
            String delta = String.format(Locale.forLanguageTag("ru"), "%.1f", state.effectiveGainDb);
            title = "Плееры   ·   Эквалайзер ТВ   ·   +" + delta + " дБ";
            text = "Подключено сеансов — " + state.sessions
                    + ". Усиление задано для низких частот плеера. Общий микс без обработки.";
        } else if (state.active) {
            title = (state.direct ? "Плееры" : "Общий микс") + "   ·   " + state.mode;
            text = (state.direct ? "Подключено сеансов — " + state.sessions + ". " : "")
                    + "Усилены только низкие частоты. Вход, средние и высокие частоты — 0 дБ.";
        } else if (players) {
            title = "Совместимые плееры";
            text = "После включения заново запустите воспроизведение в плеере с поддержкой внешнего эквалайзера.";
        } else {
            title = "Автоматическое подключение";
            text = "Если для общего микса нет подходящего эквалайзера, приложение подключится к совместимым плеерам.";
        }
        note.setText(text);
        for (Tile tile : tiles) tile.update();
        invalidate();
    }

    private void shape() {
        // Decorative filaments respond only to the settings. No microphone or live spectrum.
        wave.rewind();
        for (int j = 0; j < 53; j++) {
            double t = j / 52d;
            for (int x = 0; x <= 670; x += 4) {
                double u = x / 670d;
                double a = u * (9.5 + gain * .1) + t * 3.1;
                double b = Math.sin(u * 5 - t * 3.4 + .3);
                float y = (float) (Math.sin(a) * (.38 + .58 * b * b)
                        + .32 * Math.sin(1.68 * a + 1.5 * t) + .30 * Math.cos(5 * u - 3 * t));
                if (x == 0) wave.moveTo(x,y);
                else wave.lineTo(x,y);
            }
        }
        // Keep the wave clear of the readout above and the description below.
        RectF bounds = new RectF();
        wave.computeBounds(bounds, true);
        float extent = 64 + gain * 3.8f;
        Matrix fit = new Matrix();
        fit.setRectToRect(bounds, new RectF(0, 399 - extent, 670, 399 + extent), Matrix.ScaleToFit.FILL);
        wave.transform(fit);
    }

    @Override protected void onMeasure(int w, int h) {
        int width = MeasureSpec.getSize(w), height = MeasureSpec.getSize(h);
        scale = Math.min(width / 1280f, height / 720f);
        dx = (width - px(1280)) / 2;
        dy = (height - px(720)) / 2;
        setMeasuredDimension(width, height);
        note.setTextSize(TypedValue.COMPLEX_UNIT_PX, scale * 20);
        measureChildExact(note, 563, 87);
        for (int i = 0; i < tiles.length; i++) measureChildExact(tiles[i], BOX[i][2], BOX[i][3]);
    }

    private int px(float unit) { return Math.round(unit * scale); }
    private void measureChildExact(View v, int w, int h) {
        v.measure(MeasureSpec.makeMeasureSpec(px(w), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(px(h), MeasureSpec.EXACTLY));
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        place(note, 68, 552);
        for (int i = 0; i < tiles.length; i++) place(tiles[i], BOX[i][0], BOX[i][1]);
    }

    private void place(View child, int x, int y) {
        int left = dx + px(x), top = dy + px(y);
        child.layout(left, top, left + child.getMeasuredWidth(), top + child.getMeasuredHeight());
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        c.save();
        c.translate(dx,dy);
        c.scale(scale, scale);
        pen.setShader(glow);
        c.drawRect(-400, -160, 820, 940, pen);
        pen.setShader(null);
        pen.setStrokeCap(Paint.Cap.ROUND);
        pen.setStrokeWidth(5);
        pen.setColor(MINT);
        for (int i = 0; i < 5; i++) {
            int height = 19 - 7 * Math.abs(i - 2);
            int center = i == 0 ? 70 : i == 4 ? 62 : 66;
            c.drawLine(67+i*9, center-height, 67+i*9, center+height, pen);
        }
        float end = label(c, "Subtone", 120, 76, 31, WHITE, MEDIUM);
        label(c, "TV", end+9, 67, 15, MINT, MEDIUM);
        String status = STATUS[state.status.ordinal()];
        float start = right(c, status, 1213, 73, 20, tone);
        pen.setColor(tone);
        c.drawCircle(start - 17, 66, 5, pen);
        pen.setColor(0x202e516e);
        pen.setStrokeWidth(1);
        c.drawLine(65, 99, 1215, 99, pen);

        label(c, "Усиление баса", 68, 166, 30, WHITE, MEDIUM);
        float unit = label(c, "+" + gain, 59, 280, 119, WHITE, MEDIUM);
        label(c, "дБ", unit + 9, 279, 41, MINT, MEDIUM);
        pen.setStyle(Paint.Style.STROKE);
        pen.setShader(spectrum);
        pen.setStrokeWidth(1.15f);
        pen.setAlpha(175);
        c.drawPath(wave, pen);
        pen.setShader(null);
        pen.setStyle(Paint.Style.FILL);
        pen.setAlpha(255);
        pen.setTypeface(MEDIUM);
        pen.setTextSize(24);
        float size = Math.min(24, 24 * 565 / Math.max(1, pen.measureText(title)));
        label(c, title, 68, 533, size, state.status == BassService.Status.ERROR ? AMBER : WHITE, MEDIUM);
        showKeys(c);
        c.restore();
    }

    private void showKeys(Canvas c) {
        label(c, "↑ ↓", 68, 678, 21, WHITE, MEDIUM);
        label(c, "Навигация", 111, 678, 17, DIM, REGULAR);
        label(c, "← →", 260, 678, 21, WHITE, MEDIUM);
        label(c, "Изменить", 313, 678, 17, DIM, REGULAR);
        label(c, "OK", 455, 678, 18, WHITE, MEDIUM);
        label(c, tiles[GAIN].isFocused() ? "Вкл / выкл" : "Выбрать", 492, 678, 17, DIM, REGULAR);
        if (state.running) right(c, "Служба активна", 1214, 678, 17, DIM);
    }

    private float label(Canvas c, String s, float x, float y, float size, int color, Typeface face) {
        pen.setColor(color);
        pen.setTypeface(face);
        pen.setTextSize(size);
        c.drawText(s, x, y, pen);
        return x + pen.measureText(s);
    }

    private float right(Canvas c, String s, float end, float y, int size, int color) {
        pen.setTextSize(size);
        pen.setTypeface(MEDIUM);
        float x = end - pen.measureText(s);
        label(c, s, x, y, size, color, MEDIUM);
        return x;
    }

    private final class Tile extends View {
        final int index;
        private final Path play = new Path();
        String value;

        Tile(Context context, int index) {
            super(context);
            this.index = index;
            setId(View.generateViewId());
            setFocusable(true);
            setOnClickListener(v -> action.select(index, 0));
            setOnFocusChangeListener((v, hasFocus) -> {
                invalidate();
                Dashboard.this.invalidate();
                if (index == CHECK && state != null) render(state, gain, players, testMessage);
            });
        }

        private String name() { return index == CHECK && testing ? "Стоп" : LABELS[index]; }

        void update() {
            switch (index) {
                case POWER: value = state.running ? "Вкл" : "Выкл"; break;
                case GAIN: value = "+" + gain + " дБ"; break;
                case MODE: value = players ? "Плееры" : "Авто"; break;
                default: value = "";
            }
            setContentDescription(name() + " " + value);
            invalidate();
        }

        @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
            if (index <= MODE && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                if (event.getRepeatCount() == 0 || index == GAIN) {
                    action.select(index, keyCode == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                }
                return true;
            }
            return super.onKeyDown(keyCode, event);
        }

        @Override protected void onDraw(Canvas c) {
            c.save();
            c.scale(scale,scale);
            boolean hot = isFocused() || isPressed();
            int primary = hot ? INK : WHITE;
            int accent = hot ? INK : MINT;
            float w = BOX[index][2], h = BOX[index][3];
            float y = h / 2;
            pen.setColor(hot ? (isPressed() ? 0xff4bcbbb : MINT) : 0xff152132);
            c.drawRoundRect(0, 0, w, h, 17, 17, pen);
            if (index == POWER) {
                stroke(primary, 2.7f);
                c.drawArc(26, y-12, 52, y+14, -51, 282, false, pen);
                c.drawLine(39, y-15, 39, y-1, pen);
                pen.setStyle(Paint.Style.FILL);
                label(c, name(), 72, y+8, 23, primary, MEDIUM);
                right(c, value, w-97, y+7, 20, primary);
                pen.setColor(state.running ? (hot ? INK : MINT) : (hot ? 0x50092028 : 0xff415267));
                c.drawRoundRect(w-78, y-15, w-24, y+15, 16, 16, pen);
                pen.setColor(state.running ? (hot ? MINT : INK) : WHITE);
                c.drawCircle(w-(state.running ? 39 : 63), y, 11, pen);
            } else if (index == MODE) {
                label(c, name(), 25, y+8, 22, primary, MEDIUM);
                float start = right(c, value, w-55, y+8, 22, accent);
                if (players) arrow(c, start-23, y, -1, accent);
                if (!players) arrow(c, w-28, y, 1, accent);
            } else if (index == GAIN) {
                label(c, name(), 26, 44, 23, primary, MEDIUM);
                right(c, value, w-26, 44, 24, accent);
                float origin = 39, step = (w - 2*origin) / 8;
                float x = origin + (gain-1)*step;
                int muted = hot ? 0x88092028 : DIM;
                pen.setColor(hot ? 0x39092028 : 0xff35455a);
                c.drawRoundRect(origin, 81, w-origin, 88, 4, 4, pen);
                pen.setColor(accent);
                c.drawRoundRect(origin, 81, x, 88, 4, 4, pen);
                for (int i = 1; i <= 9; i++) {
                    float tick = origin + (i-1)*step;
                    pen.setColor(i <= gain ? accent : muted);
                    c.drawCircle(tick, 84.5f, i == gain ? 13 : 4, pen);
                    label(c, Integer.toString(i), tick-6, 135, 20, i == gain ? accent : muted, MEDIUM);
                }
                pen.setColor(hot ? MINT : INK);
                c.drawCircle(x, 84.5f, 5, pen);
            } else {
                pen.setTypeface(MEDIUM);
                pen.setTextSize(21);
                float x = (w - pen.measureText(name()) - 37) * .5f;
                if (index == HELP) {
                    stroke(accent, 2.2f);
                    c.drawCircle(x+11, y, 12, pen);
                    pen.setStyle(Paint.Style.FILL);
                    label(c, "?", x+6, y+6, 17, accent, MEDIUM);
                } else {
                    pen.setColor(accent);
                    if (testing) c.drawRoundRect(x, y-9, x+18, y+9, 3, 3, pen);
                    else {
                        play.rewind();
                        play.moveTo(x+2, y-11);
                        play.lineTo(x+20, y);
                        play.lineTo(x+2, y+11);
                        play.close();
                        c.drawPath(play, pen);
                    }
                }
                label(c, name(), x + 37, y+7, 21, primary, MEDIUM);
            }
            c.restore();
        }

        private void stroke(int color, float width) {
            pen.setStyle(Paint.Style.STROKE);
            pen.setColor(color);
            pen.setStrokeWidth(width);
        }

        private void arrow(Canvas c, float x, float y, int direction, int color) {
            stroke(color, 2.4f);
            c.drawLine(x - direction*3, y-6, x + direction*3, y, pen);
            c.drawLine(x - direction*3, y+6, x + direction*3, y, pen);
            pen.setStyle(Paint.Style.FILL);
        }
    }
}
