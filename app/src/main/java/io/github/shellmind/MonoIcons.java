package io.github.shellmind;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * ShellMind 4.0 原生单色 1.5dp 线性矢量图标工厂（零依赖、零彩色 Emoji）。
 * 与高保真设计稿 24x24 坐标系 1:1 对齐，自动随亮/暗主题前景色渲染。
 */
public final class MonoIcons {

    public enum Icon {
        MENU,
        NEW_CHAT,
        EMBLEM,
        SEARCH,
        PLUS,
        MIC,
        SEND_UP,
        SETTINGS,
        SUN,
        MOON,
        BOOKMARK,
        CHEVRON_RIGHT,
        CHEVRON_DOWN,
        CHECK,
        DOC,
        IMAGE,
        CAMERA,
        FILE,
        LIST,
        PHONE,
        SPLIT_PANE,
        CLOSE,
        SHARE,
        SHIELD,
        REFRESH,
        DECK,
        GLOBE,
        LINK,
        PIN
    }

    private MonoIcons() {}

    public static Drawable create(Context ctx, Icon icon, int sizeDp, int color) {
        float density = 1f;
        if (ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
            density = ctx.getResources().getDisplayMetrics().density;
        }
        int sizePx = Math.max(1, Math.round(sizeDp * density));
        float strokePx = Math.max(1f, 1.5f * density);
        return new MonoVectorDrawable(icon, sizePx, strokePx, color);
    }

    public static Drawable createBounds(Context ctx, Icon icon, int sizeDp, int color) {
        Drawable d = create(ctx, icon, sizeDp, color);
        d.setBounds(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        return d;
    }

    /**
     * 检查文本中是否包含彩色系统 Emoji 码位（用于 4.0 UI 零彩色 Emoji 回归守卫）。
     */
    public static boolean containsColorEmoji(String text) {
        if (text == null || text.isEmpty()) return false;
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isColorEmojiCodePoint(cp)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 剥离字符串中的彩色 Emoji 与变体选择符，保留换行与纯净中文标点，不残留双空格。
     */
    public static String stripColorEmoji(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isColorEmojiCodePoint(cp) || cp == 0xFE0F || cp == 0x200D || cp == 0x20E3) {
                continue;
            }
            sb.appendCodePoint(cp);
        }
        return sb.toString()
                .replaceAll("[ \\t]{2,}", " ")
                .replaceAll("([「（\\[])[ \\t]+", "$1")
                .replaceAll("[ \\t]+([」）\\]])", "$1")
                .replaceAll("(?m)^[ \\t]+|[ \\t]+$", "")
                .trim();
    }

    private static boolean isColorEmojiCodePoint(int cp) {
        return (cp >= 0x1F300 && cp <= 0x1FAFF)
                || (cp >= 0x2600 && cp <= 0x26FF)
                || (cp >= 0x2700 && cp <= 0x27BF)
                || (cp >= 0x23E9 && cp <= 0x23FA)
                || cp == 0x21A9 || cp == 0x2139;
    }

    private static final class MonoVectorDrawable extends Drawable {
        private final Icon icon;
        private final int sizePx;
        private final Paint paint;
        private final Paint fillPaint;

        MonoVectorDrawable(Icon icon, int sizePx, float strokePx, int color) {
            this.icon = icon;
            this.sizePx = sizePx;
            this.paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.paint.setStyle(Paint.Style.STROKE);
            this.paint.setStrokeCap(Paint.Cap.ROUND);
            this.paint.setStrokeJoin(Paint.Join.ROUND);
            this.paint.setStrokeWidth(strokePx);
            this.paint.setColor(color);

            this.fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            this.fillPaint.setStyle(Paint.Style.FILL);
            this.fillPaint.setColor(color);
        }

        @Override
        public int getIntrinsicWidth() {
            return sizePx;
        }

        @Override
        public int getIntrinsicHeight() {
            return sizePx;
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            float w = b.width() > 0 ? b.width() : sizePx;
            float h = b.height() > 0 ? b.height() : sizePx;
            float s = Math.min(w, h) / 24f;
            float ox = b.left + (w - 24f * s) * 0.5f;
            float oy = b.top + (h - 24f * s) * 0.5f;

            canvas.save();
            canvas.translate(ox, oy);
            Path p = new Path();

            switch (icon) {
                case MENU:
                    canvas.drawLine(4 * s, 7 * s, 20 * s, 7 * s, paint);
                    canvas.drawLine(4 * s, 12 * s, 15 * s, 12 * s, paint);
                    canvas.drawLine(4 * s, 17 * s, 20 * s, 17 * s, paint);
                    break;
                case NEW_CHAT:
                    canvas.drawLine(12 * s, 20 * s, 21 * s, 20 * s, paint);
                    p.moveTo(16.5f * s, 3.5f * s);
                    p.lineTo(20.5f * s, 7.5f * s);
                    p.lineTo(7.5f * s, 20.5f * s);
                    p.lineTo(3.5f * s, 21.5f * s);
                    p.lineTo(4.5f * s, 17.5f * s);
                    p.close();
                    canvas.drawPath(p, paint);
                    break;
                case EMBLEM:
                    p.moveTo(4 * s, 15.5f * s);
                    p.lineTo(9 * s, 9 * s);
                    p.lineTo(13 * s, 14 * s);
                    p.lineTo(16 * s, 10 * s);
                    p.lineTo(20 * s, 15.5f * s);
                    canvas.drawPath(p, paint);
                    canvas.drawCircle(9 * s, 9 * s, 1.1f * s, fillPaint);
                    canvas.drawCircle(16 * s, 10 * s, 1.1f * s, fillPaint);
                    break;
                case SEARCH:
                    canvas.drawCircle(11 * s, 11 * s, 6.8f * s, paint);
                    canvas.drawLine(16.2f * s, 16.2f * s, 20.5f * s, 20.5f * s, paint);
                    break;
                case PLUS:
                    canvas.drawLine(12 * s, 5 * s, 12 * s, 19 * s, paint);
                    canvas.drawLine(5 * s, 12 * s, 19 * s, 12 * s, paint);
                    break;
                case MIC:
                    canvas.drawRoundRect(new RectF(9 * s, 3 * s, 15 * s, 14 * s), 3 * s, 3 * s, paint);
                    canvas.drawArc(new RectF(5 * s, 4 * s, 19 * s, 18 * s), 0, 180, false, paint);
                    canvas.drawLine(12 * s, 18 * s, 12 * s, 21 * s, paint);
                    canvas.drawLine(9 * s, 21 * s, 15 * s, 21 * s, paint);
                    break;
                case SEND_UP:
                    canvas.drawLine(12 * s, 19 * s, 12 * s, 5 * s, paint);
                    p.moveTo(6 * s, 11 * s);
                    p.lineTo(12 * s, 5 * s);
                    p.lineTo(18 * s, 11 * s);
                    canvas.drawPath(p, paint);
                    break;
                case SETTINGS:
                    canvas.drawCircle(12 * s, 12 * s, 3.2f * s, paint);
                    canvas.drawCircle(12 * s, 12 * s, 7.6f * s, paint);
                    for (int a = 0; a < 360; a += 45) {
                        double rad = Math.toRadians(a);
                        float x1 = (float) (12 + Math.cos(rad) * 7.6);
                        float y1 = (float) (12 + Math.sin(rad) * 7.6);
                        float x2 = (float) (12 + Math.cos(rad) * 10.2);
                        float y2 = (float) (12 + Math.sin(rad) * 10.2);
                        canvas.drawLine(x1 * s, y1 * s, x2 * s, y2 * s, paint);
                    }
                    break;
                case SUN:
                    canvas.drawCircle(12 * s, 12 * s, 4.2f * s, paint);
                    for (int a = 0; a < 360; a += 45) {
                        double rad = Math.toRadians(a);
                        float x1 = (float) (12 + Math.cos(rad) * 7.4);
                        float y1 = (float) (12 + Math.sin(rad) * 7.4);
                        float x2 = (float) (12 + Math.cos(rad) * 9.8);
                        float y2 = (float) (12 + Math.sin(rad) * 9.8);
                        canvas.drawLine(x1 * s, y1 * s, x2 * s, y2 * s, paint);
                    }
                    break;
                case MOON:
                    p.arcTo(new RectF(4f * s, 4f * s, 20f * s, 20f * s), 15f, 245f, true);
                    p.arcTo(new RectF(9.54f * s, 0.84f * s, 23.54f * s, 14.84f * s), 212.1f, -149.2f, false);
                    p.close();
                    canvas.drawPath(p, paint);
                    break;
                case BOOKMARK:
                    p.moveTo(6 * s, 4 * s);
                    p.lineTo(18 * s, 4 * s);
                    p.lineTo(18 * s, 20 * s);
                    p.lineTo(12 * s, 16 * s);
                    p.lineTo(6 * s, 20 * s);
                    p.close();
                    canvas.drawPath(p, paint);
                    break;
                case CHEVRON_RIGHT:
                    p.moveTo(9 * s, 6 * s);
                    p.lineTo(15 * s, 12 * s);
                    p.lineTo(9 * s, 18 * s);
                    canvas.drawPath(p, paint);
                    break;
                case CHEVRON_DOWN:
                    p.moveTo(6 * s, 9 * s);
                    p.lineTo(12 * s, 15 * s);
                    p.lineTo(18 * s, 9 * s);
                    canvas.drawPath(p, paint);
                    break;
                case CHECK:
                    p.moveTo(5 * s, 12.5f * s);
                    p.lineTo(9.5f * s, 17 * s);
                    p.lineTo(19 * s, 7 * s);
                    canvas.drawPath(p, paint);
                    break;
                case DOC:
                    p.moveTo(14 * s, 3 * s);
                    p.lineTo(7 * s, 3 * s);
                    p.lineTo(5 * s, 5 * s);
                    p.lineTo(5 * s, 19 * s);
                    p.lineTo(7 * s, 21 * s);
                    p.lineTo(17 * s, 21 * s);
                    p.lineTo(19 * s, 19 * s);
                    p.lineTo(19 * s, 8 * s);
                    p.close();
                    canvas.drawPath(p, paint);
                    canvas.drawLine(14 * s, 3 * s, 14 * s, 8 * s, paint);
                    canvas.drawLine(14 * s, 8 * s, 19 * s, 8 * s, paint);
                    canvas.drawLine(9 * s, 13 * s, 15 * s, 13 * s, paint);
                    canvas.drawLine(9 * s, 16.5f * s, 13 * s, 16.5f * s, paint);
                    break;
                case IMAGE:
                    canvas.drawRoundRect(new RectF(3 * s, 5 * s, 21 * s, 19 * s), 2.5f * s, 2.5f * s, paint);
                    canvas.drawCircle(8.5f * s, 10 * s, 1.5f * s, paint);
                    p.moveTo(21 * s, 16 * s);
                    p.lineTo(16 * s, 11 * s);
                    p.lineTo(6 * s, 19 * s);
                    canvas.drawPath(p, paint);
                    break;
                case CAMERA:
                    p.moveTo(4 * s, 7.5f * s);
                    p.lineTo(8 * s, 7.5f * s);
                    p.lineTo(9.8f * s, 5 * s);
                    p.lineTo(14.2f * s, 5 * s);
                    p.lineTo(16 * s, 7.5f * s);
                    p.lineTo(20 * s, 7.5f * s);
                    p.lineTo(20 * s, 19 * s);
                    p.lineTo(4 * s, 19 * s);
                    p.close();
                    canvas.drawPath(p, paint);
                    canvas.drawCircle(12 * s, 13 * s, 3.2f * s, paint);
                    break;
                case FILE:
                    canvas.drawRoundRect(new RectF(5 * s, 3 * s, 19 * s, 21 * s), 2 * s, 2 * s, paint);
                    canvas.drawLine(9 * s, 9 * s, 15 * s, 9 * s, paint);
                    canvas.drawLine(9 * s, 13 * s, 15 * s, 13 * s, paint);
                    canvas.drawLine(9 * s, 17 * s, 12.5f * s, 17 * s, paint);
                    break;
                case LIST:
                    canvas.drawLine(4 * s, 6.5f * s, 20 * s, 6.5f * s, paint);
                    canvas.drawLine(4 * s, 12 * s, 16 * s, 12 * s, paint);
                    canvas.drawLine(4 * s, 17.5f * s, 12 * s, 17.5f * s, paint);
                    break;
                case PHONE:
                    canvas.drawRoundRect(new RectF(6.5f * s, 3 * s, 17.5f * s, 21 * s), 2.5f * s, 2.5f * s, paint);
                    canvas.drawLine(10.5f * s, 17.5f * s, 13.5f * s, 17.5f * s, paint);
                    break;
                case SPLIT_PANE:
                    canvas.drawRoundRect(new RectF(3 * s, 4 * s, 21 * s, 20 * s), 2.5f * s, 2.5f * s, paint);
                    canvas.drawLine(14 * s, 4 * s, 14 * s, 20 * s, paint);
                    break;
                case CLOSE:
                    canvas.drawLine(6 * s, 6 * s, 18 * s, 18 * s, paint);
                    canvas.drawLine(18 * s, 6 * s, 6 * s, 18 * s, paint);
                    break;
                case SHARE:
                    canvas.drawLine(12 * s, 15 * s, 12 * s, 4 * s, paint);
                    p.moveTo(8 * s, 8 * s);
                    p.lineTo(12 * s, 4 * s);
                    p.lineTo(16 * s, 8 * s);
                    canvas.drawPath(p, paint);
                    p.reset();
                    p.moveTo(5 * s, 13 * s);
                    p.lineTo(5 * s, 19 * s);
                    p.lineTo(19 * s, 19 * s);
                    p.lineTo(19 * s, 13 * s);
                    canvas.drawPath(p, paint);
                    break;
                case SHIELD:
                    p.moveTo(12 * s, 3 * s);
                    p.lineTo(19 * s, 6 * s);
                    p.lineTo(19 * s, 12.2f * s);
                    p.quadTo(19 * s, 17.8f * s, 12 * s, 21 * s);
                    p.quadTo(5 * s, 17.8f * s, 5 * s, 12.2f * s);
                    p.lineTo(5 * s, 6 * s);
                    p.close();
                    canvas.drawPath(p, paint);
                    break;
                case REFRESH:
                    canvas.drawArc(new RectF(5 * s, 5 * s, 19 * s, 19 * s), -40, 290, false, paint);
                    p.moveTo(16 * s, 4.5f * s);
                    p.lineTo(19.2f * s, 7.2f * s);
                    p.lineTo(15.6f * s, 9.2f * s);
                    canvas.drawPath(p, paint);
                    break;
                case DECK:
                    canvas.drawRoundRect(new RectF(4 * s, 4 * s, 10.5f * s, 10.5f * s), 1.6f * s, 1.6f * s, paint);
                    canvas.drawRoundRect(new RectF(13.5f * s, 4 * s, 20 * s, 10.5f * s), 1.6f * s, 1.6f * s, paint);
                    canvas.drawRoundRect(new RectF(4 * s, 13.5f * s, 10.5f * s, 20 * s), 1.6f * s, 1.6f * s, paint);
                    canvas.drawRoundRect(new RectF(13.5f * s, 13.5f * s, 20 * s, 20 * s), 1.6f * s, 1.6f * s, paint);
                    break;
                case GLOBE:
                    canvas.drawCircle(12 * s, 12 * s, 8.2f * s, paint);
                    canvas.drawLine(3.8f * s, 12 * s, 20.2f * s, 12 * s, paint);
                    canvas.drawOval(new RectF(8.2f * s, 3.8f * s, 15.8f * s, 20.2f * s), paint);
                    break;
                case LINK:
                    p.moveTo(10 * s, 14 * s);
                    p.lineTo(14 * s, 10 * s);
                    canvas.drawPath(p, paint);
                    canvas.drawRoundRect(new RectF(4 * s, 11.5f * s, 12.5f * s, 20 * s), 4.2f * s, 4.2f * s, paint);
                    canvas.drawRoundRect(new RectF(11.5f * s, 4 * s, 20 * s, 12.5f * s), 4.2f * s, 4.2f * s, paint);
                    break;
                case PIN:
                    p.moveTo(9 * s, 4 * s);
                    p.lineTo(15 * s, 4 * s);
                    p.lineTo(14 * s, 10 * s);
                    p.lineTo(17 * s, 13 * s);
                    p.lineTo(7 * s, 13 * s);
                    p.lineTo(10 * s, 10 * s);
                    p.close();
                    canvas.drawPath(p, paint);
                    canvas.drawLine(12 * s, 13 * s, 12 * s, 20.5f * s, paint);
                    break;
            }
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
            fillPaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
            fillPaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
