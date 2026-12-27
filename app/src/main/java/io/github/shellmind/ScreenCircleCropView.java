package io.github.shellmind;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * 全屏透明手指画圈 / 拖框识屏裁剪视图 (ScreenCircleCropView)：
 * 1. 纯 Android Canvas 零依赖：暖纸白 (#F7F7F5) × 森林青 (#3BA387 / #1F6F5B) 描边与半透明墨绿压暗遮罩；
 * 2. 双手势自然合一：手指自由画圈或直接斜拉框选，松手瞬间收敛为规整选区，支持拖四角微调、框内平移与框外重画；
 * 3. 纯几何归一化、视图-位图坐标映射、手柄微调与安全位图缩放算法全部以 static 方法暴露，可供纯 JVM 单元测试验证。
 */
public class ScreenCircleCropView extends View {

    public static final int COLOR_WARM_PAPER = 0xFFF7F7F5;
    public static final int COLOR_FOREST_PRIMARY = 0xFF3BA387;
    public static final int COLOR_FOREST_DEEP = 0xFF1F6F5B;
    public static final int COLOR_FOREST_GLOW = 0x553BA387;
    public static final int COLOR_SCRIM = 0x99101513;

    public static final float DEFAULT_MIN_SPAN_RATIO = 0.025f;
    public static final int DEFAULT_MAX_CROP_LONG_SIDE_PX = 1440;

    public static final int HANDLE_NONE = 0;
    public static final int HANDLE_MOVE = 1;
    public static final int HANDLE_TL = 2;
    public static final int HANDLE_TR = 3;
    public static final int HANDLE_BL = 4;
    public static final int HANDLE_BR = 5;

    /**
     * 归一化选区矩形，坐标均严格钳位在 [0f, 1f]。
     */
    public static final class NormalizedRect {
        public final float left;
        public final float top;
        public final float right;
        public final float bottom;

        public NormalizedRect(float left, float top, float right, float bottom) {
            float l = clamp01(Math.min(left, right));
            float r = clamp01(Math.max(left, right));
            float t = clamp01(Math.min(top, bottom));
            float b = clamp01(Math.max(top, bottom));
            this.left = l;
            this.top = t;
            this.right = r;
            this.bottom = b;
        }

        public float width() {
            return Math.max(0f, right - left);
        }

        public float height() {
            return Math.max(0f, bottom - top);
        }

        public boolean isValid() {
            return right > left && bottom > top;
        }

        @Override
        public String toString() {
            return "NormalizedRect(" + left + "," + top + "," + right + "," + bottom + ")";
        }
    }

    /**
     * 映射后的位图像素裁剪框，严格落在 [0, bitmapW] × [0, bitmapH]。
     */
    public static final class PixelRect {
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;

        public PixelRect(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public int width() {
            return Math.max(0, right - left);
        }

        public int height() {
            return Math.max(0, bottom - top);
        }

        public boolean isValid() {
            return width() > 0 && height() > 0;
        }

        @Override
        public String toString() {
            return "PixelRect(" + left + "," + top + "," + right + "," + bottom + ")";
        }
    }

    public interface SelectionListener {
        void onSelectionStarted();

        void onSelectionChanged(NormalizedRect normalizedRect, RectF viewSelectionRect);

        void onSelectionCleared();
    }

    // ==================== 纯几何静态算法（纯 JVM 单元测试友好） ====================

    public static float clamp(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return min;
        if (max < min) return min;
        return Math.max(min, Math.min(max, value));
    }

    public static float clamp01(float value) {
        return clamp(value, 0f, 1f);
    }

    /**
     * 计算位图在视图内 FIT_CENTER 居中展示时的真实绘制矩形 [left, top, right, bottom]。
     */
    public static float[] computeContentRect(float viewW, float viewH, int bmpW, int bmpH) {
        if (viewW <= 0f || viewH <= 0f) {
            return new float[]{0f, 0f, 0f, 0f};
        }
        if (bmpW <= 0 || bmpH <= 0) {
            return new float[]{0f, 0f, viewW, viewH};
        }
        float scale = Math.min(viewW / bmpW, viewH / bmpH);
        float drawW = bmpW * scale;
        float drawH = bmpH * scale;
        float l = (viewW - drawW) * 0.5f;
        float t = (viewH - drawH) * 0.5f;
        return new float[]{l, t, l + drawW, t + drawH};
    }

    /**
     * 将自由画圈或斜拖的点集收敛为外接包围盒，并钳位到内容显示区域内。
     */
    public static float[] computeBoundingBoxFromPoints(
            float[] xs,
            float[] ys,
            int count,
            float boundL,
            float boundT,
            float boundR,
            float boundB,
            float padPx
    ) {
        if (xs == null || ys == null || count <= 0) {
            return new float[]{boundL, boundT, boundL, boundT};
        }
        int safeCount = Math.min(count, Math.min(xs.length, ys.length));
        if (safeCount <= 0) {
            return new float[]{boundL, boundT, boundL, boundT};
        }
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < safeCount; i++) {
            float x = xs[i];
            float y = ys[i];
            if (Float.isNaN(x) || Float.isNaN(y)) continue;
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
        }
        if (!Float.isFinite(minX) || !Float.isFinite(minY)) {
            return new float[]{boundL, boundT, boundL, boundT};
        }
        float pad = Math.max(0f, padPx);
        float l = clamp(minX - pad, boundL, boundR);
        float t = clamp(minY - pad, boundT, boundB);
        float r = clamp(maxX + pad, boundL, boundR);
        float b = clamp(maxY + pad, boundT, boundB);
        return new float[]{Math.min(l, r), Math.min(t, b), Math.max(l, r), Math.max(t, b)};
    }

    /**
     * 将视图坐标系下的选区矩形相对于内容绘制区域归一化为 [0, 1] 坐标。
     */
    public static NormalizedRect normalizeSelectionInContent(
            float selL,
            float selT,
            float selR,
            float selB,
            float contentL,
            float contentT,
            float contentR,
            float contentB
    ) {
        float cw = contentR - contentL;
        float ch = contentB - contentT;
        if (cw <= 0f || ch <= 0f) {
            return new NormalizedRect(0f, 0f, 0f, 0f);
        }
        float orderedL = Math.min(selL, selR);
        float orderedR = Math.max(selL, selR);
        float orderedT = Math.min(selT, selB);
        float orderedB = Math.max(selT, selB);

        float interL = clamp(orderedL, contentL, contentR);
        float interR = clamp(orderedR, contentL, contentR);
        float interT = clamp(orderedT, contentT, contentB);
        float interB = clamp(orderedB, contentT, contentB);

        return new NormalizedRect(
                (interL - contentL) / cw,
                (interT - contentT) / ch,
                (interR - contentL) / cw,
                (interB - contentT) / ch
        );
    }

    /**
     * 视图与内容满屏对齐时的快捷归一化方法。
     */
    public static NormalizedRect normalizeSelection(
            float rawLeft,
            float rawTop,
            float rawRight,
            float rawBottom,
            float viewWidth,
            float viewHeight
    ) {
        return normalizeSelectionInContent(rawLeft, rawTop, rawRight, rawBottom, 0f, 0f, viewWidth, viewHeight);
    }

    public static boolean isSelectionUsable(NormalizedRect rect, float minSpanRatio) {
        if (rect == null || !rect.isValid()) return false;
        float threshold = minSpanRatio > 0f ? minSpanRatio : DEFAULT_MIN_SPAN_RATIO;
        return rect.width() >= threshold && rect.height() >= threshold;
    }

    /**
     * 将归一化选区映射回原图整数像素边界框，严格保证落在 [0, bitmapW] × [0, bitmapH] 且宽、高至少为 1px。
     */
    public static PixelRect mapNormalizedToBitmapRect(NormalizedRect norm, int bitmapW, int bitmapH) {
        if (norm == null || !norm.isValid() || bitmapW <= 0 || bitmapH <= 0) {
            return new PixelRect(0, 0, 0, 0);
        }
        int l = Math.max(0, Math.min(bitmapW - 1, (int) Math.floor(norm.left * bitmapW)));
        int t = Math.max(0, Math.min(bitmapH - 1, (int) Math.floor(norm.top * bitmapH)));
        int r = Math.max(l + 1, Math.min(bitmapW, (int) Math.ceil(norm.right * bitmapW)));
        int b = Math.max(t + 1, Math.min(bitmapH, (int) Math.ceil(norm.bottom * bitmapH)));
        return new PixelRect(l, t, r, b);
    }

    /**
     * 一步将视图选区经 FIT_CENTER 内容矩形映射回原图像素框。
     */
    public static PixelRect mapViewRectToBitmapRect(
            float selL,
            float selT,
            float selR,
            float selB,
            float viewW,
            float viewH,
            int bitmapW,
            int bitmapH
    ) {
        if (viewW <= 0f || viewH <= 0f || bitmapW <= 0 || bitmapH <= 0) {
            return new PixelRect(0, 0, 0, 0);
        }
        float[] content = computeContentRect(viewW, viewH, bitmapW, bitmapH);
        NormalizedRect norm = normalizeSelectionInContent(
                selL, selT, selR, selB, content[0], content[1], content[2], content[3]);
        return mapNormalizedToBitmapRect(norm, bitmapW, bitmapH);
    }

    /**
     * 计算安全等比缩放后的目标宽高（长边不超过 maxLongSide，保底 >= 1px）。
     */
    public static int[] computeSafeScaledSize(int srcW, int srcH, int maxLongSide) {
        if (srcW <= 0 || srcH <= 0) {
            return new int[]{0, 0};
        }
        int limit = maxLongSide > 0 ? maxLongSide : DEFAULT_MAX_CROP_LONG_SIDE_PX;
        int longSide = Math.max(srcW, srcH);
        if (longSide <= limit) {
            return new int[]{srcW, srcH};
        }
        double ratio = (double) limit / (double) longSide;
        int outW = Math.max(1, (int) Math.round(srcW * ratio));
        int outH = Math.max(1, (int) Math.round(srcH * ratio));
        return new int[]{outW, outH};
    }

    /**
     * 命中检测：优先判断四角微调手柄，其次判断选区内部整体平移，否则返回 HANDLE_NONE（重新圈选）。
     */
    public static int hitTestHandle(
            float x,
            float y,
            float selL,
            float selT,
            float selR,
            float selB,
            float hitRadiusPx
    ) {
        float r = Math.max(12f, hitRadiusPx);
        if (dist(x, y, selL, selT) <= r) return HANDLE_TL;
        if (dist(x, y, selR, selT) <= r) return HANDLE_TR;
        if (dist(x, y, selL, selB) <= r) return HANDLE_BL;
        if (dist(x, y, selR, selB) <= r) return HANDLE_BR;
        if (x >= selL && x <= selR && y >= selT && y <= selB) return HANDLE_MOVE;
        return HANDLE_NONE;
    }

    /**
     * 根据当前拖拽手柄与位移微调选区矩形，确保不越界且不小于最小边长。
     */
    public static float[] adjustRectByHandle(
            float selL,
            float selT,
            float selR,
            float selB,
            int handle,
            float dx,
            float dy,
            float boundL,
            float boundT,
            float boundR,
            float boundB,
            float minSidePx
    ) {
        float minSide = Math.max(8f, Math.min(minSidePx, Math.min(boundR - boundL, boundB - boundT)));
        float l = selL;
        float t = selT;
        float r = selR;
        float b = selB;

        switch (handle) {
            case HANDLE_MOVE: {
                float w = r - l;
                float h = b - t;
                float nl = clamp(l + dx, boundL, Math.max(boundL, boundR - w));
                float nt = clamp(t + dy, boundT, Math.max(boundT, boundB - h));
                return new float[]{nl, nt, nl + w, nt + h};
            }
            case HANDLE_TL:
                l = clamp(l + dx, boundL, r - minSide);
                t = clamp(t + dy, boundT, b - minSide);
                break;
            case HANDLE_TR:
                r = clamp(r + dx, l + minSide, boundR);
                t = clamp(t + dy, boundT, b - minSide);
                break;
            case HANDLE_BL:
                l = clamp(l + dx, boundL, r - minSide);
                b = clamp(b + dy, t + minSide, boundB);
                break;
            case HANDLE_BR:
                r = clamp(r + dx, l + minSide, boundR);
                b = clamp(b + dy, t + minSide, boundB);
                break;
            default:
                break;
        }
        return new float[]{l, t, r, b};
    }

    /**
     * Android 运行时安全位图裁剪与等比缩放：严格防御越界与超大内存峰值。
     */
    public static Bitmap safeCropAndScaleBitmap(Bitmap source, NormalizedRect norm, int maxLongSide) {
        if (source == null || source.isRecycled()) return null;
        int bw = source.getWidth();
        int bh = source.getHeight();
        PixelRect px = mapNormalizedToBitmapRect(norm, bw, bh);
        if (!px.isValid()) return null;

        Bitmap cropped = null;
        try {
            cropped = Bitmap.createBitmap(source, px.left, px.top, px.width(), px.height());
            if (cropped == null) return null;
            int[] scaledDims = computeSafeScaledSize(cropped.getWidth(), cropped.getHeight(), maxLongSide);
            if (scaledDims[0] > 0 && scaledDims[1] > 0
                    && (scaledDims[0] != cropped.getWidth() || scaledDims[1] != cropped.getHeight())) {
                Bitmap scaled = Bitmap.createScaledBitmap(cropped, scaledDims[0], scaledDims[1], true);
                if (scaled != null && scaled != cropped) {
                    cropped.recycle();
                    return scaled;
                }
            }
            return cropped;
        } catch (Throwable ignored) {
            if (cropped != null && cropped != source && !cropped.isRecycled()) {
                try { cropped.recycle(); } catch (Throwable ignored2) {}
            }
            return null;
        }
    }

    private static float dist(float x1, float y1, float x2, float y2) {
        float dx = x1 - x2;
        float dy = y1 - y2;
        return (float) Math.hypot(dx, dy);
    }

    // ==================== 视图状态与纯 Canvas 渲染 ====================

    private Bitmap sourceBitmap;
    private final Rect srcDrawRect = new Rect();
    private final RectF contentRect = new RectF();
    private final RectF selectionRect = new RectF();
    private boolean hasSelection = false;
    private boolean drawingStroke = false;
    private boolean adjustingSelection = false;
    private int activeHandle = HANDLE_NONE;

    private final Path strokePath = new Path();
    private float[] traceXs = new float[256];
    private float[] traceYs = new float[256];
    private int traceCount = 0;
    private float lastTouchX = 0f;
    private float lastTouchY = 0f;

    private final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint outerPaperStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint forestStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handleForestPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint handlePaperPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint traceGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint traceCorePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private SelectionListener listener;

    public ScreenCircleCropView(Context context) {
        super(context);
        initPaints(context);
    }

    private void initPaints(Context ctx) {
        float d = (ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null)
                ? ctx.getResources().getDisplayMetrics().density : 2f;

        scrimPaint.setStyle(Paint.Style.FILL);
        scrimPaint.setColor(COLOR_SCRIM);

        outerPaperStrokePaint.setStyle(Paint.Style.STROKE);
        outerPaperStrokePaint.setColor(COLOR_WARM_PAPER);
        outerPaperStrokePaint.setStrokeWidth(Math.max(2f, 3.2f * d));
        outerPaperStrokePaint.setStrokeJoin(Paint.Join.ROUND);

        forestStrokePaint.setStyle(Paint.Style.STROKE);
        forestStrokePaint.setColor(COLOR_FOREST_PRIMARY);
        forestStrokePaint.setStrokeWidth(Math.max(1.5f, 2.0f * d));
        forestStrokePaint.setStrokeJoin(Paint.Join.ROUND);

        handlePaperPaint.setStyle(Paint.Style.STROKE);
        handlePaperPaint.setColor(COLOR_WARM_PAPER);
        handlePaperPaint.setStrokeWidth(Math.max(4f, 5.2f * d));
        handlePaperPaint.setStrokeCap(Paint.Cap.ROUND);
        handlePaperPaint.setStrokeJoin(Paint.Join.ROUND);

        handleForestPaint.setStyle(Paint.Style.STROKE);
        handleForestPaint.setColor(COLOR_FOREST_PRIMARY);
        handleForestPaint.setStrokeWidth(Math.max(2.5f, 3.2f * d));
        handleForestPaint.setStrokeCap(Paint.Cap.ROUND);
        handleForestPaint.setStrokeJoin(Paint.Join.ROUND);

        gridPaint.setStyle(Paint.Style.STROKE);
        gridPaint.setColor(0x55F7F7F5);
        gridPaint.setStrokeWidth(Math.max(1f, 0.9f * d));

        traceGlowPaint.setStyle(Paint.Style.STROKE);
        traceGlowPaint.setColor(COLOR_FOREST_GLOW);
        traceGlowPaint.setStrokeWidth(Math.max(8f, 10f * d));
        traceGlowPaint.setStrokeCap(Paint.Cap.ROUND);
        traceGlowPaint.setStrokeJoin(Paint.Join.ROUND);

        traceCorePaint.setStyle(Paint.Style.STROKE);
        traceCorePaint.setColor(COLOR_WARM_PAPER);
        traceCorePaint.setStrokeWidth(Math.max(2.5f, 3.0f * d));
        traceCorePaint.setStrokeCap(Paint.Cap.ROUND);
        traceCorePaint.setStrokeJoin(Paint.Join.ROUND);
    }

    public void setSelectionListener(SelectionListener listener) {
        this.listener = listener;
    }

    public void setSourceBitmap(Bitmap bitmap) {
        this.sourceBitmap = bitmap;
        recomputeContentBounds();
        invalidate();
    }

    public Bitmap getSourceBitmap() {
        return sourceBitmap;
    }

    public boolean hasActiveSelection() {
        return hasSelection && selectionRect.width() > 0f && selectionRect.height() > 0f;
    }

    public NormalizedRect getNormalizedSelection() {
        if (!hasSelection) return null;
        return normalizeSelectionInContent(
                selectionRect.left, selectionRect.top, selectionRect.right, selectionRect.bottom,
                contentRect.left, contentRect.top, contentRect.right, contentRect.bottom);
    }

    public Bitmap cropSelectedBitmap(int maxLongSidePx) {
        if (sourceBitmap == null || sourceBitmap.isRecycled()) return null;
        NormalizedRect norm = getNormalizedSelection();
        if (norm == null || !norm.isValid()) return null;
        return safeCropAndScaleBitmap(sourceBitmap, norm, maxLongSidePx);
    }

    public void selectFullScreen() {
        recomputeContentBounds();
        if (contentRect.width() <= 0f || contentRect.height() <= 0f) return;
        float inset = dp(6);
        float maxInset = Math.min(contentRect.width(), contentRect.height()) * 0.1f;
        float safeInset = Math.min(inset, maxInset);
        selectionRect.set(
                contentRect.left + safeInset,
                contentRect.top + safeInset,
                contentRect.right - safeInset,
                contentRect.bottom - safeInset);
        hasSelection = true;
        drawingStroke = false;
        adjustingSelection = false;
        invalidate();
        notifySelectionChanged();
    }

    public void clearSelection() {
        hasSelection = false;
        drawingStroke = false;
        adjustingSelection = false;
        activeHandle = HANDLE_NONE;
        traceCount = 0;
        strokePath.reset();
        selectionRect.setEmpty();
        invalidate();
        if (listener != null) {
            listener.onSelectionCleared();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        NormalizedRect prevNorm = hasSelection ? getNormalizedSelection() : null;
        recomputeContentBounds();
        if (prevNorm != null && prevNorm.isValid() && contentRect.width() > 0f && contentRect.height() > 0f) {
            selectionRect.set(
                    contentRect.left + prevNorm.left * contentRect.width(),
                    contentRect.top + prevNorm.top * contentRect.height(),
                    contentRect.left + prevNorm.right * contentRect.width(),
                    contentRect.top + prevNorm.bottom * contentRect.height());
        }
    }

    private void recomputeContentBounds() {
        int vw = getWidth();
        int vh = getHeight();
        int bw = (sourceBitmap != null && !sourceBitmap.isRecycled()) ? sourceBitmap.getWidth() : 0;
        int bh = (sourceBitmap != null && !sourceBitmap.isRecycled()) ? sourceBitmap.getHeight() : 0;
        float[] r = computeContentRect(vw, vh, bw, bh);
        contentRect.set(r[0], r[1], r[2], r[3]);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event == null || contentRect.width() <= 0f || contentRect.height() <= 0f) {
            return false;
        }
        float x = event.getX();
        float y = event.getY();

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                lastTouchX = x;
                lastTouchY = y;
                if (hasSelection) {
                    int hit = hitTestHandle(
                            x, y,
                            selectionRect.left, selectionRect.top, selectionRect.right, selectionRect.bottom,
                            dp(28));
                    if (hit != HANDLE_NONE) {
                        activeHandle = hit;
                        adjustingSelection = true;
                        drawingStroke = false;
                        if (listener != null) listener.onSelectionStarted();
                        invalidate();
                        return true;
                    }
                }
                // 开始新的自由画圈或拖框手势
                activeHandle = HANDLE_NONE;
                adjustingSelection = false;
                drawingStroke = true;
                hasSelection = false;
                traceCount = 0;
                appendTracePoint(x, y);
                strokePath.reset();
                strokePath.moveTo(x, y);
                if (listener != null) listener.onSelectionStarted();
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (adjustingSelection && activeHandle != HANDLE_NONE) {
                    float dx = x - lastTouchX;
                    float dy = y - lastTouchY;
                    float[] next = adjustRectByHandle(
                            selectionRect.left, selectionRect.top, selectionRect.right, selectionRect.bottom,
                            activeHandle, dx, dy,
                            contentRect.left, contentRect.top, contentRect.right, contentRect.bottom,
                            dp(44));
                    selectionRect.set(next[0], next[1], next[2], next[3]);
                    lastTouchX = x;
                    lastTouchY = y;
                    invalidate();
                    return true;
                }
                if (drawingStroke) {
                    float midX = (lastTouchX + x) * 0.5f;
                    float midY = (lastTouchY + y) * 0.5f;
                    strokePath.quadTo(lastTouchX, lastTouchY, midX, midY);
                    appendTracePoint(x, y);
                    lastTouchX = x;
                    lastTouchY = y;
                    invalidate();
                    return true;
                }
                return false;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (adjustingSelection) {
                    adjustingSelection = false;
                    activeHandle = HANDLE_NONE;
                    invalidate();
                    notifySelectionChanged();
                    return true;
                }
                if (drawingStroke) {
                    appendTracePoint(x, y);
                    drawingStroke = false;
                    float[] box = computeBoundingBoxFromPoints(
                            traceXs, traceYs, traceCount,
                            contentRect.left, contentRect.top, contentRect.right, contentRect.bottom,
                            dp(6));
                    NormalizedRect norm = normalizeSelectionInContent(
                            box[0], box[1], box[2], box[3],
                            contentRect.left, contentRect.top, contentRect.right, contentRect.bottom);
                    if (isSelectionUsable(norm, DEFAULT_MIN_SPAN_RATIO)) {
                        selectionRect.set(box[0], box[1], box[2], box[3]);
                        hasSelection = true;
                        strokePath.reset();
                        invalidate();
                        notifySelectionChanged();
                    } else {
                        // 轻点未拉开选区：清空并返回待圈选态
                        clearSelection();
                    }
                    return true;
                }
                return false;
            }
            default:
                return super.onTouchEvent(event);
        }
    }

    private void appendTracePoint(float x, float y) {
        if (traceCount >= traceXs.length) {
            int nextCap = traceXs.length * 2;
            float[] nx = new float[nextCap];
            float[] ny = new float[nextCap];
            System.arraycopy(traceXs, 0, nx, 0, traceCount);
            System.arraycopy(traceYs, 0, ny, 0, traceCount);
            traceXs = nx;
            traceYs = ny;
        }
        traceXs[traceCount] = x;
        traceYs[traceCount] = y;
        traceCount++;
    }

    private void notifySelectionChanged() {
        if (listener != null && hasSelection) {
            NormalizedRect norm = getNormalizedSelection();
            if (norm != null && norm.isValid()) {
                listener.onSelectionChanged(norm, new RectF(selectionRect));
            }
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int vw = getWidth();
        int vh = getHeight();
        if (vw <= 0 || vh <= 0) return;

        // 1. 绘制底层截屏位图
        if (sourceBitmap != null && !sourceBitmap.isRecycled()) {
            srcDrawRect.set(0, 0, sourceBitmap.getWidth(), sourceBitmap.getHeight());
            canvas.drawBitmap(sourceBitmap, srcDrawRect, contentRect, bitmapPaint);
        }

        // 2. 绘制压暗遮罩（四块拼合，硬件加速 100% 稳定无黑屏）
        if (hasSelection && selectionRect.width() > 0f && selectionRect.height() > 0f) {
            canvas.drawRect(0f, 0f, vw, selectionRect.top, scrimPaint);
            canvas.drawRect(0f, selectionRect.bottom, vw, vh, scrimPaint);
            canvas.drawRect(0f, selectionRect.top, selectionRect.left, selectionRect.bottom, scrimPaint);
            canvas.drawRect(selectionRect.right, selectionRect.top, vw, selectionRect.bottom, scrimPaint);

            // 3. 暖纸白外轮廓 + 森林青主边框
            float radius = dp(10);
            canvas.drawRoundRect(selectionRect, radius, radius, outerPaperStrokePaint);
            canvas.drawRoundRect(selectionRect, radius, radius, forestStrokePaint);

            // 微调时绘制轻盈三分辅助线
            if (adjustingSelection) {
                float thirdW = selectionRect.width() / 3f;
                float thirdH = selectionRect.height() / 3f;
                canvas.drawLine(selectionRect.left + thirdW, selectionRect.top,
                        selectionRect.left + thirdW, selectionRect.bottom, gridPaint);
                canvas.drawLine(selectionRect.left + thirdW * 2f, selectionRect.top,
                        selectionRect.left + thirdW * 2f, selectionRect.bottom, gridPaint);
                canvas.drawLine(selectionRect.left, selectionRect.top + thirdH,
                        selectionRect.right, selectionRect.top + thirdH, gridPaint);
                canvas.drawLine(selectionRect.left, selectionRect.top + thirdH * 2f,
                        selectionRect.right, selectionRect.top + thirdH * 2f, gridPaint);
            }

            // 4. 四角 L 型暖纸白+森林青微调手柄
            drawCornerHandles(canvas, selectionRect);
        } else {
            // 尚未完成圈选：整体轻压暗并渲染实时画圈轨迹
            scrimPaint.setAlpha(drawingStroke ? 0x66 : 0x52);
            canvas.drawRect(0f, 0f, vw, vh, scrimPaint);
            scrimPaint.setAlpha(0x99);
            if (drawingStroke && traceCount > 1) {
                canvas.drawPath(strokePath, traceGlowPaint);
                canvas.drawPath(strokePath, traceCorePaint);
            }
        }
    }

    private void drawCornerHandles(Canvas canvas, RectF r) {
        float arm = Math.min(dp(18), Math.min(r.width(), r.height()) * 0.32f);
        if (arm < dp(6)) return;
        drawLHandle(canvas, r.left, r.top, arm, arm);
        drawLHandle(canvas, r.right, r.top, -arm, arm);
        drawLHandle(canvas, r.left, r.bottom, arm, -arm);
        drawLHandle(canvas, r.right, r.bottom, -arm, -arm);
    }

    private void drawLHandle(Canvas canvas, float cx, float cy, float dx, float dy) {
        Path p = new Path();
        p.moveTo(cx + dx, cy);
        p.lineTo(cx, cy);
        p.lineTo(cx, cy + dy);
        canvas.drawPath(p, handlePaperPaint);
        canvas.drawPath(p, handleForestPaint);
    }

    private float dp(float value) {
        if (getResources() == null || getResources().getDisplayMetrics() == null) {
            return value * 2f;
        }
        return value * getResources().getDisplayMetrics().density;
    }
}
