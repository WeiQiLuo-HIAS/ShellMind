package io.github.shellmind;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 电脑推送成品统一打开与会内轻量条形预览组件：
 * - 统一承载电脑端经 `/api/exoskeleton/mobile/previews` 推送的交互式 HTML 画廊、图集/高清图片、PDF 与精排文档；
 * - 零裸 AlertDialog.Builder、零彩色 Emoji、亮暗自适应（暖纸白 × 森林青）。
 */
final class PushedPreviewLauncher {

    private PushedPreviewLauncher() {}

    /** 判断路径是否为可查电脑推送成品的真实项目目录（排除 @all 与免目录话题群）。 */
    static boolean isRealWorkspaceDir(String workspaceDir) {
        if (workspaceDir == null) return false;
        String s = workspaceDir.trim();
        if (s.isEmpty() || "@all".equals(s)) return false;
        String low = s.toLowerCase(Locale.ROOT);
        return !low.startsWith("group-") && !low.startsWith("thought-");
    }

    static void openPushedPreview(
            Context ctx,
            ExoMobileFilesClient.PushedPreviewItem item,
            ThemeManager theme
    ) {
        openPushedPreview(ctx, item, theme, null);
    }

    static void openPushedPreview(
            Context ctx,
            ExoMobileFilesClient.PushedPreviewItem item,
            ThemeManager theme,
            RichContentViewerDialog.OnPreviewFeedbackListener feedbackListener
    ) {
        if (ctx == null || item == null) return;
        ThemeManager t = theme != null ? theme : ThemeManager.load(ctx);
        if (item.isImage && item.files.size() > 1) {
            showMultiImageGalleryDialog(ctx, item, t, feedbackListener);
            return;
        }
        String fileId = item.primaryFileId;
        String name = item.primaryName;
        String mime = item.primaryMime;
        if (fileId.isEmpty() && !item.files.isEmpty()) {
            ExoMobileFilesClient.PushedPreviewFile first = item.files.get(0);
            fileId = first.fileId;
            if (name.isEmpty()) name = first.name;
            if (mime.isEmpty()) mime = first.mime;
        }
        if (fileId.isEmpty()) {
            toastOnMain(ctx, "该推送暂未附带可预览的文件");
            return;
        }
        openPushedFile(
                ctx,
                item.displayTitle(),
                fileId,
                name,
                mime,
                item.isHtml,
                item.isImage,
                item.isPdf,
                t,
                feedbackListener
        );
    }

    static void openPushedFile(
            Context ctx,
            String title,
            String fileId,
            String name,
            String mime,
            boolean isHtml,
            boolean isImage,
            boolean isPdf,
            ThemeManager theme
    ) {
        openPushedFile(ctx, title, fileId, name, mime, isHtml, isImage, isPdf, theme, null);
    }

    static void openPushedFile(
            Context ctx,
            String title,
            String fileId,
            String name,
            String mime,
            boolean isHtml,
            boolean isImage,
            boolean isPdf,
            ThemeManager theme,
            RichContentViewerDialog.OnPreviewFeedbackListener feedbackListener
    ) {
        if (ctx == null || fileId == null || fileId.trim().isEmpty()) {
            toastOnMain(ctx, "缺少可加载的文件标识");
            return;
        }
        final Context appCtx = ctx.getApplicationContext();
        final ThemeManager t = theme != null ? theme : ThemeManager.load(ctx);
        final String safeTitle = (title != null && !title.trim().isEmpty())
                ? title.trim() : ((name != null && !name.trim().isEmpty()) ? name.trim() : "电脑推送预览");
        final String cleanFileId = fileId.trim();
        final Dialog[] loadingHolder = new Dialog[1];
        final boolean[] cancelled = {false};
        runOnMain(() -> {
            Activity host = findHostActivity(ctx);
            if (host != null && (host.isFinishing() || host.isDestroyed())) return;
            Context uiCtx = host != null ? host : ctx;
            try {
                Dialog loading = createThemedCardDialog(uiCtx, t);
                LinearLayout card = buildDialogCardShell(uiCtx, "正在拉取预览", t);
                LinearLayout row = new LinearLayout(uiCtx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                android.widget.ProgressBar pb = new android.widget.ProgressBar(uiCtx);
                LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(dp(uiCtx, 22), dp(uiCtx, 22));
                pblp.setMarginEnd(dp(uiCtx, 10));
                row.addView(pb, pblp);
                TextView tv = new TextView(uiCtx);
                tv.setText("正在加载：" + clipLabel(safeTitle, 28));
                tv.setTextColor(c(t.textSecondary));
                tv.setTextSize(13f);
                row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                card.addView(row);
                loading.setCancelable(true);
                loading.setOnCancelListener(d -> cancelled[0] = true);
                presentThemedCardDialog(uiCtx, loading, card);
                loadingHolder[0] = loading;
            } catch (Throwable ignored) {
                toastOnMain(ctx, "正在加载预览：" + safeTitle);
            }
        });

        Runnable dismissLoading = () -> runOnMain(() -> {
            Dialog d = loadingHolder[0];
            loadingHolder[0] = null;
            if (d != null && d.isShowing()) {
                try { d.dismiss(); } catch (Throwable ignored) {}
            }
        });

        AppExecutors.runIo(() -> {
            ExoRemoteClient.DesktopFileDownloadResult dl = ExoMobileFilesClient.downloadFile(appCtx, cleanFileId);
            dismissLoading.run();
            if (cancelled[0]) return;
            if (dl == null || !dl.ok || dl.bytes.length == 0) {
                String err = (dl != null && !dl.error.isEmpty()) ? dl.error : "文件暂不可读，请检查电脑连接";
                toastLongOnMain(ctx, "无法打开预览：" + err);
                return;
            }
            String effectiveName = !dl.name.isEmpty() ? dl.name : (name != null ? name : "preview_file");
            String effectiveMime = (!dl.mime.isEmpty() && !"application/octet-stream".equals(dl.mime))
                    ? dl.mime
                    : ((mime != null && !mime.trim().isEmpty())
                            ? mime.trim()
                            : CameraCaptureProvider.inferMimeForName(effectiveName));
            boolean effectiveHtml = isHtml || dl.isHtml || ExoMobileFilesClient.isHtmlHint(effectiveName, effectiveMime);
            boolean effectivePdf = isPdf || dl.isPdf || ExoMobileFilesClient.isPdfHint(effectiveName, effectiveMime);
            boolean effectiveSvg = isSvgFile(effectiveName, effectiveMime);
            boolean effectiveImage = !effectiveSvg && (isImage || dl.isImage || ExoMobileFilesClient.isImageHint(effectiveName, effectiveMime));

            if (effectiveHtml) {
                Uri sharedUri = createSharedUriSafe(appCtx, effectiveName, dl.bytes);
                Runnable shareAction = sharedUri != null
                        ? () -> shareExternally(ctx, sharedUri, "text/html", safeTitle)
                        : null;
                RichContentViewerDialog.showHtmlBytesPreview(
                        ctx, safeTitle, dl.bytes, shareAction, feedbackListener, t);
                return;
            }
            if (effectiveSvg) {
                String svg = new String(dl.bytes, StandardCharsets.UTF_8);
                Uri sharedUri = createSharedUriSafe(appCtx, effectiveName, dl.bytes);
                Runnable shareAction = sharedUri != null
                        ? () -> shareExternally(ctx, sharedUri, "image/svg+xml", safeTitle)
                        : null;
                RichContentViewerDialog.showSvg(ctx, safeTitle, svg, shareAction, feedbackListener, t);
                return;
            }
            if (effectiveImage) {
                Uri sharedUri = createSharedUriSafe(appCtx, effectiveName, dl.bytes);
                Runnable openExt = sharedUri != null ? () -> openExternally(ctx, sharedUri, effectiveMime, effectiveName) : null;
                Runnable shareExt = sharedUri != null ? () -> shareExternally(ctx, sharedUri, effectiveMime, effectiveName) : null;
                RichContentViewerDialog.showImageBytesPreview(
                        ctx, safeTitle, effectiveName, dl.bytes, effectiveMime,
                        openExt, shareExt, feedbackListener, t);
                return;
            }
            if (effectivePdf) {
                Uri sharedUri = createSharedUriSafe(appCtx, effectiveName, dl.bytes);
                openPdfPagesAsync(ctx, safeTitle, effectiveName, dl.bytes, sharedUri, t);
                return;
            }
            if (isTextOrMarkdownFile(effectiveName, effectiveMime)) {
                String text = new String(dl.bytes, StandardCharsets.UTF_8);
                Uri sharedUri = createSharedUriSafe(appCtx, effectiveName, dl.bytes);
                Runnable shareAction = sharedUri != null
                        ? () -> shareExternally(ctx, sharedUri, effectiveMime, safeTitle)
                        : null;
                RichContentViewerDialog.showRichText(ctx, safeTitle, text, shareAction, feedbackListener, t);
                return;
            }
            Uri sharedUri = createSharedUriSafe(appCtx, effectiveName, dl.bytes);
            if (sharedUri != null) {
                runOnMain(() -> openExternally(ctx, sharedUri, effectiveMime, safeTitle));
            } else {
                toastOnMain(ctx, "文件已下载（" + formatSize(dl.bytes.length) + "）");
            }
        });
    }

    /** 构建紧凑单行「电脑推送」胶囊条；当 items 为空时返回 null（0 像素占位）。 */
    static View buildInlinePreviewStrip(
            Context ctx,
            List<ExoMobileFilesClient.PushedPreviewItem> items,
            ThemeManager theme,
            Runnable onOpenAll
    ) {
        return buildInlinePreviewStrip(ctx, items, theme, onOpenAll, null, false);
    }

    static View buildInlinePreviewStrip(
            Context ctx,
            List<ExoMobileFilesClient.PushedPreviewItem> items,
            ThemeManager theme,
            Runnable onOpenAll,
            RichContentViewerDialog.OnPreviewFeedbackListener feedbackListener
    ) {
        return buildInlinePreviewStrip(ctx, items, theme, onOpenAll, feedbackListener, false);
    }

    static View buildInlinePreviewStrip(
            Context ctx,
            List<ExoMobileFilesClient.PushedPreviewItem> items,
            ThemeManager theme,
            Runnable onOpenAll,
            RichContentViewerDialog.OnPreviewFeedbackListener feedbackListener,
            boolean forceWorkspacePrefix
    ) {
        if (ctx == null || items == null || items.isEmpty()) return null;
        ThemeManager t = theme != null ? theme : ThemeManager.load(ctx);

        LinearLayout strip = new LinearLayout(ctx);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setBaselineAligned(false);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setBackgroundColor(c(t.surface));
        strip.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));

        boolean showWorkspacePrefix = forceWorkspacePrefix || isCrossWorkspaceList(items);
        ExoMobileFilesClient.PushedPreviewItem latest = pickLatestItem(items);
        LinearLayout primaryChip = new LinearLayout(ctx);
        primaryChip.setOrientation(LinearLayout.HORIZONTAL);
        primaryChip.setBaselineAligned(false);
        primaryChip.setGravity(Gravity.CENTER_VERTICAL);
        primaryChip.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5));
        GradientDrawable chipBg = new GradientDrawable();
        chipBg.setColor(c(t.accentSoftHex()));
        chipBg.setCornerRadius(dp(ctx, 999));
        chipBg.setStroke(dp(ctx, 1), c(t.accent));
        primaryChip.setBackground(chipBg);
        primaryChip.setOnClickListener(v -> openPushedPreview(ctx, latest, t, feedbackListener));

        String prefixText = items.size() > 1
                ? ("电脑推送(" + items.size() + ") · ")
                : "电脑推送 · ";
        TextView tvPrefix = new TextView(ctx);
        tvPrefix.setText(prefixText);
        tvPrefix.setTextSize(12f);
        tvPrefix.setTypeface(null, Typeface.BOLD);
        tvPrefix.setTextColor(c(t.accentTextHex()));
        tvPrefix.setSingleLine(true);
        primaryChip.addView(tvPrefix, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(formatInlineStripTitle(latest, showWorkspacePrefix));
        tvTitle.setTextSize(12f);
        tvTitle.setTextColor(c(t.accentTextHex()));
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        primaryChip.addView(tvTitle, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvAction = new TextView(ctx);
        tvAction.setText("查看");
        tvAction.setTextSize(12f);
        tvAction.setTypeface(null, Typeface.BOLD);
        tvAction.setTextColor(c(t.accentTextHex()));
        tvAction.setSingleLine(true);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.setMarginStart(dp(ctx, 6));
        primaryChip.addView(tvAction, actLp);

        strip.addView(primaryChip, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (onOpenAll != null) {
            TextView btnAll = makeStripPill(ctx, "全部", t.bg, t.accentTextHex(), t.border, true);
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            alp.setMarginStart(dp(ctx, 6));
            btnAll.setOnClickListener(v -> onOpenAll.run());
            strip.addView(btnAll, alp);
        }

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(strip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View div = new View(ctx);
        div.setBackgroundColor(c(t.border));
        wrap.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return wrap;
    }

    static void bindInlinePreviewStrip(
            LinearLayout host,
            List<ExoMobileFilesClient.PushedPreviewItem> items,
            ThemeManager theme,
            Runnable onOpenAll
    ) {
        bindInlinePreviewStrip(host, items, theme, onOpenAll, null, false);
    }

    static void bindInlinePreviewStrip(
            LinearLayout host,
            List<ExoMobileFilesClient.PushedPreviewItem> items,
            ThemeManager theme,
            Runnable onOpenAll,
            RichContentViewerDialog.OnPreviewFeedbackListener feedbackListener
    ) {
        bindInlinePreviewStrip(host, items, theme, onOpenAll, feedbackListener, false);
    }

    static void bindInlinePreviewStrip(
            LinearLayout host,
            List<ExoMobileFilesClient.PushedPreviewItem> items,
            ThemeManager theme,
            Runnable onOpenAll,
            RichContentViewerDialog.OnPreviewFeedbackListener feedbackListener,
            boolean forceWorkspacePrefix
    ) {
        if (host == null) return;
        host.removeAllViews();
        View strip = buildInlinePreviewStrip(
                host.getContext(), items, theme, onOpenAll, feedbackListener, forceWorkspacePrefix);
        if (strip == null) {
            host.setVisibility(View.GONE);
            return;
        }
        host.addView(strip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        host.setVisibility(View.VISIBLE);
    }

    static boolean isCrossWorkspaceList(List<ExoMobileFilesClient.PushedPreviewItem> items) {
        if (items == null || items.size() < 2) return false;
        String firstKey = "";
        for (ExoMobileFilesClient.PushedPreviewItem item : items) {
            if (item == null) continue;
            String key = normalizeWorkspaceKey(item);
            if (key.isEmpty()) continue;
            if (firstKey.isEmpty()) {
                firstKey = key;
            } else if (!firstKey.equals(key)) {
                return true;
            }
        }
        return false;
    }

    static String formatInlineStripTitle(
            ExoMobileFilesClient.PushedPreviewItem item,
            boolean includeWorkspacePrefix
    ) {
        if (item == null) return "";
        String title = item.displayTitle();
        if (!includeWorkspacePrefix) return title;
        String ws = item.workspaceName != null ? item.workspaceName.trim() : "";
        if (ws.isEmpty()) return title;
        String prefix = "[" + ws + "]";
        if (title.startsWith(prefix)) return title;
        return prefix + " " + title;
    }

    private static String normalizeWorkspaceKey(ExoMobileFilesClient.PushedPreviewItem item) {
        if (item == null) return "";
        String ws = item.workspaceDir != null ? item.workspaceDir.trim() : "";
        if (!ws.isEmpty()) {
            String norm = ws.replace('\\', '/').toLowerCase(Locale.ROOT);
            while (norm.endsWith("/") && norm.length() > 1) {
                norm = norm.substring(0, norm.length() - 1);
            }
            return norm;
        }
        return item.workspaceName != null ? item.workspaceName.trim().toLowerCase(Locale.ROOT) : "";
    }

    private static long parsePreviewTimestampMs(String raw) {
        if (raw == null || raw.trim().isEmpty()) return -1L;
        String s = raw.trim();
        try {
            return java.time.Instant.parse(s).toEpochMilli();
        } catch (Throwable ignored) {}
        try {
            return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli();
        } catch (Throwable ignored) {}
        try {
            return Long.parseLong(s);
        } catch (Throwable ignored) {}
        return -1L;
    }

    /**
     * 优选横条主推条目：
     * - 跨项目聚合列表：一律严格选择排在最前的最新推送 items.get(0)，避免误选旧项目里带 isCurrent 的老预览；
     * - 单项目列表：默认优先最新 items.get(0)，仅当 isCurrent 与首项时间差极近（<= 60 秒或均无时间戳）时优先 isCurrent。
     */
    static ExoMobileFilesClient.PushedPreviewItem pickLatestItem(
            List<ExoMobileFilesClient.PushedPreviewItem> items
    ) {
        if (items == null || items.isEmpty()) return null;
        ExoMobileFilesClient.PushedPreviewItem first = null;
        for (ExoMobileFilesClient.PushedPreviewItem item : items) {
            if (item != null) {
                first = item;
                break;
            }
        }
        if (first == null) return null;
        if (first.isCurrent || isCrossWorkspaceList(items)) {
            return first;
        }
        long firstTs = parsePreviewTimestampMs(first.registeredAt);
        for (ExoMobileFilesClient.PushedPreviewItem item : items) {
            if (item == null || !item.isCurrent) continue;
            long curTs = parsePreviewTimestampMs(item.registeredAt);
            if (firstTs > 0L && curTs > 0L) {
                if (firstTs - curTs <= 60_000L) {
                    return item;
                }
                return first;
            }
            if (firstTs <= 0L && curTs <= 0L) {
                return item;
            }
            return first;
        }
        return first;
    }

    static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return Math.max(1L, bytes / 1024L) + " KB";
    }

    private static void showMultiImageGalleryDialog(
            Context ctx,
            ExoMobileFilesClient.PushedPreviewItem item,
            ThemeManager t,
            RichContentViewerDialog.OnPreviewFeedbackListener feedbackListener
    ) {
        Activity host = findHostActivity(ctx);
        if (host != null && (host.isFinishing() || host.isDestroyed())) return;
        final Context uiCtx = host != null ? host : ctx;
        final Context appCtx = uiCtx.getApplicationContext();
        final List<ExoMobileFilesClient.PushedPreviewFile> files = item.files;
        final RichContentViewerDialog.OnPreviewFeedbackListener effectiveFb =
                feedbackListener != null ? feedbackListener : RichContentViewerDialog.getDefaultFeedbackListener();

        Dialog dlg = new Dialog(uiCtx, t.isDark
                ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(uiCtx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(c(t.bg));

        LinearLayout header = new LinearLayout(uiCtx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setBaselineAligned(false);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(c(t.surface));
        header.setPadding(dp(uiCtx, 12), dp(uiCtx, 10), dp(uiCtx, 12), dp(uiCtx, 10));

        TextView btnClose = makeStripPill(uiCtx, "关闭", t.bg, t.textPrimary, t.border, true);
        btnClose.setOnClickListener(v -> dlg.dismiss());
        header.addView(btnClose);

        TextView tvTitle = new TextView(uiCtx);
        tvTitle.setText(item.displayTitle());
        tvTitle.setTextColor(c(t.textPrimary));
        tvTitle.setTextSize(14.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvTitle.setPadding(dp(uiCtx, 10), 0, dp(uiCtx, 8), 0);
        header.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvIndex = new TextView(uiCtx);
        tvIndex.setText("1 / " + files.size());
        tvIndex.setTextColor(c(t.accentTextHex()));
        tvIndex.setTextSize(12.2f);
        tvIndex.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams idxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        idxLp.setMarginEnd(dp(uiCtx, 8));
        header.addView(tvIndex, idxLp);

        TextView btnFeedbackToggle = makeStripPill(uiCtx, "提意见", t.accentSoftHex(), t.accentTextHex(), "", true);
        header.addView(btnFeedbackToggle);
        root.addView(header);

        View topDiv = new View(uiCtx);
        topDiv.setBackgroundColor(c(t.border));
        root.addView(topDiv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        TextView tvSub = new TextView(uiCtx);
        tvSub.setTextColor(c(t.textSecondary));
        tvSub.setTextSize(12f);
        tvSub.setPadding(dp(uiCtx, 14), dp(uiCtx, 8), dp(uiCtx, 14), dp(uiCtx, 4));
        root.addView(tvSub);

        ScrollView imgScroll = new ScrollView(uiCtx);
        imgScroll.setFillViewport(true);
        LinearLayout imgBox = new LinearLayout(uiCtx);
        imgBox.setOrientation(LinearLayout.VERTICAL);
        imgBox.setGravity(Gravity.CENTER);
        imgBox.setPadding(dp(uiCtx, 10), dp(uiCtx, 8), dp(uiCtx, 10), dp(uiCtx, 10));
        ImageView imageView = new ImageView(uiCtx);
        imageView.setAdjustViewBounds(true);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imgBox.addView(imageView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        imgScroll.addView(imgBox);
        root.addView(imgScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // 可折叠内联批注栏（边翻图集边直接发意见回对应会话）
        LinearLayout fbBox = new LinearLayout(uiCtx);
        fbBox.setOrientation(LinearLayout.HORIZONTAL);
        fbBox.setBaselineAligned(false);
        fbBox.setGravity(Gravity.CENTER_VERTICAL);
        fbBox.setBackgroundColor(c(t.surface));
        fbBox.setPadding(dp(uiCtx, 12), dp(uiCtx, 8), dp(uiCtx, 12), dp(uiCtx, 8));
        fbBox.setVisibility(View.GONE);
        android.widget.EditText etFb = new android.widget.EditText(uiCtx);
        etFb.setHint("对当前图提意见，直接发回会话…");
        etFb.setHintTextColor(c(t.textMuted));
        etFb.setTextColor(c(t.textPrimary));
        etFb.setTextSize(13f);
        etFb.setPadding(dp(uiCtx, 10), dp(uiCtx, 7), dp(uiCtx, 10), dp(uiCtx, 7));
        etFb.setBackground(roundBox(uiCtx, t.inputBg, t.border, 16));
        LinearLayout.LayoutParams etFbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        etFbLp.setMarginEnd(dp(uiCtx, 8));
        fbBox.addView(etFb, etFbLp);
        Button btnSendFb = makeButton(uiCtx, "发送", true, t);
        fbBox.addView(btnSendFb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(fbBox);

        btnFeedbackToggle.setOnClickListener(v -> {
            boolean open = fbBox.getVisibility() != View.VISIBLE;
            fbBox.setVisibility(open ? View.VISIBLE : View.GONE);
            if (open) etFb.requestFocus();
        });

        LinearLayout navBar = new LinearLayout(uiCtx);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBaselineAligned(false);
        navBar.setGravity(Gravity.CENTER_VERTICAL);
        navBar.setBackgroundColor(c(t.surface));
        navBar.setPadding(dp(uiCtx, 12), dp(uiCtx, 8), dp(uiCtx, 12), dp(uiCtx, 10));

        Button btnPrev = makeButton(uiCtx, "上一张", false, t);
        Button btnShare = makeButton(uiCtx, "保存/分享", false, t);
        Button btnNext = makeButton(uiCtx, "下一张", true, t);

        LinearLayout.LayoutParams lpPrev = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lpPrev.setMarginEnd(dp(uiCtx, 6));
        LinearLayout.LayoutParams lpShare = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f);
        lpShare.setMarginEnd(dp(uiCtx, 6));
        LinearLayout.LayoutParams lpNext = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        navBar.addView(btnPrev, lpPrev);
        navBar.addView(btnShare, lpShare);
        navBar.addView(btnNext, lpNext);
        root.addView(navBar);

        final int[] curIdx = {0};
        final Map<Integer, Bitmap> bmpCache = new HashMap<>();
        final Map<Integer, byte[]> bytesCache = new HashMap<>();
        final Map<Integer, Uri> uriCache = new HashMap<>();
        final int[] reqSeq = {0};

        btnSendFb.setOnClickListener(v -> {
            String raw = etFb.getText() != null ? etFb.getText().toString().trim() : "";
            if (raw.isEmpty()) {
                toastOnMain(uiCtx, "请先输入批注意见");
                return;
            }
            ExoMobileFilesClient.PushedPreviewFile curFile = files.get(curIdx[0]);
            etFb.setText("");
            fbBox.setVisibility(View.GONE);
            if (effectiveFb != null) {
                effectiveFb.onPreviewFeedback(item.displayTitle(), curFile.displayName(), raw);
                toastOnMain(uiCtx, "意见已发回对应会话");
            } else {
                toastOnMain(uiCtx, "当前入口未绑定会话");
            }
        });

        // 点击当前图片可直接进入原生全屏双指缩放查看器
        imageView.setOnClickListener(v -> {
            int idx = curIdx[0];
            byte[] rawBytes = bytesCache.get(idx);
            if (rawBytes != null && rawBytes.length > 0) {
                ExoMobileFilesClient.PushedPreviewFile f = files.get(idx);
                Uri uri = uriCache.get(idx);
                Runnable openExt = uri != null ? () -> openExternally(uiCtx, uri, f.mime, f.displayName()) : null;
                Runnable shareExt = uri != null ? () -> shareExternally(uiCtx, uri, f.mime, f.displayName()) : null;
                RichContentViewerDialog.showImageBytesPreview(
                        uiCtx, item.displayTitle(), f.displayName(), rawBytes, f.mime,
                        openExt, shareExt, effectiveFb, t);
            }
        });

        final Runnable[] loadAt = new Runnable[1];
        loadAt[0] = () -> {
            int idx = curIdx[0];
            ExoMobileFilesClient.PushedPreviewFile f = files.get(idx);
            tvIndex.setText((idx + 1) + " / " + files.size());
            tvSub.setText(f.displayName() + "（点图可双指放大）");
            btnPrev.setEnabled(idx > 0);
            btnPrev.setAlpha(idx > 0 ? 1f : 0.45f);
            btnNext.setEnabled(idx < files.size() - 1);
            btnNext.setAlpha(idx < files.size() - 1 ? 1f : 0.45f);

            Bitmap cached = bmpCache.get(idx);
            if (cached != null) {
                imageView.setImageBitmap(cached);
                return;
            }
            imageView.setImageDrawable(null);
            tvSub.setText("正在加载 " + f.displayName() + "…");
            final int mySeq = ++reqSeq[0];
            AppExecutors.runIo(() -> {
                ExoRemoteClient.DesktopFileDownloadResult dl = ExoMobileFilesClient.downloadFile(appCtx, f.fileId);
                Bitmap decoded = (dl != null && dl.ok && dl.bytes.length > 0) ? decodeBitmapSafely(dl.bytes) : null;
                Uri uri = (dl != null && dl.ok && dl.bytes.length > 0)
                        ? createSharedUriSafe(appCtx, !dl.name.isEmpty() ? dl.name : f.name, dl.bytes)
                        : null;
                runOnMain(() -> {
                    if (!dlg.isShowing() || mySeq != reqSeq[0]) return;
                    if (decoded != null) {
                        bmpCache.put(idx, decoded);
                        bytesCache.put(idx, dl.bytes);
                        if (uri != null) uriCache.put(idx, uri);
                        imageView.setImageBitmap(decoded);
                        tvSub.setText(f.displayName() + (f.size > 0 ? (" · " + formatSize(f.size)) : "") + " · 点图放大");
                    } else {
                        String err = (dl != null && !dl.error.isEmpty()) ? dl.error : "图片加载失败";
                        tvSub.setText(err);
                    }
                });
            });
        };

        btnPrev.setOnClickListener(v -> {
            if (curIdx[0] > 0) {
                curIdx[0]--;
                loadAt[0].run();
            }
        });
        btnNext.setOnClickListener(v -> {
            if (curIdx[0] < files.size() - 1) {
                curIdx[0]++;
                loadAt[0].run();
            }
        });
        btnShare.setOnClickListener(v -> {
            Uri uri = uriCache.get(curIdx[0]);
            ExoMobileFilesClient.PushedPreviewFile f = files.get(curIdx[0]);
            if (uri != null) {
                shareExternally(uiCtx, uri, f.mime, f.displayName());
            } else {
                toastOnMain(uiCtx, "图片仍在加载中，请稍候");
            }
        });

        dlg.setContentView(root);
        dlg.show();
        Window win = dlg.getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }
        loadAt[0].run();
    }

    private static void showSingleImageDialog(
            Context ctx,
            String title,
            String fileName,
            String mime,
            Bitmap bmp,
            Uri sharedUri,
            ThemeManager t
    ) {
        Activity host = findHostActivity(ctx);
        if (host != null && (host.isFinishing() || host.isDestroyed())) return;
        Context uiCtx = host != null ? host : ctx;
        if (bmp == null) {
            if (sharedUri != null) openExternally(uiCtx, sharedUri, mime, title);
            else toastOnMain(uiCtx, "图片暂无法解码预览");
            return;
        }
        Dialog dlg = createThemedCardDialog(uiCtx, t);
        LinearLayout card = buildDialogCardShell(uiCtx, title, t);

        ScrollView sv = new ScrollView(uiCtx);
        ImageView iv = new ImageView(uiCtx);
        iv.setImageBitmap(bmp);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        sv.addView(iv, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        int maxH = Math.round(uiCtx.getResources().getDisplayMetrics().heightPixels * 0.62f);
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.min(dp(uiCtx, 460), maxH)));

        LinearLayout bar = new LinearLayout(uiCtx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        bar.setPadding(0, dp(uiCtx, 10), 0, 0);
        if (sharedUri != null) {
            Button btnOpen = makeButton(uiCtx, "系统打开", false, t);
            btnOpen.setOnClickListener(v -> openExternally(uiCtx, sharedUri, mime, fileName));
            LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp1.setMarginEnd(dp(uiCtx, 6));
            bar.addView(btnOpen, lp1);

            Button btnShare = makeButton(uiCtx, "分享", false, t);
            btnShare.setOnClickListener(v -> shareExternally(uiCtx, sharedUri, mime, fileName));
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp2.setMarginEnd(dp(uiCtx, 6));
            bar.addView(btnShare, lp2);
        }
        Button btnClose = makeButton(uiCtx, "关闭", true, t);
        btnClose.setOnClickListener(v -> dlg.dismiss());
        bar.addView(btnClose);
        card.addView(bar);

        presentThemedCardDialog(uiCtx, dlg, card);
    }

    private static void openPdfPagesAsync(
            Context ctx,
            String title,
            String fileName,
            byte[] pdfBytes,
            Uri sharedUri,
            ThemeManager t
    ) {
        AppExecutors.runBackground(() -> {
            List<Bitmap> pages = new ArrayList<>();
            int totalPages = 0;
            File tmpFile = null;
            try {
                tmpFile = new File(ctx.getCacheDir(), "sm_pv_pdf_" + System.currentTimeMillis() + ".pdf");
                try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                    fos.write(pdfBytes);
                }
                int screenW = ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null
                        ? ctx.getResources().getDisplayMetrics().widthPixels : 960;
                int targetW = Math.max(720, Math.min(1280, screenW - dp(ctx, 40)));
                try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmpFile, ParcelFileDescriptor.MODE_READ_ONLY);
                     PdfRenderer renderer = new PdfRenderer(pfd)) {
                    totalPages = renderer.getPageCount();
                    int limit = Math.min(totalPages, 12);
                    for (int i = 0; i < limit; i++) {
                        PdfRenderer.Page page = renderer.openPage(i);
                        try {
                            int pw = Math.max(1, page.getWidth());
                            int ph = Math.max(1, page.getHeight());
                            int rh = Math.max(1, (int) Math.round((double) ph * targetW / pw));
                            Bitmap bmp = Bitmap.createBitmap(targetW, rh, Bitmap.Config.ARGB_8888);
                            bmp.eraseColor(Color.WHITE);
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            pages.add(bmp);
                        } finally {
                            page.close();
                        }
                    }
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("PushedPreview", "renderPdf", err);
                for (Bitmap b : pages) {
                    try { b.recycle(); } catch (Throwable ignored) {}
                }
                pages.clear();
            } finally {
                if (tmpFile != null) {
                    try {
                        //noinspection ResultOfMethodCallIgnored
                        tmpFile.delete();
                    } catch (Throwable ignored) {}
                }
            }
            final int finalTotal = totalPages;
            runOnMain(() -> {
                Activity host = findHostActivity(ctx);
                if (host != null && (host.isFinishing() || host.isDestroyed())) return;
                Context uiCtx = host != null ? host : ctx;
                if (pages.isEmpty()) {
                    if (sharedUri != null) openExternally(uiCtx, sharedUri, "application/pdf", fileName);
                    else toastLongOnMain(uiCtx, "PDF 预览失败，请用其他应用打开");
                    return;
                }
                Dialog dlg = createThemedCardDialog(uiCtx, t);
                LinearLayout card = buildDialogCardShell(uiCtx, title, t);

                ScrollView sv = new ScrollView(uiCtx);
                LinearLayout box = new LinearLayout(uiCtx);
                box.setOrientation(LinearLayout.VERTICAL);
                for (int i = 0; i < pages.size(); i++) {
                    ImageView iv = new ImageView(uiCtx);
                    iv.setImageBitmap(pages.get(i));
                    iv.setAdjustViewBounds(true);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    GradientDrawable ibg = new GradientDrawable();
                    ibg.setColor(Color.WHITE);
                    ibg.setStroke(Math.max(1, dp(uiCtx, 1) / 2), c(t.border));
                    iv.setBackground(ibg);
                    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    ilp.bottomMargin = dp(uiCtx, 4);
                    box.addView(iv, ilp);

                    TextView tvPage = new TextView(uiCtx);
                    tvPage.setText("第 " + (i + 1) + " / " + finalTotal + " 页");
                    tvPage.setTextColor(c(t.textMuted));
                    tvPage.setTextSize(11f);
                    tvPage.setGravity(Gravity.CENTER);
                    tvPage.setPadding(0, 0, 0, dp(uiCtx, 10));
                    box.addView(tvPage);
                }
                if (finalTotal > pages.size()) {
                    TextView tvMore = new TextView(uiCtx);
                    tvMore.setText("已预览前 " + pages.size() + " 页（共 " + finalTotal + " 页），可点下方用其他应用看全文");
                    tvMore.setTextColor(c(t.textMuted));
                    tvMore.setTextSize(11.5f);
                    tvMore.setGravity(Gravity.CENTER);
                    tvMore.setPadding(dp(uiCtx, 4), 0, dp(uiCtx, 4), dp(uiCtx, 8));
                    box.addView(tvMore);
                }
                sv.addView(box);
                int maxH = Math.round(uiCtx.getResources().getDisplayMetrics().heightPixels * 0.64f);
                card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.min(dp(uiCtx, 480), maxH)));

                LinearLayout bar = new LinearLayout(uiCtx);
                bar.setOrientation(LinearLayout.HORIZONTAL);
                bar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                bar.setPadding(0, dp(uiCtx, 10), 0, 0);
                if (sharedUri != null) {
                    Button btnOpen = makeButton(uiCtx, "用其他应用打开", false, t);
                    btnOpen.setOnClickListener(v -> openExternally(uiCtx, sharedUri, "application/pdf", fileName));
                    LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    lp1.setMarginEnd(dp(uiCtx, 6));
                    bar.addView(btnOpen, lp1);
                }
                Button btnClose = makeButton(uiCtx, "关闭", true, t);
                btnClose.setOnClickListener(v -> dlg.dismiss());
                bar.addView(btnClose);
                card.addView(bar);

                presentThemedCardDialog(uiCtx, dlg, card);
            });
        });
    }

    private static boolean isSvgFile(String name, String mime) {
        String lm = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        String ln = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lm.contains("svg") || ln.endsWith(".svg");
    }

    private static boolean isTextOrMarkdownFile(String name, String mime) {
        String lm = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        if (lm.startsWith("text/") || lm.contains("json") || lm.contains("markdown")) return true;
        String ln = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return ln.endsWith(".md") || ln.endsWith(".markdown") || ln.endsWith(".txt")
                || ln.endsWith(".csv") || ln.endsWith(".json") || ln.endsWith(".log")
                || ln.endsWith(".yaml") || ln.endsWith(".yml");
    }

    private static Bitmap decodeBitmapSafely(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            int maxDim = Math.max(opts.outWidth, opts.outHeight);
            int sample = 1;
            while (maxDim / sample > 2048) {
                sample *= 2;
            }
            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, decodeOpts);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn("PushedPreview", "decodeBitmap", err);
            return null;
        }
    }

    private static Uri createSharedUriSafe(Context appCtx, String fileName, byte[] bytes) {
        try {
            return CameraCaptureProvider.saveAndCreateSharedFileUri(appCtx, fileName, bytes);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn("PushedPreview", "createSharedUri", err);
            return null;
        }
    }

    private static void openExternally(Context ctx, Uri uri, String mime, String title) {
        if (ctx == null || uri == null) return;
        String safeMime = (mime != null && !mime.trim().isEmpty()) ? mime.trim() : "*/*";
        try {
            Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(uri, safeMime);
            view.setClipData(ClipData.newRawUri("", uri));
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent chooser = Intent.createChooser(view, "选择应用查看文件");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(chooser);
        } catch (Throwable t) {
            shareExternally(ctx, uri, safeMime, title);
        }
    }

    private static void shareExternally(Context ctx, Uri uri, String mime, String title) {
        if (ctx == null || uri == null) return;
        String safeMime = (mime != null && !mime.trim().isEmpty()) ? mime.trim() : "*/*";
        try {
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType(safeMime);
            share.putExtra(Intent.EXTRA_STREAM, uri);
            if (title != null && !title.trim().isEmpty()) {
                share.putExtra(Intent.EXTRA_SUBJECT, title.trim());
            }
            share.setClipData(ClipData.newRawUri(title != null ? title : "", uri));
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent chooser = Intent.createChooser(share, "分享电脑推送成品");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(chooser);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn("PushedPreview", "shareExternally", err);
            toastLongOnMain(ctx, "手机里暂时没有能打开这个文件的应用");
        }
    }

    private static Dialog createThemedCardDialog(Context uiCtx, ThemeManager t) {
        Dialog dlg = new Dialog(uiCtx, t.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog
                : android.R.style.Theme_DeviceDefault_Light_Dialog);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        return dlg;
    }

    private static LinearLayout buildDialogCardShell(Context uiCtx, String title, ThemeManager t) {
        LinearLayout card = new LinearLayout(uiCtx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(uiCtx, 16), dp(uiCtx, 14), dp(uiCtx, 16), dp(uiCtx, 12));
        card.setBackground(roundBox(uiCtx, t.surface, t.borderStrong, 16));

        TextView tvTitle = new TextView(uiCtx);
        tvTitle.setText(title != null ? title : "预览");
        tvTitle.setTextColor(c(t.textPrimary));
        tvTitle.setTextSize(15.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvTitle.setPadding(0, 0, 0, dp(uiCtx, 10));
        card.addView(tvTitle);
        return card;
    }

    private static void presentThemedCardDialog(Context uiCtx, Dialog dlg, LinearLayout card) {
        dlg.setContentView(card);
        dlg.show();
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = uiCtx.getResources().getDisplayMetrics().widthPixels;
            int maxW = Math.min(dp(uiCtx, 440), Math.round(screenW * 0.92f));
            win.setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private static TextView makeStripPill(
            Context ctx,
            String label,
            String bgHex,
            String fgHex,
            String strokeHex,
            boolean bold
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(11.8f);
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(c(fgHex));
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        tv.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5));
        tv.setBackground(roundBox(ctx, bgHex, strokeHex, 99));
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private static Button makeButton(Context ctx, String label, boolean primary, ThemeManager t) {
        Button b = new Button(ctx);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(12.6f);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinHeight(dp(ctx, 36));
        b.setMinimumHeight(dp(ctx, 36));
        b.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));
        b.setTextColor(c(primary ? t.primaryBtnFg : t.textPrimary));
        b.setBackground(roundBox(ctx, primary ? t.primaryBtnBg : t.bg, primary ? null : t.border, 10));
        return b;
    }

    private static String clipLabel(String raw, int maxChars) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.length() <= maxChars) return s;
        return s.substring(0, Math.max(1, maxChars - 1)) + "…";
    }

    private static Activity findHostActivity(Context ctx) {
        Context cur = ctx;
        int guard = 0;
        while (cur instanceof ContextWrapper && guard < 12) {
            if (cur instanceof Activity) return (Activity) cur;
            cur = ((ContextWrapper) cur).getBaseContext();
            guard++;
        }
        return (cur instanceof Activity) ? (Activity) cur : null;
    }

    private static void runOnMain(Runnable task) {
        Looper main = Looper.getMainLooper();
        if (main == null) return;
        if (Looper.myLooper() == main) task.run();
        else new Handler(main).post(task);
    }

    private static void toastOnMain(Context ctx, String msg) {
        if (ctx == null || msg == null || msg.isEmpty()) return;
        Context app = ctx.getApplicationContext();
        runOnMain(() -> Toast.makeText(app, msg, Toast.LENGTH_SHORT).show());
    }

    private static void toastLongOnMain(Context ctx, String msg) {
        if (ctx == null || msg == null || msg.isEmpty()) return;
        Context app = ctx.getApplicationContext();
        runOnMain(() -> Toast.makeText(app, msg, Toast.LENGTH_LONG).show());
    }

    private static GradientDrawable roundBox(Context ctx, String fillHex, String strokeHex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(c(fillHex));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            d.setStroke(Math.max(1, dp(ctx, 1) / 2), c(strokeHex));
        }
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    private static int c(String hex) {
        return ThemeManager.parseColorSafe(hex, Color.GRAY);
    }

    private static int dp(Context ctx, int value) {
        if (ctx == null || ctx.getResources() == null || ctx.getResources().getDisplayMetrics() == null) {
            return value;
        }
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }
}
