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
            "Для разъёма наушников, RCA и USB-аудио начните с +3 дБ. Сравните один и тот же фрагмент с обработкой и без неё на небольшой громкости.",
            "Для USB отключите эксклюзивный режим в плеере, если он обходит микшер Android. Если звук гудит, уменьшите усиление."},
        {"Bluetooth и динамики ТВ",
            "Подключите акустику до включения эффекта. Если в колонке есть собственный эквалайзер, сначала установите его в нейтральное положение.",
            "Для небольших динамиков начните с +1 дБ. Если бас не слышен, не компенсируйте это резким ростом громкости. Динамики могут не воспроизводить низкие частоты."},
        {"Как работает «Авто»",
            "Для общего микса используются только PreEQ или PostEQ. Обычный эквалайзер ТВ может приглушать весь звук, поэтому он подключается только к отдельным плеерам.",
            "Если видите «Ожидание плеера», заново откройте фильм или музыку. Приложение должно сообщить Android о новом аудиосеансе."},
        {"Если разницы не слышно",
            "В режиме «Плееры» обрабатываются только совместимые аудиосеансы. Проверьте, включена ли поддержка внешнего эквалайзера в самом плеере.",
            "Сравните «Тест баса» до и после включения обработки. Если тест работает, а статус остаётся «Ожидание плеера» во время фильма, плеер не передал сеанс."},
        {"Усиление и качество",
            "Выбранная прибавка баса постоянна. На громких фрагментах возможны искажения. Начните с +1 дБ и увеличивайте усиление постепенно.",
            "Нажмите ОК на строке «Усиление» для сравнения с исходным звуком. Если появляется хрип, уменьшите усиление баса. Общую громкость задаёт телевизор."}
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
