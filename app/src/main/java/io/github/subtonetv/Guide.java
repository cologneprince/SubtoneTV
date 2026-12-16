package io.github.subtonetv;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

/** D-pad help for different output paths. Does not request routing or capture permissions. */
final class Guide {
    private static final String[][] PAGES = {
        {"Оптика  ·  S/PDIF",
            "Для проверки выберите PCM в настройках цифрового аудиовыхода телевизора. Отключите сквозную передачу в плеере. По оптике PCM обычно передаётся в стерео.",
            "Если сабвуфер молчит, проверьте, выделяет ли ресивер низкие частоты из стереосигнала. Для сохранения Dolby или DTS настройте уровень сабвуфера на самой акустике."},
        {"HDMI  ·  ARC и eARC",
            "Проверьте обработку с PCM и отключённой сквозной передачей. При передаче Dolby, DTS или Atmos напрямую на ресивер эквалайзер Android может не действовать.",
            "Если важен объёмный звук, верните исходный формат. Для отдельного канала низких частот используйте настройку Subwoofer Level на ресивере или саундбаре."},
        {"Аналоговый выход и USB",
            "Для разъёма наушников, RCA и USB-аудио начните с профиля «Баланс». Сравните один и тот же фрагмент с обработкой и без неё на небольшой громкости.",
            "Для USB отключите эксклюзивный режим в плеере, если он обходит микшер Android. Если звук гудит, снизьте усиление или частоту среза."},
        {"Bluetooth и динамики ТВ",
            "Подключите акустику до включения эффекта. Если в колонке есть собственный эквалайзер, сначала установите его в нейтральное положение.",
            "Для небольших динамиков выберите «Мягкий». Если бас не слышен, не компенсируйте это резким ростом громкости. Динамики могут не воспроизводить низкие частоты."},
        {"Если разницы не слышно",
            "В режиме «Общий микс» эффект зависит от прошивки ТВ. Попробуйте «Плееры», включите обработку и заново откройте видео. Плеер должен сообщать Android об аудиосеансе.",
            "Запустите «Тест баса» до и после включения. Даже если тест работает, отдельные приложения, эфир и внешние HDMI-источники могут обходить эффект."},
        {"Усиление и качество",
            "Значение в дБ задаёт разницу между басом и остальными частотами. Выше частоты среза усиление плавно уменьшается. Начните с +3 дБ и 80 Гц.",
            "Лимитер сдерживает пики. Запасной эквалайзер снижает уровень других частот. Приложение не управляет мощностью усилителя или отдельным каналом сабвуфера."}
    };

    private final TextView heading, first, second, footer;
    private final int unitWidth;
    private int page;

    static void show(Context context) { new Guide(context); }

    private Guide(Context context) {
        Dialog dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window = dialog.getWindow();
        int width = context.getResources().getDisplayMetrics().widthPixels;
        int height = context.getResources().getDisplayMetrics().heightPixels;
        unitWidth = Math.min(width, height * 16 / 9);
        LinearLayout body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = px(40);
        body.setPadding(pad, pad, pad, pad);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xff142236);
        bg.setCornerRadius(px(22));
        body.setBackground(bg);
        heading = add(body, 30, 0xff65eadc, 0);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        first = add(body, 22, Color.WHITE, 24);
        second = add(body, 22, 0xffc9d7e9, 20);
        footer = add(body, 19, 0xff65eadc, 34);
        footer.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setFocusable(true);
        body.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(body);
        if (window == null) return;
        dialog.setOnKeyListener((d, code, event) -> {
            boolean next = code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_DOWN;
            if (!next && code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_UP) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                page = Math.floorMod(page + (next ? 1 : -1), PAGES.length);
                display();
            }
            return true;
        });
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setDimAmount(.78f);
        display();
        dialog.show();
        window.setLayout(px(890), ViewGroup.LayoutParams.WRAP_CONTENT);
        body.requestFocus();
    }

    private int px(int n) { return Math.round(unitWidth * n / 1280f); }

    private TextView add(LinearLayout body, int size, int color, int top) {
        TextView label = new TextView(body.getContext());
        label.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size));
        label.setLineSpacing(0, 1.13f);
        label.setTextColor(color);
        label.setPadding(0, px(top), 0, 0);
        body.addView(label, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        return label;
    }

    private void display() {
        heading.setText(PAGES[page][0]);
        first.setText(PAGES[page][1]);
        second.setText(PAGES[page][2]);
        footer.setText(footer.getContext().getString(R.string.guide_page, page + 1, PAGES.length));
    }
}
