package io.github.shellmind;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 电脑近期文件与成果速览/下载/全屏看图/内置 PDF 预览控制器：
 * 从 {@link MainActivity} 拆出，经 exo-e2ee-v1 只读拉取电脑文件并在离线时无缝切回本地缓存。
 */
final class DesktopFilesBrowserDialog {

    private final MainActivity host;

    DesktopFilesBrowserDialog(MainActivity host) {
        this.host = host;
    }

    private File getExoFilesCacheDir() {
        File dir = new File(host.getCacheDir(), "exo_files_cache");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private void saveDesktopFileToLocalCache(String fileName, byte[] bytes) {
        if (fileName == null || fileName.trim().isEmpty() || bytes == null || bytes.length == 0) {
            return;
        }
        try {
            File dir = getExoFilesCacheDir();
            String safeName = fileName.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
            if (safeName.isEmpty()) {
                safeName = "file_" + System.currentTimeMillis();
            }
            File out = new File(dir, safeName);
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                fos.write(bytes);
            }
            //noinspection ResultOfMethodCallIgnored
            out.setLastModified(System.currentTimeMillis());
            File[] all = dir.listFiles();
            if (all != null && all.length > 15) {
                java.util.Arrays.sort(all, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                for (int i = 15; i < all.length; i++) {
                    //noinspection ResultOfMethodCallIgnored
                    all[i].delete();
                }
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn("DesktopFiles", "saveLocalCache", err);
        }
    }

    private static boolean isImageFileName(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".bmp");
    }

    private static boolean isPdfFileName(String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".pdf");
    }

    private static String inferMimeFromName(String name) {
        return CameraCaptureProvider.inferMimeForName(name);
    }

    private List<File> listCachedDesktopFiles(String kindReq) {
        List<File> result = new ArrayList<>();
        File dir = getExoFilesCacheDir();
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return result;
        java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        String kind = kindReq == null ? "" : kindReq.trim().toLowerCase(Locale.ROOT);
        for (File f : files) {
            if (f == null || !f.isFile() || f.length() <= 0) continue;
            String n = f.getName();
            boolean img = isImageFileName(n);
            boolean pdf = isPdfFileName(n);
            if ("image".equals(kind) && !img) continue;
            if ("pdf".equals(kind) && !pdf) continue;
            if ("doc".equals(kind) && (img || pdf)) continue;
            result.add(f);
        }
        return result;
    }

    void show() {
        if (host.isFinishing() || host.isDestroyed()) return;
        final ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(host.getApplicationContext());
        if (activeHost == null || !activeHost.hasAnyEndpoint()) {
            host.toast("请先连上电脑后再查看电脑里的文件");
            return;
        }
        final ThemeManager theme = host.currentTheme();
        final boolean initialOnline = host.captureCurrentConnectionSnapshot().isEngineConnected();
        final int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        final int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        final int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        final int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        final int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);

        LinearLayout root = new LinearLayout(host);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(host.dp(18), host.dp(16), host.dp(18), host.dp(10));

        TextView tvTitle = new TextView(host);
        tvTitle.setText("电脑文件");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        root.addView(tvTitle);

        TextView tvSub = new TextView(host);
        tvSub.setText(initialOnline
                ? "直接查看电脑里最近的图片、PDF 和文档，点一下就能看。"
                : "当前暂未连上电脑，下面显示手机里已缓存的最近文件。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, host.dp(4), 0, host.dp(10));
        root.addView(tvSub);

        final String[] currentKind = {""};
        final TextView tvStatus = new TextView(host);
        tvStatus.setText(initialOnline ? "正在读取电脑近期文件…" : "正在读取手机里已缓存的文件…");
        tvStatus.setTextColor(textMuted);
        tvStatus.setTextSize(12f);
        tvStatus.setPadding(0, host.dp(6), 0, host.dp(8));

        final LinearLayout listBox = new LinearLayout(host);
        listBox.setOrientation(LinearLayout.VERTICAL);
        ScrollView listScroll = new ScrollView(host);
        listScroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        listScroll.addView(listBox);

        final Runnable[] reloadRef = new Runnable[1];
        LinearLayout filterRow = new LinearLayout(host);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setBaselineAligned(false);
        String[][] filters = {{"全部", ""}, {"图片", "image"}, {"PDF", "pdf"}, {"文档", "doc"}};
        float[] filterWeights = {1f, 1f, 1f, 1f};
        final List<Button> filterBtns = new ArrayList<>();
        for (int i = 0; i < filters.length; i++) {
            final int idx = i;
            final String lbl = filters[i][0];
            final String k = filters[i][1];
            boolean initSel = (i == 0);
            Button fb = host.makeActionBtn(lbl,
                    initSel ? theme.primaryBtnBg : theme.surface,
                    initSel ? theme.primaryBtnFg : theme.textPrimary);
            fb.setTextSize(11.5f);
            fb.setSingleLine(true);
            fb.setEllipsize(null);
            fb.setMinWidth(0);
            fb.setMinimumWidth(0);
            host.applyBtnHeightSpec(fb, 34, 4, 4);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, filterWeights[i]);
            if (i < filters.length - 1) flp.setMarginEnd(host.dp(6));
            fb.setLayoutParams(flp);
            filterBtns.add(fb);
            fb.setOnClickListener(v -> {
                currentKind[0] = k;
                for (int j = 0; j < filterBtns.size(); j++) {
                    Button b = filterBtns.get(j);
                    boolean active = (j == idx);
                    b.setTextColor(ThemeManager.parseColorSafe(
                            active ? theme.primaryBtnFg : theme.textPrimary, Color.BLACK));
                    GradientDrawable g = new GradientDrawable();
                    g.setColor(ThemeManager.parseColorSafe(
                            active ? theme.primaryBtnBg : theme.surface, Color.LTGRAY));
                    if (!active) {
                        g.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
                    }
                    g.setCornerRadius(host.dp(10));
                    b.setBackground(g);
                }
                if (reloadRef[0] != null) reloadRef[0].run();
            });
            filterRow.addView(fb);
        }
        root.addView(filterRow);
        root.addView(tvStatus);
        root.addView(listScroll);

        final Runnable[] renderOfflineCacheRef = new Runnable[1];
        renderOfflineCacheRef[0] = () -> {
            listBox.removeAllViews();
            List<File> cached = listCachedDesktopFiles(currentKind[0]);
            if (cached.isEmpty()) {
                tvStatus.setText("当前暂未连上电脑，这个分类下也没有已缓存的本地文件。");
                return;
            }
            tvStatus.setText("当前暂未连上电脑 · 已缓存 " + cached.size() + " 份本地文件，点一下直接看");
            for (final File cf : cached) {
                LinearLayout row = new LinearLayout(host);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
                GradientDrawable rBg = new GradientDrawable();
                rBg.setColor(surfaceColor);
                rBg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
                rBg.setCornerRadius(host.dp(10));
                row.setBackground(rBg);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = host.dp(7);
                row.setLayoutParams(rlp);

                String name = cf.getName();
                String tag = isPdfFileName(name) ? "[PDF] " : (isImageFileName(name) ? "[图片] " : "[文档] ");
                TextView tvName = new TextView(host);
                tvName.setText(tag + name);
                tvName.setTextColor(textPrimary);
                tvName.setTextSize(13f);
                tvName.setTypeface(null, Typeface.BOLD);
                row.addView(tvName);

                long sz = cf.length();
                String sizeStr = sz >= 1024 * 1024
                        ? String.format(Locale.US, "%.1f MB", sz / (1024.0 * 1024.0))
                        : Math.max(1, sz / 1024) + " KB";
                TextView tvMeta = new TextView(host);
                tvMeta.setText("手机本地缓存 · " + sizeStr);
                tvMeta.setTextColor(textMuted);
                tvMeta.setTextSize(11.2f);
                tvMeta.setPadding(0, host.dp(3), 0, 0);
                row.addView(tvMeta);

                row.setOnClickListener(v -> openCachedDesktopFileAsync(cf));
                listBox.addView(row);
            }
        };

        reloadRef[0] = () -> {
            if (AutoStealthGuard.isLevel1ManualStealthActive(host)) {
                tvSub.setText("当前处于隐身模式，下面显示手机里已缓存的最近文件。");
                renderOfflineCacheRef[0].run();
                return;
            }
            tvStatus.setText("正在经加密通道读取电脑文件列表…");
            listBox.removeAllViews();
            final String kindReq = currentKind[0];
            AppExecutors.runIo(() -> {
                ExoRemoteClient.DesktopFileListResult res =
                        ExoRemoteClient.listDesktopRecentFiles(host.getApplicationContext(), activeHost, "", kindReq);
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    listBox.removeAllViews();
                    if (!res.ok) {
                        tvSub.setText("当前暂未连上电脑，已切到手机本地缓存。");
                        renderOfflineCacheRef[0].run();
                        return;
                    }
                    if (!res.channelUsed.isEmpty()) {
                        host.notifyEngineChannelSuccess(res.channelUsed);
                    }
                    tvSub.setText("直接查看电脑里最近的图片、PDF 和文档，点一下就能预览或分享。");
                    if (res.files.isEmpty()) {
                        tvStatus.setText("这个分类下暂未找到近期文件");
                        return;
                    }
                    tvStatus.setText("共 " + res.files.size() + " 份电脑文件，点一下直接查看");
                    for (final ExoRemoteClient.DesktopFileEntry entry : res.files) {
                        LinearLayout row = new LinearLayout(host);
                        row.setOrientation(LinearLayout.VERTICAL);
                        row.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
                        GradientDrawable rBg = new GradientDrawable();
                        rBg.setColor(surfaceColor);
                        rBg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
                        rBg.setCornerRadius(host.dp(10));
                        row.setBackground(rBg);
                        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                        rlp.bottomMargin = host.dp(7);
                        row.setLayoutParams(rlp);

                        String tag = entry.isPdf ? "[PDF] " : (entry.isImage ? "[图片] " : "[文档] ");
                        TextView tvName = new TextView(host);
                        tvName.setText(tag + entry.name);
                        tvName.setTextColor(textPrimary);
                        tvName.setTextSize(13f);
                        tvName.setTypeface(null, Typeface.BOLD);
                        row.addView(tvName);

                        String sizeStr = entry.size >= 1024 * 1024
                                ? String.format(Locale.US, "%.1f MB", entry.size / (1024.0 * 1024.0))
                                : Math.max(1, entry.size / 1024) + " KB";
                        TextView tvMeta = new TextView(host);
                        tvMeta.setText(entry.folderLabel + " · " + sizeStr);
                        tvMeta.setTextColor(textMuted);
                        tvMeta.setTextSize(11.2f);
                        tvMeta.setPadding(0, host.dp(3), 0, 0);
                        row.addView(tvMeta);

                        row.setOnClickListener(v -> downloadAndPreviewDesktopFileAsync(activeHost, entry));
                        listBox.addView(row);
                    }
                });
            });
        };

        reloadRef[0].run();
        AlertDialog.Builder dlgBuilder = host.createThemedDialogBuilder()
                .setView(root)
                .setNegativeButton("关闭", null);
        if (initialOnline) {
            dlgBuilder.setNeutralButton("传手机文件给电脑", (d, w) -> {
                Intent pickFile = new Intent(Intent.ACTION_GET_CONTENT);
                pickFile.setType("*/*");
                pickFile.addCategory(Intent.CATEGORY_OPENABLE);
                host.startActivityForResult(Intent.createChooser(pickFile, "选择要发送给电脑的文件"), MainActivity.REQ_PICK_FILE);
            });
        } else {
            dlgBuilder.setNeutralButton("重新连接电脑", (d, w) -> host.openPairConnectDialog());
        }
        host.showThemedDialog(dlgBuilder);
    }

    private void openCachedDesktopFileAsync(final File cachedFile) {
        if (cachedFile == null || !cachedFile.exists()) {
            host.toast("本地缓存文件已不存在");
            return;
        }
        AppExecutors.runIo(() -> {
            try (java.io.FileInputStream fis = new java.io.FileInputStream(cachedFile);
                 java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = fis.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                final byte[] bytes = bos.toByteArray();
                final String name = cachedFile.getName();
                final String mime = inferMimeFromName(name);
                previewDesktopFileBytesAsync(name, bytes, mime, isImageFileName(name), isPdfFileName(name));
            } catch (Throwable e) {
                ExoRemoteClient.logWarn("DesktopFiles", "readCachedFile", e);
                host.runOnUiThread(() -> {
                    if (!host.isFinishing() && !host.isDestroyed()) {
                        host.toast("本地文件读取失败");
                    }
                });
            }
        });
    }

    private void downloadAndPreviewDesktopFileAsync(
            final ExoHostProfileStore.HostProfile activeHost,
            final ExoRemoteClient.DesktopFileEntry entry
    ) {
        final ExoHostProfileStore.HostProfile freshHost = ExoHostProfileStore.resolveFreshSamePairHost(
                host.getApplicationContext(), activeHost);
        if (freshHost == null) {
            host.toastLong("配对电脑已切换，请重新打开电脑文件列表");
            return;
        }
        host.toast("正在加密下载：" + entry.name);
        AppExecutors.runIo(() -> {
            ExoRemoteClient.DesktopFileDownloadResult dl =
                    ExoRemoteClient.downloadDesktopFile(host.getApplicationContext(), freshHost, entry.fileId);
            if (!dl.ok || dl.bytes.length == 0) {
                host.runOnUiThread(() -> {
                    if (!host.isFinishing() && !host.isDestroyed()) {
                        host.toastLong("下载失败：" + (!dl.error.isEmpty() ? dl.error : "文件不可读"));
                    }
                });
                return;
            }
            saveDesktopFileToLocalCache(dl.name, dl.bytes);
            previewDesktopFileBytesAsync(dl.name, dl.bytes, dl.mime, dl.isImage, dl.isPdf);
        });
    }

    private static Bitmap decodePreviewBitmapSafely(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        try {
            android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            int maxDim = Math.max(opts.outWidth, opts.outHeight);
            int sample = 1;
            while (maxDim / sample > 2048) {
                sample *= 2;
            }
            android.graphics.BitmapFactory.Options decodeOpts = new android.graphics.BitmapFactory.Options();
            decodeOpts.inSampleSize = sample;
            return android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, decodeOpts);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn("DesktopFiles", "decodePreviewBitmap", err);
            return null;
        }
    }

    private void previewDesktopFileBytesAsync(
            final String fileName,
            final byte[] bytes,
            final String mime,
            final boolean isImage,
            final boolean isPdf
    ) {
        Uri sharedUri = null;
        try {
            sharedUri = CameraCaptureProvider.saveAndCreateSharedFileUri(
                    host.getApplicationContext(), fileName, bytes);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn("DesktopFiles", "createSharedFileUri", err);
        }
        final Uri finalUri = sharedUri;
        final String effectiveMime = (mime != null && !mime.trim().isEmpty() && !"application/octet-stream".equals(mime))
                ? mime : CameraCaptureProvider.inferMimeForName(fileName);
        final Bitmap bmp = isImage ? decodePreviewBitmapSafely(bytes) : null;
        host.runOnUiThread(() -> {
            if (host.isFinishing() || host.isDestroyed()) return;
            ThemeManager theme = host.currentTheme();
            if (isImage && bmp != null) {
                ScrollView sv = new ScrollView(host);
                LinearLayout box = new LinearLayout(host);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(host.dp(12), host.dp(12), host.dp(12), host.dp(12));
                ImageView iv = new ImageView(host);
                iv.setImageBitmap(bmp);
                iv.setAdjustViewBounds(true);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                iv.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                box.addView(iv);
                sv.addView(box);
                AlertDialog.Builder b = host.createThemedDialogBuilder()
                        .setTitle(fileName)
                        .setView(sv)
                        .setNegativeButton("关闭", null);
                if (finalUri != null) {
                    b.setPositiveButton("用系统相册/应用打开", (d, w) -> openSharedFileExternally(finalUri, effectiveMime));
                    b.setNeutralButton("分享", (d, w) -> shareSharedFileExternally(finalUri, effectiveMime, fileName));
                }
                host.showThemedDialog(b);
            } else if (isPdf) {
                showInlinePdfPreviewDialog(fileName, bytes, finalUri);
            } else if (fileName.toLowerCase(Locale.ROOT).endsWith(".md")
                    || fileName.toLowerCase(Locale.ROOT).endsWith(".markdown")
                    || fileName.toLowerCase(Locale.ROOT).endsWith(".txt")
                    || fileName.toLowerCase(Locale.ROOT).endsWith(".csv")
                    || fileName.toLowerCase(Locale.ROOT).endsWith(".json")
                    || fileName.toLowerCase(Locale.ROOT).endsWith(".log")) {
                String content = new String(bytes, StandardCharsets.UTF_8);
                ScrollView sv = new ScrollView(host);
                TextView tv = new TextView(host);
                tv.setText(content.length() > 12000 ? content.substring(0, 12000) + "\n…（过长已截断预览）" : content);
                tv.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
                tv.setTextSize(12.5f);
                tv.setPadding(host.dp(16), host.dp(14), host.dp(16), host.dp(14));
                tv.setTextIsSelectable(true);
                sv.addView(tv);
                AlertDialog.Builder b = host.createThemedDialogBuilder()
                        .setTitle(fileName)
                        .setView(sv)
                        .setNegativeButton("关闭", null);
                if (finalUri != null) {
                    b.setPositiveButton("用其他应用打开", (d, w) -> openSharedFileExternally(finalUri, effectiveMime));
                    b.setNeutralButton("分享", (d, w) -> shareSharedFileExternally(finalUri, effectiveMime, fileName));
                }
                host.showThemedDialog(b);
            } else if (finalUri != null) {
                openSharedFileExternally(finalUri, effectiveMime);
            } else {
                host.toast("文件已准备好（" + bytes.length + " 字节）");
            }
        });
    }

    private void showInlinePdfPreviewDialog(final String fileName, final byte[] pdfBytes, final Uri sharedUri) {
        if (pdfBytes == null || pdfBytes.length == 0) {
            if (sharedUri != null) openSharedFileExternally(sharedUri, "application/pdf");
            return;
        }
        host.toast("正在打开 PDF 预览…");
        AppExecutors.runBackground(() -> {
            final List<Bitmap> pages = new ArrayList<>();
            int totalPages = 0;
            File tmpFile = null;
            try {
                tmpFile = new File(host.getCacheDir(), "sm_pdf_preview_" + System.currentTimeMillis() + ".pdf");
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(tmpFile)) {
                    fos.write(pdfBytes);
                }
                int screenW = host.getResources().getDisplayMetrics().widthPixels;
                int targetW = Math.max(720, Math.min(1280, screenW > 0 ? screenW - host.dp(40) : 960));
                try (android.os.ParcelFileDescriptor pfd = android.os.ParcelFileDescriptor.open(
                        tmpFile, android.os.ParcelFileDescriptor.MODE_READ_ONLY);
                     android.graphics.pdf.PdfRenderer renderer = new android.graphics.pdf.PdfRenderer(pfd)) {
                    totalPages = renderer.getPageCount();
                    int limit = Math.min(totalPages, 12);
                    for (int i = 0; i < limit; i++) {
                        android.graphics.pdf.PdfRenderer.Page page = renderer.openPage(i);
                        try {
                            int pw = Math.max(1, page.getWidth());
                            int ph = Math.max(1, page.getHeight());
                            int rw = targetW;
                            int rh = Math.max(1, (int) Math.round((double) ph * rw / pw));
                            Bitmap bmp = Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888);
                            bmp.eraseColor(Color.WHITE);
                            page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            pages.add(bmp);
                        } finally {
                            page.close();
                        }
                    }
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("DesktopFiles", "renderInlinePdf", err);
                for (Bitmap b : pages) {
                    try {
                        b.recycle();
                    } catch (Throwable recycleErr) {
                        ExoRemoteClient.logWarn("DesktopFiles", "recyclePdfBitmap", recycleErr);
                    }
                }
                pages.clear();
            } finally {
                if (tmpFile != null) {
                    try {
                        //noinspection ResultOfMethodCallIgnored
                        tmpFile.delete();
                    } catch (Throwable delErr) {
                        ExoRemoteClient.logWarn("DesktopFiles", "deleteTempPdf", delErr);
                    }
                }
            }
            final int finalTotal = totalPages;
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed()) return;
                if (pages.isEmpty()) {
                    if (sharedUri != null) {
                        openSharedFileExternally(sharedUri, "application/pdf");
                    } else {
                        host.toastLong("PDF 预览失败，请用其他应用打开");
                    }
                    return;
                }
                ThemeManager theme = host.currentTheme();
                int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
                int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
                ScrollView sv = new ScrollView(host);
                LinearLayout box = new LinearLayout(host);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setPadding(host.dp(10), host.dp(10), host.dp(10), host.dp(10));
                for (int i = 0; i < pages.size(); i++) {
                    ImageView iv = new ImageView(host);
                    iv.setImageBitmap(pages.get(i));
                    iv.setAdjustViewBounds(true);
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    GradientDrawable ibg = new GradientDrawable();
                    ibg.setColor(Color.WHITE);
                    ibg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
                    iv.setBackground(ibg);
                    LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    ilp.bottomMargin = host.dp(4);
                    box.addView(iv, ilp);

                    TextView tvPage = new TextView(host);
                    tvPage.setText("第 " + (i + 1) + " / " + finalTotal + " 页");
                    tvPage.setTextColor(textMuted);
                    tvPage.setTextSize(11f);
                    tvPage.setGravity(Gravity.CENTER);
                    tvPage.setPadding(0, 0, 0, host.dp(10));
                    box.addView(tvPage);
                }
                if (finalTotal > pages.size()) {
                    TextView tvMore = new TextView(host);
                    tvMore.setText("已预览前 " + pages.size() + " 页（共 " + finalTotal + " 页），点下方可用其他应用看全文");
                    tvMore.setTextColor(textMuted);
                    tvMore.setTextSize(11.5f);
                    tvMore.setGravity(Gravity.CENTER);
                    tvMore.setPadding(host.dp(6), host.dp(2), host.dp(6), host.dp(8));
                    box.addView(tvMore);
                }
                sv.addView(box);
                AlertDialog.Builder b = host.createThemedDialogBuilder()
                        .setTitle(fileName)
                        .setView(sv)
                        .setNegativeButton("关闭", null);
                if (sharedUri != null) {
                    b.setPositiveButton("用其他应用打开", (d, w) -> openSharedFileExternally(sharedUri, "application/pdf"));
                    b.setNeutralButton("分享", (d, w) -> shareSharedFileExternally(sharedUri, "application/pdf", fileName));
                }
                host.showThemedDialog(b);
            });
        });
    }

    private void openSharedFileExternally(Uri uri, String mime) {
        if (uri == null) return;
        String safeMime = (mime != null && !mime.trim().isEmpty()) ? mime.trim() : "*/*";
        try {
            Intent view = new Intent(Intent.ACTION_VIEW);
            view.setDataAndType(uri, safeMime);
            view.setClipData(android.content.ClipData.newRawUri("", uri));
            view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent chooser = Intent.createChooser(view, "选择应用查看文件");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            host.startActivity(chooser);
        } catch (Throwable t) {
            shareSharedFileExternally(uri, safeMime, "");
        }
    }

    private void shareSharedFileExternally(Uri uri, String mime, String title) {
        if (uri == null) return;
        String safeMime = (mime != null && !mime.trim().isEmpty()) ? mime.trim() : "*/*";
        try {
            Intent share = new Intent(Intent.ACTION_SEND);
            share.setType(safeMime);
            share.putExtra(Intent.EXTRA_STREAM, uri);
            if (title != null && !title.trim().isEmpty()) {
                share.putExtra(Intent.EXTRA_SUBJECT, title.trim());
            }
            share.setClipData(android.content.ClipData.newRawUri(title != null ? title : "", uri));
            share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(share, "分享电脑文件");
            chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            host.startActivity(chooser);
        } catch (Throwable t) {
            host.toastLong("手机暂未找到可处理该文件的应用：" + t.getMessage());
        }
    }

    void showPhotoNeedPcPromptCard() {
        ThemeManager theme = host.currentTheme();
        if (host.layoutMessages == null || theme == null) return;
        LinearLayout card = host.makeCard(theme.surface, theme.border, 16);
        card.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));

        TextView tvMsg = new TextView(host);
        tvMsg.setText("当前还没连上电脑，暂时无法把照片直接传到电脑窗口。你可以先连电脑，或直接拍照发给手机模型识别。");
        tvMsg.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvMsg.setTextSize(13f * theme.fontScale);
        tvMsg.setLineSpacing(host.dp(2), 1.0f);
        tvMsg.setPadding(0, 0, 0, host.dp(10));
        card.addView(tvMsg);

        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        host.addFlexBtnHelper(row, "去连电脑", theme.primaryBtnBg, theme.primaryBtnFg, v -> host.openPairConnectDialog());
        host.addFlexBtnHelper(row, "拍照发给手机模型", theme.bg, theme.textPrimary, v -> host.launchCameraCapture(MainActivity.CAMERA_MODE_CHAT));
        card.addView(row);

        host.layoutMessages.addView(card);
        host.scrollToBottom();
    }
}
