package io.github.shellmind;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 100% 离线精排全屏查看器（基于本地 assets/rich_viewer/ 打包的 KaTeX + mhchem + Mermaid）。
 *
 * <p>支持六类富媒体内容的离线高保真查看、原图全屏双指缩放与边看边提意见闭环：
 * <ul>
 *     <li>数学 / 化学公式（{@link #showFormula}）</li>
 *     <li>Mermaid 流程图 / 时序图 / 状态图 / 架构图（{@link #showMermaid}）</li>
 *     <li>安全隔离 SVG 矢量图（{@link #showSvg}）</li>
 *     <li>电脑推送的交互式 HTML 成品画廊（{@link #showHtmlPreview} / {@link #showHtmlBytesPreview}）</li>
 *     <li>原生全屏双指缩放单图（{@link #showImageBytesPreview}）</li>
 *     <li>含复杂公式、表格、Mermaid 的精排长文（{@link #showRichText}）</li>
 * </ul>
 *
 * <p>纯标准 Android Framework API 实现，无 AndroidX 依赖；严格禁止外网导航与跨文件访问，
 * 通过 {@code ShellMindPreviewBridge} 彻底修复 Android WebView 113+ 拦截顶层 {@code data:image/...} 原图跳转的问题，
 * 并在关闭时完整销毁 WebView 实例与 JS Bridge 以保证零内存泄漏。
 */
public final class RichContentViewerDialog {

    /**
     * 看图/看画廊内联批注回调：用户在查看器底部直接提一句修改意见，无需退出画廊即可发回对应会话。
     */
    public interface OnPreviewFeedbackListener {
        void onPreviewFeedback(String previewTitle, String targetItemName, String feedbackText);
    }

    private static final String ASSET_VIEWER_URL = "file:///android_asset/rich_viewer/viewer.html";
    private static final String ASSET_VIEWER_PREFIX = "file:///android_asset/rich_viewer/";
    private static final String HTML_SANDBOX_BASE_URL = "https://shellmind.local/";
    private static final String HTML_SANDBOX_HOST = "shellmind.local";
    static final String HTML_PREVIEW_VIRTUAL_PATH = "/__preview__/index.html";
    static final String HTML_PREVIEW_VIRTUAL_URL = "https://shellmind.local/__preview__/index.html";
    static final String IMAGE_PREVIEW_VIRTUAL_PATH = "/__preview__/image";
    static final String IMAGE_PREVIEW_VIRTUAL_URL = "https://shellmind.local/__preview__/image";
    static final String JS_BRIDGE_NAME = "ShellMindPreviewBridge";

    private static final String MODE_FORMULA = "formula";
    private static final String MODE_MERMAID = "mermaid";
    private static final String MODE_SVG = "svg";
    private static final String MODE_RICH_MARKDOWN = "rich_markdown";
    private static final String MODE_HTML_PREVIEW = "html_preview";

    private static final int MAX_BRIDGE_IMAGE_BYTES = 24 * 1024 * 1024;
    private static final int MAX_FALLBACK_TEXT_CHARS = 48 * 1024;
    private static final int MAX_CLIPBOARD_CHARS = 180 * 1024;

    private static final WebViewClient NO_OP_CLIENT = new WebViewClient();

    private static volatile OnPreviewFeedbackListener defaultFeedbackListener = null;

    private RichContentViewerDialog() {}

    /** 设置全局默认看图批注回调（例如由主会话或当前激活聊天容器注册），单个查看器也可显式传入局部回调覆盖。 */
    public static void setDefaultFeedbackListener(OnPreviewFeedbackListener listener) {
        defaultFeedbackListener = listener;
    }

    /** 获取当前已注册的全局默认看图批注回调。 */
    public static OnPreviewFeedbackListener getDefaultFeedbackListener() {
        return defaultFeedbackListener;
    }

    /** 构造附带当前预览标题/图片名的规范批注文本，便于会话侧直接发送。 */
    public static String formatFeedbackMessage(String previewTitle, String targetItemName, String feedbackText) {
        String fb = feedbackText != null ? feedbackText.trim() : "";
        if (fb.isEmpty()) return "";
        String title = previewTitle != null ? previewTitle.trim() : "";
        String item = targetItemName != null ? targetItemName.trim() : "";
        StringBuilder sb = new StringBuilder();
        if (!title.isEmpty() && !item.isEmpty() && !title.equals(item)) {
            sb.append("【关于预览「").append(title).append("」- ").append(item).append("】\n");
        } else if (!item.isEmpty()) {
            sb.append("【关于预览「").append(item).append("」】\n");
        } else if (!title.isEmpty()) {
            sb.append("【关于预览「").append(title).append("」】\n");
        }
        sb.append(fb);
        return sb.toString();
    }

    /** 幂等安装全局富媒体可视化预览钩子，将 MarkdownRenderer 的公式/Mermaid/SVG/HTML 卡片直连离线精排查看器。 */
    public static void installGlobalHook() {
        MarkdownRenderer.setRichVisualPreviewHook((ctx, kind, source, theme) -> {
            if (ctx == null || kind == null || source == null) return false;
            switch (kind) {
                case LATEX_DISPLAY:
                    showFormula(ctx, source, theme);
                    return true;
                case MERMAID:
                    showMermaid(ctx, source, theme);
                    return true;
                case SVG:
                    showSvg(ctx, source, theme);
                    return true;
                case HTML:
                    showHtmlPreview(ctx, "交互预览", source, theme);
                    return true;
                default:
                    return false;
            }
        });
    }

    /** 离线 KaTeX + mhchem 真矢量排版展示数学/化学公式。 */
    public static void showFormula(Context ctx, String latex, ThemeManager theme) {
        openOnMainThread(ctx, MODE_FORMULA, "数学与化学公式", latex, null, null, null, theme);
    }

    /** 离线 Mermaid 矢量渲染展示流程图、时序图、状态图与架构图。 */
    public static void showMermaid(Context ctx, String mermaidCode, ThemeManager theme) {
        openOnMainThread(ctx, MODE_MERMAID, "图表预览", mermaidCode, null, null, null, theme);
    }

    /** 安全隔离渲染 SVG 矢量图（自动剥离脚本与事件属性，支持双指缩放与底板切换）。 */
    public static void showSvg(Context ctx, String svgCode, ThemeManager theme) {
        showSvg(ctx, "矢量图预览", svgCode, null, null, theme);
    }

    /** 安全隔离渲染 SVG 矢量图（支持内联批注回调与保存/分享动作）。 */
    public static void showSvg(
            Context ctx,
            String title,
            String svgCode,
            Runnable onSaveOrShare,
            OnPreviewFeedbackListener feedbackListener,
            ThemeManager theme
    ) {
        String safeTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "矢量图预览";
        openOnMainThread(ctx, MODE_SVG, safeTitle, svgCode, null, onSaveOrShare, feedbackListener, theme);
    }

    /** 原样活体展示电脑推送过来的交互式 HTML 成品画廊（内存流托管彻底解除 2 MB URL 上限，支持双指缩放与内置按钮交互，阻断外网）。 */
    public static void showHtmlPreview(Context ctx, String title, String htmlContent, ThemeManager theme) {
        showHtmlPreview(ctx, title, htmlContent, null, null, theme);
    }

    /** 原样活体展示交互式 HTML 成品画廊（支持保存/分享与底部内联批注闭环）。 */
    public static void showHtmlPreview(
            Context ctx,
            String title,
            String htmlContent,
            Runnable onSaveOrShare,
            OnPreviewFeedbackListener feedbackListener,
            ThemeManager theme
    ) {
        String safeTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "交互画廊预览";
        openOnMainThread(ctx, MODE_HTML_PREVIEW, safeTitle, htmlContent, null, onSaveOrShare, feedbackListener, theme);
    }

    /** 直接接收后台线程已下载好的 HTML 原始字节流展示交互画廊，避免主线程解码/拷贝数 MB 内联 Base64 造成卡顿或 ANR。 */
    public static void showHtmlBytesPreview(Context ctx, String title, byte[] rawHtmlBytes, ThemeManager theme) {
        showHtmlBytesPreview(ctx, title, rawHtmlBytes, null, null, theme);
    }

    /** 直接接收后台线程已下载好的 HTML 原始字节流展示交互画廊（支持保存/分享与底部内联批注闭环）。 */
    public static void showHtmlBytesPreview(
            Context ctx,
            String title,
            byte[] rawHtmlBytes,
            Runnable onSaveOrShare,
            OnPreviewFeedbackListener feedbackListener,
            ThemeManager theme
    ) {
        if (ctx == null) return;
        String safeTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "交互画廊预览";
        byte[] prepared = prepareHtmlBytes(rawHtmlBytes, theme);
        openOnMainThread(ctx, MODE_HTML_PREVIEW, safeTitle, "", prepared, onSaveOrShare, feedbackListener, theme);
    }

    /** 以离线全屏双指缩放查看器展示电脑推送的单张高清图片（支持 10x 缩放看清谱图与文档细节）。 */
    public static void showImageBytesPreview(
            Context ctx,
            String title,
            byte[] imageBytes,
            String mimeType,
            Runnable onOpenExternally,
            Runnable onShareExternally,
            ThemeManager theme
    ) {
        showImageBytesPreview(ctx, title, "", imageBytes, mimeType, onOpenExternally, onShareExternally, null, theme);
    }

    /** 以离线全屏双指缩放查看器展示单张高清图片（附带内联批注闭环与默认分享导出）。 */
    public static void showImageBytesPreview(
            Context ctx,
            String title,
            String imageItemName,
            byte[] imageBytes,
            String mimeType,
            Runnable onOpenExternally,
            Runnable onShareExternally,
            OnPreviewFeedbackListener feedbackListener,
            ThemeManager theme
    ) {
        if (ctx == null || imageBytes == null || imageBytes.length == 0) return;
        final String safeTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "高清图片预览";
        final String safeItemName = (imageItemName != null && !imageItemName.trim().isEmpty())
                ? imageItemName.trim() : safeTitle;
        final String safeMime = (mimeType != null && mimeType.trim().toLowerCase(Locale.ROOT).startsWith("image/"))
                ? mimeType.trim() : "image/png";
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper == null) return;
        Runnable task = () -> showImageInternal(
                ctx, safeTitle, safeItemName, imageBytes, safeMime,
                onOpenExternally, onShareExternally, feedbackListener, theme);
        if (Looper.myLooper() == mainLooper) task.run();
        else new Handler(mainLooper).post(task);
    }

    /** 离线精排阅读整段含复杂公式、表格与 Mermaid 的长文。 */
    public static void showRichText(Context ctx, String title, String markdown, ThemeManager theme) {
        showRichText(ctx, title, markdown, null, null, theme);
    }

    /** 离线精排阅读整段含复杂公式、表格与 Mermaid 的长文（支持保存/分享与底部内联批注）。 */
    public static void showRichText(
            Context ctx,
            String title,
            String markdown,
            Runnable onSaveOrShare,
            OnPreviewFeedbackListener feedbackListener,
            ThemeManager theme
    ) {
        String safeTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "离线精排阅读";
        openOnMainThread(ctx, MODE_RICH_MARKDOWN, safeTitle, markdown, null, onSaveOrShare, feedbackListener, theme);
    }

    private static void openOnMainThread(
            final Context ctx,
            final String mode,
            final String title,
            final String source,
            final byte[] prebuiltHtmlBytes,
            final Runnable onSaveOrShare,
            final OnPreviewFeedbackListener feedbackListener,
            final ThemeManager theme
    ) {
        if (ctx == null) return;
        Looper mainLooper = Looper.getMainLooper();
        if (mainLooper == null) return;
        Runnable task = () -> showInternal(
                ctx, mode, title, source, prebuiltHtmlBytes, onSaveOrShare, feedbackListener, theme);
        if (Looper.myLooper() == mainLooper) {
            task.run();
        } else {
            new Handler(mainLooper).post(task);
        }
    }

    private static Activity findHostActivity(Context ctx) {
        Context cur = ctx;
        int guard = 0;
        while (cur instanceof ContextWrapper && guard < 12) {
            if (cur instanceof Activity) {
                return (Activity) cur;
            }
            cur = ((ContextWrapper) cur).getBaseContext();
            guard++;
        }
        return (cur instanceof Activity) ? (Activity) cur : null;
    }

    private static int dp(Context ctx, float value) {
        float density = 1f;
        if (ctx != null && ctx.getResources() != null && ctx.getResources().getDisplayMetrics() != null) {
            density = ctx.getResources().getDisplayMetrics().density;
        }
        return Math.round(value * density);
    }

    private static OnPreviewFeedbackListener resolveFeedbackListener(OnPreviewFeedbackListener explicit) {
        return explicit != null ? explicit : defaultFeedbackListener;
    }

    /**
     * 轻量 WebView JS Bridge：彻底解决 Android Chromium 113+ 拦截顶层 {@code data:image/...} 导航的问题。
     * 仅接受 {@code data:image/...;base64,...} 内联图片数据，绝不放行任何外网 URL 或本地路径。
     */
    private static final class PreviewJsBridge {
        private final Context uiCtx;
        private final String parentTitle;
        private final ThemeManager theme;
        private final OnPreviewFeedbackListener feedbackListener;
        private final boolean[] dismissedFlag;

        PreviewJsBridge(
                Context uiCtx,
                String parentTitle,
                ThemeManager theme,
                OnPreviewFeedbackListener feedbackListener,
                boolean[] dismissedFlag
        ) {
            this.uiCtx = uiCtx;
            this.parentTitle = parentTitle != null ? parentTitle : "高清原图";
            this.theme = theme;
            this.feedbackListener = feedbackListener;
            this.dismissedFlag = dismissedFlag;
        }

        @JavascriptInterface
        public boolean openImage(String dataUrlOrHref, String imageTitle) {
            if (dismissedFlag != null && dismissedFlag[0]) return false;
            if (!isDataImageUrl(dataUrlOrHref)) return false;
            final String cleanItemTitle = sanitizeBridgeTitle(imageTitle, parentTitle);
            // 在后台线程解码 Base64，避免超大原图阻塞 JavaBridge 或主线程
            AppExecutors.runBackground(() -> {
                if (dismissedFlag != null && dismissedFlag[0]) return;
                DecodedDataImage decoded = decodeDataImageSafely(dataUrlOrHref);
                if (decoded == null || decoded.bytes.length == 0) {
                    runOnMain(() -> Toast.makeText(uiCtx, "原图数据无法解析", Toast.LENGTH_SHORT).show());
                    return;
                }
                Runnable autoShare = () -> exportAndShareBytesAsync(
                        uiCtx,
                        suggestFileName(cleanItemTitle, inferExtForMime(decoded.mime)),
                        decoded.mime,
                        decoded.bytes
                );
                showImageBytesPreview(
                        uiCtx,
                        cleanItemTitle,
                        cleanItemTitle,
                        decoded.bytes,
                        decoded.mime,
                        null,
                        autoShare,
                        feedbackListener,
                        theme
                );
            });
            return true;
        }

        @JavascriptInterface
        public boolean openSvg(String svgMarkup, String svgTitle) {
            if (dismissedFlag != null && dismissedFlag[0]) return false;
            if (svgMarkup == null || svgMarkup.trim().isEmpty()) return false;
            String low = svgMarkup.trim().toLowerCase(Locale.ROOT);
            if (!low.contains("<svg")) return false;
            final String cleanTitle = sanitizeBridgeTitle(svgTitle, parentTitle);
            showSvg(uiCtx, cleanTitle, svgMarkup, null, feedbackListener, theme);
            return true;
        }
    }

    private static final class DecodedDataImage {
        final String mime;
        final byte[] bytes;

        DecodedDataImage(String mime, byte[] bytes) {
            this.mime = mime;
            this.bytes = bytes;
        }
    }

    static DecodedDataImage decodeDataImageSafely(String dataUrl) {
        if (!isDataImageUrl(dataUrl)) return null;
        try {
            String trimmed = dataUrl.trim();
            int semi = trimmed.toLowerCase(Locale.ROOT).indexOf(";base64,");
            if (semi <= 5) return null;
            String mime = trimmed.substring(5, semi).trim();
            if (!mime.toLowerCase(Locale.ROOT).startsWith("image/")) return null;
            String b64 = trimmed.substring(semi + 8).trim();
            if (b64.isEmpty() || b64.length() > (MAX_BRIDGE_IMAGE_BYTES / 3L) * 4L + 16L) {
                return null;
            }
            byte[] bytes = ExoE2eeCrypto.decodeBase64(b64);
            if (bytes == null || bytes.length == 0 || bytes.length > MAX_BRIDGE_IMAGE_BYTES) {
                return null;
            }
            return new DecodedDataImage(mime, bytes);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String sanitizeBridgeTitle(String candidate, String fallback) {
        String s = candidate != null ? candidate.replaceAll("[\\r\\n\\t]+", " ").trim() : "";
        if (s.length() > 80) s = s.substring(0, 80).trim();
        if (!s.isEmpty()) return s;
        String fb = fallback != null ? fallback.trim() : "";
        return !fb.isEmpty() ? fb : "高清原图";
    }

    /**
     * 注入到 HTML 画廊页内的轻量幂等脚本：
     * 1. 捕获阶段拦截 {@code a[href^="data:image"]} 与带原图打开语义的链接/按钮，改由原生 {@code ShellMindPreviewBridge.openImage} 拉起双指缩放查看器；
     * 2. 重写 {@code window.open} 对 {@code data:image/} URL 的调用，绕开 Chromium 113+ 顶层 data URL 拦截；
     * 3. 为独立内联原图 {@code img[src^="data:image"]} 绑定便捷点击看大图，绝不破坏画廊已有交互按钮。
     */
    static String buildHtmlGalleryBridgeScript() {
        return "(function(){"
                + "if(window.__smPreviewBridgeBound)return;"
                + "window.__smPreviewBridgeBound=true;"
                + "var bridge=window." + JS_BRIDGE_NAME + ";"
                + "if(!bridge||typeof bridge.openImage!=='function')return;"
                + "function isDataImg(u){return typeof u==='string'&&/^\\s*data:image\\/[a-z0-9.+-]+;base64,/i.test(u);}"
                + "function pickTitle(el){"
                + "  if(!el)return document.title||'';"
                + "  var t=el.getAttribute&&(el.getAttribute('data-title')||el.getAttribute('download')||el.getAttribute('title')||el.getAttribute('alt'));"
                + "  if(t&&t.trim())return t.trim();"
                + "  var p=el.closest?el.closest('figure,.card,.item,.panel,.slide,section,article,div'):null;"
                + "  if(p){var cap=p.querySelector('figcaption,h1,h2,h3,h4,.title,.caption,.label');if(cap&&cap.textContent&&cap.textContent.trim())return cap.textContent.trim().slice(0,80);}"
                + "  return document.title||'';"
                + "}"
                + "function findNearbyImgData(el){"
                + "  if(!el)return null;"
                + "  var cand=el.getAttribute&&(el.getAttribute('href')||el.getAttribute('data-src')||el.getAttribute('data-original')||el.getAttribute('src'));"
                + "  if(isDataImg(cand))return {url:cand,title:pickTitle(el)};"
                + "  var p=el.closest?el.closest('figure,.card,.item,.panel,.slide,section,article,div'):null;"
                + "  if(p){var img=p.querySelector('img[src^=\"data:image\"]');if(img&&isDataImg(img.getAttribute('src')))return {url:img.getAttribute('src'),title:pickTitle(img)||pickTitle(el)};}"
                + "  return null;"
                + "}"
                + "try{var origOpen=window.open;window.open=function(u,n,f){if(isDataImg(u)){bridge.openImage(u,document.title||'');return null;}return origOpen?origOpen.apply(window,arguments):null;};}catch(e){}"
                + "document.addEventListener('click',function(ev){"
                + "  var t=ev.target;if(!t||!t.closest)return;"
                + "  var a=t.closest('a[href]');"
                + "  if(a){"
                + "    var href=a.getAttribute('href')||'';"
                + "    if(isDataImg(href)){ev.preventDefault();ev.stopPropagation();bridge.openImage(href,pickTitle(a));return;}"
                + "    var txt=(a.textContent||'').trim();"
                + "    if(/原图|大图|全屏查看/.test(txt)){"
                + "      var near=findNearbyImgData(a);"
                + "      if(near){ev.preventDefault();ev.stopPropagation();bridge.openImage(near.url,near.title);return;}"
                + "    }"
                + "  }"
                + "  var btn=t.closest('button,[role=\"button\"],[data-open-original],.open-original');"
                + "  if(btn){"
                + "    var btxt=(btn.textContent||btn.getAttribute('title')||'').trim();"
                + "    if(btn.hasAttribute('data-open-original')||btn.classList.contains('open-original')||/单独打开原图|打开原图|查看原图/.test(btxt)){"
                + "      var nearB=findNearbyImgData(btn);"
                + "      if(nearB){ev.preventDefault();ev.stopPropagation();bridge.openImage(nearB.url,nearB.title);return;}"
                + "    }"
                + "  }"
                + "  var img=t.closest('img');"
                + "  if(img&&!t.closest('button,[role=\"button\"]')){"
                + "    var src=img.getAttribute('src')||'';"
                + "    if(isDataImg(src)){"
                + "      var r=img.getBoundingClientRect();"
                + "      if((r.width>=80&&r.height>=60)||img.naturalWidth>=120){"
                + "        ev.preventDefault();ev.stopPropagation();bridge.openImage(src,pickTitle(img));return;"
                + "      }"
                + "    }"
                + "  }"
                + "},true);"
                + "})();";
    }

    private static void showInternal(
            Context ctx,
            String mode,
            String title,
            String rawSource,
            byte[] prebuiltHtmlBytes,
            Runnable onSaveOrShare,
            OnPreviewFeedbackListener explicitFeedbackListener,
            ThemeManager providedTheme
    ) {
        Activity host = findHostActivity(ctx);
        if (host != null && (host.isFinishing() || host.isDestroyed())) {
            return;
        }
        final Context uiCtx = host != null ? host : ctx;
        final ThemeManager theme = providedTheme != null ? providedTheme : ThemeManager.load(uiCtx);
        final String safeSource = rawSource != null ? rawSource : "";
        final String safeTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "预览";
        final boolean isHtmlMode = MODE_HTML_PREVIEW.equals(mode);
        final byte[] htmlPreviewBytes = isHtmlMode
                ? (prebuiltHtmlBytes != null ? prebuiltHtmlBytes : prepareHtmlDocument(safeSource, theme).getBytes(StandardCharsets.UTF_8))
                : null;
        final OnPreviewFeedbackListener feedbackListener = resolveFeedbackListener(explicitFeedbackListener);

        final int bgColor = ThemeManager.parseColorSafe(theme.bg, theme.isDark ? 0xFF141716 : 0xFFF7F7F5);
        final int surfaceColor = ThemeManager.parseColorSafe(theme.surface, theme.isDark ? 0xFF1D211F : 0xFFFFFFFF);
        final int borderColor = ThemeManager.parseColorSafe(theme.border, theme.isDark ? 0xFF2E3532 : 0xFFE5E4DF);
        final int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, theme.isDark ? 0xFFECEEEB : 0xFF1E201E);
        final int textSub = ThemeManager.parseColorSafe(theme.textSecondary, theme.isDark ? 0xFF99A39E : 0xFF646A65);
        final int accentColor = ThemeManager.parseColorSafe(theme.accent, 0xFF1B7A62);
        final int accentSoft = ThemeManager.parseColorSafe(theme.accentSoftHex(), theme.isDark ? 0xFF1C352E : 0xFFE5F3EE);
        final int accentText = ThemeManager.parseColorSafe(theme.accentTextHex(), theme.isDark ? 0xFF7AD4BC : 0xFF165B4A);

        int dialogStyle = theme.isDark
                ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar;
        final Dialog dialog = new Dialog(uiCtx, dialogStyle);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(uiCtx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bgColor);
        root.setFitsSystemWindows(true);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // 预先构造底部极简浮动批注栏控制器（默认折叠不挡画布，点顶栏「提意见」平滑展开）
        final FeedbackBarController feedbackBar = createFeedbackBar(
                uiCtx, safeTitle, safeTitle, theme, feedbackListener);

        // ===== 原生顶栏：返回/关闭 + 标题 + 保存/分享 + 提意见（去除工程味「复制源码」按钮） =====
        LinearLayout topBar = new LinearLayout(uiCtx);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBaselineAligned(false);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(surfaceColor);
        topBar.setPadding(dp(uiCtx, 10), dp(uiCtx, 8), dp(uiCtx, 12), dp(uiCtx, 8));
        topBar.setMinimumHeight(dp(uiCtx, 52));

        ImageView btnClose = new ImageView(uiCtx);
        int closeSize = dp(uiCtx, 36);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(closeSize, closeSize);
        closeLp.setMarginEnd(dp(uiCtx, 6));
        btnClose.setLayoutParams(closeLp);
        btnClose.setScaleType(ImageView.ScaleType.CENTER);
        btnClose.setContentDescription("关闭");
        btnClose.setImageDrawable(MonoIcons.create(uiCtx, MonoIcons.Icon.CLOSE, 18, textPrimary));
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setColor(Color.TRANSPARENT);
        closeBg.setCornerRadius(dp(uiCtx, 18));
        btnClose.setBackground(closeBg);
        btnClose.setOnClickListener(v -> dialog.dismiss());
        topBar.addView(btnClose);

        TextView tvTitle = new TextView(uiCtx);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.setMarginEnd(dp(uiCtx, 8));
        tvTitle.setLayoutParams(titleLp);
        tvTitle.setText(safeTitle);
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(tvTitle);

        Runnable effectiveSaveOrShare = onSaveOrShare != null
                ? onSaveOrShare
                : buildDefaultSaveOrShareAction(uiCtx, mode, safeTitle, safeSource, htmlPreviewBytes);
        if (effectiveSaveOrShare != null) {
            TextView btnShare = buildTopActionPill(uiCtx, "保存/分享", bgColor, textPrimary, borderColor);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.setMarginEnd(dp(uiCtx, 6));
            btnShare.setOnClickListener(v -> effectiveSaveOrShare.run());
            topBar.addView(btnShare, slp);
        }

        TextView btnFeedback = buildTopActionPill(uiCtx, "提意见", accentSoft, accentText, 0);
        btnFeedback.setOnClickListener(v -> feedbackBar.toggle());
        topBar.addView(btnFeedback, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        View divider = new View(uiCtx);
        divider.setBackgroundColor(borderColor);
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(uiCtx, 0.75f))
        ));

        // ===== 主体容器：WebView + 柔和即时加载遮罩与进度条 + 按需懒建纯文本兜底 =====
        FrameLayout contentFrame = new FrameLayout(uiCtx);
        contentFrame.setBackgroundColor(bgColor);
        root.addView(contentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
        ));

        final ProgressBar topProgressBar = new ProgressBar(uiCtx, null, android.R.attr.progressBarStyleHorizontal);
        topProgressBar.setIndeterminate(false);
        topProgressBar.setMax(100);
        topProgressBar.setProgress(16);
        try {
            topProgressBar.setProgressTintList(android.content.res.ColorStateList.valueOf(accentColor));
        } catch (Throwable ignored) {}
        FrameLayout.LayoutParams progLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(uiCtx, 3),
                Gravity.TOP
        );

        final LinearLayout loadingOverlay = buildSoftLoadingOverlay(
                uiCtx,
                isHtmlMode ? "正在排版交互画廊…" : "正在加载离线高清视图…",
                bgColor, textSub, accentColor
        );

        final ScrollView[] fallbackHolder = new ScrollView[1];
        final Runnable showFallbackLazy = () -> {
            if (fallbackHolder[0] == null) {
                String safeExcerpt = buildBoundedSourceExcerpt(safeSource, htmlPreviewBytes, MAX_FALLBACK_TEXT_CHARS);
                ScrollView sv = buildFallbackSourceView(uiCtx, safeExcerpt, bgColor, textPrimary, textSub);
                fallbackHolder[0] = sv;
                contentFrame.addView(sv, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                ));
            }
            fallbackHolder[0].setVisibility(View.VISIBLE);
        };

        final WebView[] webViewHolder = new WebView[1];
        final boolean[] dismissedFlag = {false};
        final boolean[] payloadDelivered = {false};
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        final Runnable hideLoadingOverlay = () -> {
            if (dismissedFlag[0]) return;
            topProgressBar.setVisibility(View.GONE);
            if (loadingOverlay.getVisibility() == View.VISIBLE) {
                loadingOverlay.animate()
                        .alpha(0f)
                        .setDuration(160L)
                        .withEndAction(() -> loadingOverlay.setVisibility(View.GONE))
                        .start();
            }
        };

        WebView webView = null;
        try {
            webView = new WebView(uiCtx);
            webViewHolder[0] = webView;
            webView.setBackgroundColor(bgColor);
            webView.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
            configureWebSettings(webView.getSettings(), isHtmlMode);

            if (isHtmlMode) {
                webView.addJavascriptInterface(
                        new PreviewJsBridge(uiCtx, safeTitle, theme, feedbackListener, dismissedFlag),
                        JS_BRIDGE_NAME
                );
            }

            final String payloadJson = isHtmlMode ? null : buildViewerPayloadJson(mode, safeSource, theme);
            final WebView finalWebView = webView;

            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                    return true;
                }

                @Override
                public void onProgressChanged(WebView view, int newProgress) {
                    if (dismissedFlag[0]) return;
                    int clamped = Math.max(12, Math.min(100, newProgress));
                    topProgressBar.setProgress(clamped);
                    if (clamped >= 90) {
                        hideLoadingOverlay.run();
                    }
                }
            });

            webView.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri uri = request != null ? request.getUrl() : null;
                    String raw = uri != null ? uri.toString() : "";
                    if (isHtmlMode && isDataImageUrl(raw)) {
                        if (openDataImagePreview(uiCtx, safeTitle, raw, feedbackListener, theme)) {
                            return true;
                        }
                    }
                    if (isAllowedInPageNavigation(uri, isHtmlMode)) {
                        return false;
                    }
                    Toast.makeText(uiCtx, "离线查看器已拦截外部跳转", Toast.LENGTH_SHORT).show();
                    return true;
                }

                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    Uri uri = request != null ? request.getUrl() : null;
                    String raw = uri != null ? uri.toString() : "";
                    if (isHtmlMode && htmlPreviewBytes != null && isHtmlPreviewEntryUrl(raw)) {
                        return buildVirtualMemoryResponse("text/html", "UTF-8", htmlPreviewBytes);
                    }
                    if (isHtmlMode && isLocalFaviconUrl(raw)) {
                        return new WebResourceResponse("image/x-icon", null, 204, "No Content", null, new ByteArrayInputStream(new byte[0]));
                    }
                    if (isAllowedSubresource(uri)) {
                        return null;
                    }
                    return new WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            403,
                            "Blocked Offline",
                            null,
                            new ByteArrayInputStream(new byte[0])
                    );
                }

                @Override
                public void onPageCommitVisible(WebView view, String url) {
                    if (dismissedFlag[0]) return;
                    if (isHtmlMode) {
                        injectHtmlGalleryBridge(finalWebView);
                    }
                    hideLoadingOverlay.run();
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    if (dismissedFlag[0]) return;
                    hideLoadingOverlay.run();
                    if (isHtmlMode) {
                        injectHtmlGalleryBridge(finalWebView);
                    } else if (!payloadDelivered[0] && payloadJson != null) {
                        payloadDelivered[0] = true;
                        injectViewerPayload(finalWebView, payloadJson);
                    }
                }

                @Override
                public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    if (dismissedFlag[0]) return;
                    if (request != null && request.isForMainFrame()) {
                        hideLoadingOverlay.run();
                        finalWebView.setVisibility(View.GONE);
                        showFallbackLazy.run();
                    }
                }
            });

            contentFrame.addView(webView, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));
            contentFrame.addView(loadingOverlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));
            contentFrame.addView(topProgressBar, progLp);

            // 超时兜底防止极端大页面卡在遮罩
            mainHandler.postDelayed(hideLoadingOverlay, 6500L);

            if (isHtmlMode) {
                // 使用内存虚拟流加载主文档，彻底绕开 Android Chromium WebView.loadDataWithBaseURL 的 2 MB URL 硬上限
                webView.loadUrl(HTML_PREVIEW_VIRTUAL_URL);
            } else {
                webView.loadUrl(ASSET_VIEWER_URL);
            }
        } catch (Throwable err) {
            hideLoadingOverlay.run();
            showFallbackLazy.run();
        }

        // 底部极简可折叠批注栏
        root.addView(feedbackBar.container, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        dialog.setContentView(root);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(false);

        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            win.setBackgroundDrawable(new ColorDrawable(bgColor));
            win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
            applySystemBarColors(win, surfaceColor, bgColor);
            applySystemBarAppearance(win, !theme.isDark);
        }

        dialog.setOnDismissListener(d -> {
            dismissedFlag[0] = true;
            mainHandler.removeCallbacks(hideLoadingOverlay);
            WebView wv = webViewHolder[0];
            webViewHolder[0] = null;
            destroyWebViewSafely(wv);
        });

        try {
            dialog.show();
        } catch (Throwable ignored) {
            dismissedFlag[0] = true;
            mainHandler.removeCallbacks(hideLoadingOverlay);
            WebView wv = webViewHolder[0];
            webViewHolder[0] = null;
            destroyWebViewSafely(wv);
        }
    }

    private static void injectHtmlGalleryBridge(WebView webView) {
        if (webView == null) return;
        try {
            webView.evaluateJavascript(buildHtmlGalleryBridgeScript(), null);
        } catch (Throwable ignored) {}
    }

    private static TextView buildTopActionPill(
            Context uiCtx,
            String label,
            int fillColor,
            int textColor,
            int strokeColor
    ) {
        TextView tv = new TextView(uiCtx);
        tv.setText(label);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(uiCtx, 11), dp(uiCtx, 6), dp(uiCtx, 11), dp(uiCtx, 6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        if (strokeColor != 0) {
            bg.setStroke(Math.max(1, dp(uiCtx, 1) / 2), strokeColor);
        }
        bg.setCornerRadius(dp(uiCtx, 999));
        tv.setBackground(bg);
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private static LinearLayout buildSoftLoadingOverlay(
            Context uiCtx,
            String message,
            int bgColor,
            int textColor,
            int accentColor
    ) {
        LinearLayout overlay = new LinearLayout(uiCtx);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setGravity(Gravity.CENTER);
        overlay.setBackgroundColor(bgColor);
        overlay.setPadding(dp(uiCtx, 28), dp(uiCtx, 28), dp(uiCtx, 28), dp(uiCtx, 28));

        ProgressBar spinner = new ProgressBar(uiCtx);
        try {
            spinner.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(accentColor));
        } catch (Throwable ignored) {}
        int spinPx = dp(uiCtx, 30);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(spinPx, spinPx);
        spLp.bottomMargin = dp(uiCtx, 10);
        overlay.addView(spinner, spLp);

        TextView tv = new TextView(uiCtx);
        tv.setText(message);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setGravity(Gravity.CENTER);
        overlay.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return overlay;
    }

    private static final class FeedbackBarController {
        final LinearLayout container;
        final EditText input;
        final TextView targetHintView;
        private boolean expanded = false;

        FeedbackBarController(LinearLayout container, EditText input, TextView targetHintView) {
            this.container = container;
            this.input = input;
            this.targetHintView = targetHintView;
        }

        void toggle() {
            setExpanded(!expanded);
        }

        void setExpanded(boolean open) {
            expanded = open;
            container.setVisibility(open ? View.VISIBLE : View.GONE);
            if (open) {
                input.requestFocus();
                showKeyboardQuietly(input);
            } else {
                hideKeyboardQuietly(input);
            }
        }
    }

    private static FeedbackBarController createFeedbackBar(
            Context uiCtx,
            String previewTitle,
            String targetItemName,
            ThemeManager theme,
            OnPreviewFeedbackListener listener
    ) {
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, theme.isDark ? 0xFF1D211F : 0xFFFFFFFF);
        int borderColor = ThemeManager.parseColorSafe(theme.border, theme.isDark ? 0xFF2E3532 : 0xFFE5E4DF);
        int inputBgColor = ThemeManager.parseColorSafe(theme.inputBg, theme.isDark ? 0xFF242A27 : 0xFFF2F3F0);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, theme.isDark ? 0xFFECEEEB : 0xFF1E201E);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, theme.isDark ? 0xFF838D88 : 0xFF7A807B);
        int primaryBtnBg = ThemeManager.parseColorSafe(theme.primaryBtnBg, 0xFF1B7A62);
        int primaryBtnFg = ThemeManager.parseColorSafe(theme.primaryBtnFg, Color.WHITE);

        LinearLayout wrap = new LinearLayout(uiCtx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackgroundColor(surfaceColor);
        wrap.setVisibility(View.GONE);

        View topDiv = new View(uiCtx);
        topDiv.setBackgroundColor(borderColor);
        wrap.addView(topDiv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(uiCtx, 0.75f))));

        LinearLayout headerRow = new LinearLayout(uiCtx);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setBaselineAligned(false);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(dp(uiCtx, 12), dp(uiCtx, 7), dp(uiCtx, 12), dp(uiCtx, 2));

        TextView tvTarget = new TextView(uiCtx);
        String labelRef = (targetItemName != null && !targetItemName.trim().isEmpty())
                ? targetItemName.trim() : (previewTitle != null ? previewTitle.trim() : "当前预览");
        tvTarget.setText("批注对象：" + labelRef);
        tvTarget.setTextColor(textMuted);
        tvTarget.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvTarget.setSingleLine(true);
        tvTarget.setEllipsize(TextUtils.TruncateAt.END);
        headerRow.addView(tvTarget, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvCollapse = new TextView(uiCtx);
        tvCollapse.setText("收起");
        tvCollapse.setTextColor(textMuted);
        tvCollapse.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tvCollapse.setPadding(dp(uiCtx, 8), dp(uiCtx, 2), dp(uiCtx, 2), dp(uiCtx, 2));
        headerRow.addView(tvCollapse, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(headerRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout inputRow = new LinearLayout(uiCtx);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setBaselineAligned(false);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(dp(uiCtx, 12), dp(uiCtx, 4), dp(uiCtx, 12), dp(uiCtx, 10));

        EditText et = new EditText(uiCtx);
        et.setHint("对当前图提一句修改意见，直接发回会话…");
        et.setHintTextColor(textMuted);
        et.setTextColor(textPrimary);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        et.setMaxLines(3);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setImeOptions(EditorInfo.IME_ACTION_SEND);
        et.setPadding(dp(uiCtx, 12), dp(uiCtx, 8), dp(uiCtx, 12), dp(uiCtx, 8));
        GradientDrawable etBg = new GradientDrawable();
        etBg.setColor(inputBgColor);
        etBg.setStroke(Math.max(1, dp(uiCtx, 1) / 2), borderColor);
        etBg.setCornerRadius(dp(uiCtx, 18));
        et.setBackground(etBg);
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        etLp.setMarginEnd(dp(uiCtx, 8));
        inputRow.addView(et, etLp);

        TextView btnSend = new TextView(uiCtx);
        btnSend.setText("发送");
        btnSend.setTextColor(primaryBtnFg);
        btnSend.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        btnSend.setTypeface(null, Typeface.BOLD);
        btnSend.setGravity(Gravity.CENTER);
        btnSend.setSingleLine(true);
        btnSend.setPadding(dp(uiCtx, 14), dp(uiCtx, 9), dp(uiCtx, 14), dp(uiCtx, 9));
        GradientDrawable sendBg = new GradientDrawable();
        sendBg.setColor(primaryBtnBg);
        sendBg.setCornerRadius(dp(uiCtx, 18));
        btnSend.setBackground(sendBg);
        btnSend.setClickable(true);
        btnSend.setFocusable(true);
        inputRow.addView(btnSend, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(inputRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final FeedbackBarController controller = new FeedbackBarController(wrap, et, tvTarget);
        tvCollapse.setOnClickListener(v -> controller.setExpanded(false));

        Runnable doSend = () -> {
            String raw = et.getText() != null ? et.getText().toString().trim() : "";
            if (raw.isEmpty()) {
                Toast.makeText(uiCtx, "请先输入你想提的意见", Toast.LENGTH_SHORT).show();
                return;
            }
            et.setText("");
            controller.setExpanded(false);
            if (listener != null) {
                try {
                    listener.onPreviewFeedback(previewTitle, targetItemName, raw);
                    Toast.makeText(uiCtx, "意见已直接发回对应会话", Toast.LENGTH_SHORT).show();
                } catch (Throwable err) {
                    Toast.makeText(uiCtx, "发送意见失败，请重试", Toast.LENGTH_SHORT).show();
                }
            } else {
                String formatted = formatFeedbackMessage(previewTitle, targetItemName, raw);
                try {
                    ClipboardManager cm = (ClipboardManager) uiCtx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("ShellMind Feedback", formatted));
                    }
                    Toast.makeText(uiCtx, "已复制批注，切回聊天输入框即可粘贴发送", Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                    Toast.makeText(uiCtx, "当前入口未绑定会话", Toast.LENGTH_SHORT).show();
                }
            }
        };

        btnSend.setOnClickListener(v -> doSend.run());
        et.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                doSend.run();
                return true;
            }
            return false;
        });

        return controller;
    }

    private static void showKeyboardQuietly(View target) {
        if (target == null) return;
        target.post(() -> {
            try {
                InputMethodManager imm = (InputMethodManager) target.getContext()
                        .getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(target, InputMethodManager.SHOW_IMPLICIT);
                }
            } catch (Throwable ignored) {}
        });
    }

    private static void hideKeyboardQuietly(View target) {
        if (target == null) return;
        try {
            InputMethodManager imm = (InputMethodManager) target.getContext()
                    .getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && target.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(target.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {}
    }

    private static Runnable buildDefaultSaveOrShareAction(
            Context uiCtx,
            String mode,
            String title,
            String source,
            byte[] htmlPreviewBytes
    ) {
        if (MODE_HTML_PREVIEW.equals(mode)) {
            byte[] bytes = htmlPreviewBytes != null
                    ? htmlPreviewBytes
                    : (source != null ? source.getBytes(StandardCharsets.UTF_8) : new byte[0]);
            if (bytes.length == 0) return null;
            return () -> exportAndShareBytesAsync(uiCtx, suggestFileName(title, ".html"), "text/html", bytes);
        }
        if (MODE_SVG.equals(mode) && source != null && !source.trim().isEmpty()) {
            byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
            return () -> exportAndShareBytesAsync(uiCtx, suggestFileName(title, ".svg"), "image/svg+xml", bytes);
        }
        if (source != null && !source.trim().isEmpty()) {
            String ext = MODE_RICH_MARKDOWN.equals(mode) ? ".md" : ".txt";
            byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
            return () -> exportAndShareBytesAsync(uiCtx, suggestFileName(title, ext), "text/plain", bytes);
        }
        return null;
    }

    private static void exportAndShareBytesAsync(Context uiCtx, String fileName, String mime, byte[] bytes) {
        if (uiCtx == null || bytes == null || bytes.length == 0) return;
        Context app = uiCtx.getApplicationContext();
        AppExecutors.runIo(() -> {
            Uri uri = null;
            try {
                uri = CameraCaptureProvider.saveAndCreateSharedFileUri(app, fileName, bytes);
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("RichViewer", "exportShareUri", err);
            }
            final Uri finalUri = uri;
            runOnMain(() -> {
                if (finalUri == null) {
                    Toast.makeText(uiCtx, "暂时无法导出该文件", Toast.LENGTH_SHORT).show();
                    return;
                }
                try {
                    Intent share = new Intent(Intent.ACTION_SEND);
                    share.setType(mime != null && !mime.isEmpty() ? mime : "*/*");
                    share.putExtra(Intent.EXTRA_STREAM, finalUri);
                    share.putExtra(Intent.EXTRA_SUBJECT, fileName);
                    share.setClipData(ClipData.newRawUri(fileName, finalUri));
                    share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    Intent chooser = Intent.createChooser(share, "保存或分享预览文件");
                    chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    uiCtx.startActivity(chooser);
                } catch (Throwable err) {
                    Toast.makeText(uiCtx, "未找到可用的分享或保存应用", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private static String suggestFileName(String rawTitle, String defaultExt) {
        String clean = rawTitle != null ? rawTitle.replaceAll("[\\\\/:*?\"<>|\\s]+", "_").trim() : "";
        if (clean.length() > 48) clean = clean.substring(0, 48);
        if (clean.isEmpty()) clean = "shellmind_preview";
        String ext = (defaultExt != null && defaultExt.startsWith(".")) ? defaultExt : ".bin";
        if (!clean.toLowerCase(Locale.ROOT).endsWith(ext.toLowerCase(Locale.ROOT))) {
            clean = clean + ext;
        }
        return clean;
    }

    private static String inferExtForMime(String mime) {
        String m = mime != null ? mime.toLowerCase(Locale.ROOT) : "";
        if (m.contains("jpeg") || m.contains("jpg")) return ".jpg";
        if (m.contains("webp")) return ".webp";
        if (m.contains("gif")) return ".gif";
        if (m.contains("svg")) return ".svg";
        return ".png";
    }

    private static void runOnMain(Runnable task) {
        if (task == null) return;
        Looper main = Looper.getMainLooper();
        if (main == null) return;
        if (Looper.myLooper() == main) task.run();
        else new Handler(main).post(task);
    }

    @SuppressWarnings("deprecation")
    private static void configureWebSettings(WebSettings settings, boolean isHtmlMode) {
        settings.setJavaScriptEnabled(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(isHtmlMode);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setGeolocationEnabled(false);
        settings.setSaveFormData(false);
        settings.setDomStorageEnabled(isHtmlMode);
        settings.setDatabaseEnabled(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setDefaultTextEncodingName("UTF-8");
    }

    @SuppressWarnings("deprecation")
    private static void applySystemBarColors(Window win, int statusBarColor, int navigationBarColor) {
        if (win == null) return;
        win.setStatusBarColor(statusBarColor);
        win.setNavigationBarColor(navigationBarColor);
    }

    @SuppressWarnings("deprecation")
    private static void applySystemBarAppearance(Window win, boolean lightBars) {
        if (win == null) return;
        View decor = win.getDecorView();
        if (decor == null) return;
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctrl = win.getInsetsController();
            if (ctrl != null) {
                int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(lightBars ? flags : 0, flags);
            }
        } else {
            int vis = decor.getSystemUiVisibility();
            if (lightBars) {
                vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) {
                    vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            } else {
                vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= 26) {
                    vis &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            decor.setSystemUiVisibility(vis);
        }
    }

    static boolean isHtmlPreviewEntryUrl(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        String clean = stripQueryAndFragment(raw);
        return HTML_PREVIEW_VIRTUAL_URL.equalsIgnoreCase(clean);
    }

    static boolean isImagePreviewEntryUrl(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        String clean = stripQueryAndFragment(raw);
        return IMAGE_PREVIEW_VIRTUAL_URL.equalsIgnoreCase(clean);
    }

    static boolean isLocalFaviconUrl(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        String clean = stripQueryAndFragment(raw);
        return "https://shellmind.local/favicon.ico".equalsIgnoreCase(clean);
    }

    static boolean isDataImageUrl(String raw) {
        if (raw == null) return false;
        String low = raw.trim().toLowerCase(Locale.ROOT);
        return low.startsWith("data:image/") && low.contains(";base64,");
    }

    private static String stripQueryAndFragment(String raw) {
        int end = raw.length();
        int q = raw.indexOf('?');
        if (q >= 0 && q < end) end = q;
        int h = raw.indexOf('#');
        if (h >= 0 && h < end) end = h;
        return raw.substring(0, end);
    }

    private static WebResourceResponse buildVirtualMemoryResponse(String mime, String encoding, byte[] bytes) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("X-Content-Type-Options", "nosniff");
        return new WebResourceResponse(
                mime,
                encoding,
                200,
                "OK",
                headers,
                new ByteArrayInputStream(bytes != null ? bytes : new byte[0])
        );
    }

    private static boolean openDataImagePreview(
            Context uiCtx,
            String title,
            String dataUrl,
            OnPreviewFeedbackListener feedbackListener,
            ThemeManager theme
    ) {
        DecodedDataImage decoded = decodeDataImageSafely(dataUrl);
        if (decoded == null || decoded.bytes.length == 0) return false;
        String safeTitle = (title != null && !title.isEmpty()) ? title : "高清原图";
        Runnable autoShare = () -> exportAndShareBytesAsync(
                uiCtx,
                suggestFileName(safeTitle, inferExtForMime(decoded.mime)),
                decoded.mime,
                decoded.bytes
        );
        showImageBytesPreview(
                uiCtx, safeTitle, safeTitle, decoded.bytes, decoded.mime,
                null, autoShare, feedbackListener, theme);
        return true;
    }

    private static void showImageInternal(
            Context ctx,
            String title,
            String imageItemName,
            byte[] imageBytes,
            String mimeType,
            Runnable onOpenExternally,
            Runnable onShareExternally,
            OnPreviewFeedbackListener explicitFeedbackListener,
            ThemeManager providedTheme
    ) {
        Activity host = findHostActivity(ctx);
        if (host != null && (host.isFinishing() || host.isDestroyed())) return;
        final Context uiCtx = host != null ? host : ctx;
        final ThemeManager theme = providedTheme != null ? providedTheme : ThemeManager.load(uiCtx);
        final OnPreviewFeedbackListener feedbackListener = resolveFeedbackListener(explicitFeedbackListener);
        final String safeTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "高清图片";
        final String safeItem = (imageItemName != null && !imageItemName.trim().isEmpty())
                ? imageItemName.trim() : safeTitle;

        final int bgColor = ThemeManager.parseColorSafe(theme.bg, theme.isDark ? 0xFF141716 : 0xFFF7F7F5);
        final int surfaceColor = ThemeManager.parseColorSafe(theme.surface, theme.isDark ? 0xFF1D211F : 0xFFFFFFFF);
        final int borderColor = ThemeManager.parseColorSafe(theme.border, theme.isDark ? 0xFF2E3532 : 0xFFE5E4DF);
        final int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, theme.isDark ? 0xFFECEEEB : 0xFF1E201E);
        final int textSub = ThemeManager.parseColorSafe(theme.textSecondary, theme.isDark ? 0xFF99A39E : 0xFF646A65);
        final int accentColor = ThemeManager.parseColorSafe(theme.accent, 0xFF1B7A62);
        final int accentSoft = ThemeManager.parseColorSafe(theme.accentSoftHex(), theme.isDark ? 0xFF1C352E : 0xFFE5F3EE);
        final int accentText = ThemeManager.parseColorSafe(theme.accentTextHex(), theme.isDark ? 0xFF7AD4BC : 0xFF165B4A);

        int dialogStyle = theme.isDark
                ? android.R.style.Theme_Material_NoActionBar
                : android.R.style.Theme_Material_Light_NoActionBar;
        final Dialog dialog = new Dialog(uiCtx, dialogStyle);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(uiCtx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(bgColor);
        root.setFitsSystemWindows(true);

        final FeedbackBarController feedbackBar = createFeedbackBar(
                uiCtx, safeTitle, safeItem, theme, feedbackListener);

        LinearLayout topBar = new LinearLayout(uiCtx);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBaselineAligned(false);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(surfaceColor);
        topBar.setPadding(dp(uiCtx, 10), dp(uiCtx, 8), dp(uiCtx, 12), dp(uiCtx, 8));
        topBar.setMinimumHeight(dp(uiCtx, 52));

        ImageView btnClose = new ImageView(uiCtx);
        int closePx = dp(uiCtx, 36);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(closePx, closePx);
        closeLp.setMarginEnd(dp(uiCtx, 6));
        btnClose.setLayoutParams(closeLp);
        btnClose.setScaleType(ImageView.ScaleType.CENTER);
        btnClose.setContentDescription("关闭");
        btnClose.setImageDrawable(MonoIcons.create(uiCtx, MonoIcons.Icon.CLOSE, 18, textPrimary));
        btnClose.setOnClickListener(v -> dialog.dismiss());
        topBar.addView(btnClose);

        TextView tvTitle = new TextView(uiCtx);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleLp.setMarginEnd(dp(uiCtx, 8));
        tvTitle.setLayoutParams(titleLp);
        tvTitle.setText(safeTitle);
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(tvTitle);

        Runnable effectiveShare = onShareExternally != null
                ? onShareExternally
                : (onOpenExternally != null
                        ? onOpenExternally
                        : () -> exportAndShareBytesAsync(
                                uiCtx,
                                suggestFileName(safeItem, inferExtForMime(mimeType)),
                                mimeType,
                                imageBytes));
        TextView btnShare = buildTopActionPill(uiCtx, "保存/分享", bgColor, textPrimary, borderColor);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMarginEnd(dp(uiCtx, 6));
        btnShare.setOnClickListener(v -> effectiveShare.run());
        topBar.addView(btnShare, slp);

        TextView btnFeedback = buildTopActionPill(uiCtx, "提意见", accentSoft, accentText, 0);
        btnFeedback.setOnClickListener(v -> feedbackBar.toggle());
        topBar.addView(btnFeedback, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View divider = new View(uiCtx);
        divider.setBackgroundColor(borderColor);
        root.addView(divider, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(uiCtx, 0.75f))));

        FrameLayout contentFrame = new FrameLayout(uiCtx);
        contentFrame.setBackgroundColor(bgColor);
        root.addView(contentFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final LinearLayout loadingOverlay = buildSoftLoadingOverlay(
                uiCtx, "正在准备高清原图…", bgColor, textSub, accentColor);
        final boolean[] dismissedFlag = {false};
        final Handler mainHandler = new Handler(Looper.getMainLooper());
        final Runnable hideLoading = () -> {
            if (dismissedFlag[0]) return;
            if (loadingOverlay.getVisibility() == View.VISIBLE) {
                loadingOverlay.animate()
                        .alpha(0f)
                        .setDuration(140L)
                        .withEndAction(() -> loadingOverlay.setVisibility(View.GONE))
                        .start();
            }
        };

        String bgHex = theme.bg != null ? theme.bg : (theme.isDark ? "#141716" : "#F7F7F5");
        String wrapperHtml = "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,minimum-scale=0.5,maximum-scale=10.0,user-scalable=yes\">"
                + "<style>html,body{margin:0;padding:0;width:100%;min-height:100%;background:" + bgHex
                + ";display:flex;align-items:center;justify-content:center;}"
                + "img{display:block;max-width:100%;height:auto;background:#ffffff;}</style>"
                + "</head><body><img src=\"" + IMAGE_PREVIEW_VIRTUAL_URL + "\" alt=\"preview\"></body></html>";
        final byte[] htmlBytes = wrapperHtml.getBytes(StandardCharsets.UTF_8);

        final WebView[] wvHolder = new WebView[1];
        try {
            WebView wv = new WebView(uiCtx);
            wvHolder[0] = wv;
            wv.setBackgroundColor(bgColor);
            configureWebSettings(wv.getSettings(), true);
            wv.getSettings().setJavaScriptEnabled(false);
            wv.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    return true;
                }

                @Override
                public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                    String raw = (request != null && request.getUrl() != null) ? request.getUrl().toString() : "";
                    if (isHtmlPreviewEntryUrl(raw)) {
                        return buildVirtualMemoryResponse("text/html", "UTF-8", htmlBytes);
                    }
                    if (isImagePreviewEntryUrl(raw)) {
                        return buildVirtualMemoryResponse(mimeType, null, imageBytes);
                    }
                    if (isLocalFaviconUrl(raw)) {
                        return new WebResourceResponse("image/x-icon", null, 204, "No Content", null, new ByteArrayInputStream(new byte[0]));
                    }
                    return new WebResourceResponse("text/plain", "utf-8", 403, "Blocked Offline", null, new ByteArrayInputStream(new byte[0]));
                }

                @Override
                public void onPageCommitVisible(WebView view, String url) {
                    hideLoading.run();
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    hideLoading.run();
                }
            });
            contentFrame.addView(wv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            contentFrame.addView(loadingOverlay, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            mainHandler.postDelayed(hideLoading, 4000L);
            wv.loadUrl(HTML_PREVIEW_VIRTUAL_URL);
        } catch (Throwable err) {
            hideLoading.run();
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.length);
            ScrollView sv = new ScrollView(uiCtx);
            ImageView iv = new ImageView(uiCtx);
            if (bmp != null) iv.setImageBitmap(bmp);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            sv.addView(iv, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            contentFrame.addView(sv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        root.addView(feedbackBar.container, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(root);
        dialog.setCancelable(true);
        dialog.setCanceledOnTouchOutside(false);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            win.setBackgroundDrawable(new ColorDrawable(bgColor));
            win.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
            applySystemBarColors(win, surfaceColor, bgColor);
            applySystemBarAppearance(win, !theme.isDark);
        }
        dialog.setOnDismissListener(d -> {
            dismissedFlag[0] = true;
            mainHandler.removeCallbacks(hideLoading);
            WebView wv = wvHolder[0];
            wvHolder[0] = null;
            destroyWebViewSafely(wv);
        });
        try {
            dialog.show();
        } catch (Throwable ignored) {
            dismissedFlag[0] = true;
            mainHandler.removeCallbacks(hideLoading);
            WebView wv = wvHolder[0];
            wvHolder[0] = null;
            destroyWebViewSafely(wv);
        }
    }

    private static boolean isAllowedInPageNavigation(Uri uri, boolean isHtmlMode) {
        if (uri == null) return false;
        String raw = uri.toString();
        if (raw.startsWith("#")) return true;
        if (!isHtmlMode) {
            return raw.startsWith(ASSET_VIEWER_URL);
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.ROOT) : "";
        String path = uri.getPath();
        boolean isAllowedPath = (path == null || path.isEmpty() || "/".equals(path) || HTML_PREVIEW_VIRTUAL_PATH.equals(path));
        return "https".equals(scheme)
                && HTML_SANDBOX_HOST.equals(host)
                && isAllowedPath
                && uri.getFragment() != null;
    }

    private static boolean isAllowedSubresource(Uri uri) {
        if (uri == null) return false;
        String raw = uri.toString();
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if ("data".equals(scheme) || "blob".equals(scheme) || "about".equals(scheme)) {
            return true;
        }
        if ("file".equals(scheme)) {
            return raw.startsWith(ASSET_VIEWER_PREFIX);
        }
        return false;
    }

    private static String buildViewerPayloadJson(String mode, String source, ThemeManager theme) {
        JSONObject root = new JSONObject();
        try {
            root.put("mode", mode);
            root.put("source", source != null ? source : "");
            root.put("dark", theme != null && theme.isDark);
            if (theme != null) {
                JSONObject themeObj = new JSONObject();
                themeObj.put("isDark", theme.isDark);
                themeObj.put("bg", theme.bg);
                themeObj.put("surface", theme.surface);
                themeObj.put("card", theme.card);
                themeObj.put("inputBg", theme.inputBg);
                themeObj.put("textPrimary", theme.textPrimary);
                themeObj.put("textSecondary", theme.textSecondary);
                themeObj.put("textMuted", theme.textMuted);
                themeObj.put("border", theme.border);
                themeObj.put("borderStrong", theme.borderStrong);
                themeObj.put("accent", theme.accent);
                themeObj.put("accentSoft", theme.accentSoftHex());
                themeObj.put("accentText", theme.accentTextHex());
                themeObj.put("fontScale", Math.round(theme.fontScale * 100.0) / 100.0);
                root.put("theme", themeObj);
            }
        } catch (Throwable ignored) {}
        return root.toString();
    }

    private static void injectViewerPayload(WebView webView, String payloadJson) {
        if (webView == null || payloadJson == null) return;
        String quoted = JSONObject.quote(payloadJson)
                .replace("\u2028", "\\u2028")
                .replace("\u2029", "\\u2029");
        String js = "(function(){var p=" + quoted + ";"
                + "if(typeof window.__renderPayload==='function'){window.__renderPayload(p);}"
                + "else{window.__pendingPayload=p;}})();";
        try {
            webView.evaluateJavascript(js, null);
        } catch (Throwable ignored) {}
    }

    private static boolean hasFullHtmlDocumentHeader(String headSample) {
        if (headSample == null || headSample.isEmpty()) return false;
        String lower = headSample.toLowerCase(Locale.ROOT);
        return lower.contains("<html") || lower.contains("<!doctype");
    }

    static byte[] prepareHtmlBytes(byte[] rawBytes, ThemeManager theme) {
        if (rawBytes == null || rawBytes.length == 0) {
            return prepareHtmlDocument("", theme).getBytes(StandardCharsets.UTF_8);
        }
        int headLen = Math.min(rawBytes.length, 512);
        String head = new String(rawBytes, 0, headLen, StandardCharsets.UTF_8);
        if (hasFullHtmlDocumentHeader(head)) {
            return rawBytes;
        }
        String bg = theme != null ? theme.bg : "#F7F7F5";
        String fg = theme != null ? theme.textPrimary : "#1E201E";
        byte[] prefix = ("<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,maximum-scale=6.0,user-scalable=yes\">"
                + "<style>html,body{margin:0;padding:12px;background:" + bg
                + ";color:" + fg + ";font-family:-apple-system,BlinkMacSystemFont,'Noto Sans SC',Roboto,sans-serif;}</style>"
                + "</head><body>").getBytes(StandardCharsets.UTF_8);
        byte[] suffix = "</body></html>".getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[prefix.length + rawBytes.length + suffix.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        System.arraycopy(rawBytes, 0, out, prefix.length, rawBytes.length);
        System.arraycopy(suffix, 0, out, prefix.length + rawBytes.length, suffix.length);
        return out;
    }

    private static String prepareHtmlDocument(String rawHtml, ThemeManager theme) {
        if (rawHtml == null || rawHtml.isEmpty()) {
            String bg = theme != null ? theme.bg : "#F7F7F5";
            String fg = theme != null ? theme.textMuted : "#8D938E";
            return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                    + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0\">"
                    + "<style>body{margin:0;padding:40px 18px;text-align:center;background:" + bg
                    + ";color:" + fg + ";font-family:sans-serif;font-size:14px;}</style>"
                    + "</head><body>暂无 HTML 预览内容</body></html>";
        }
        int headEnd = Math.min(rawHtml.length(), 512);
        String head = rawHtml.substring(0, headEnd);
        if (head.trim().isEmpty() && rawHtml.trim().isEmpty()) {
            return prepareHtmlDocument("", theme);
        }
        if (hasFullHtmlDocumentHeader(head)) {
            return rawHtml;
        }
        String bg = theme != null ? theme.bg : "#F7F7F5";
        String fg = theme != null ? theme.textPrimary : "#1E201E";
        return "<!DOCTYPE html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,maximum-scale=6.0,user-scalable=yes\">"
                + "<style>html,body{margin:0;padding:12px;background:" + bg
                + ";color:" + fg + ";font-family:-apple-system,BlinkMacSystemFont,'Noto Sans SC',Roboto,sans-serif;}</style>"
                + "</head><body>" + rawHtml + "</body></html>";
    }

    /** 折叠超长内联 data:image/... Base64 并按上限裁剪，防止 TextView ANR 或 Clipboard Binder 超限。 */
    static String buildBoundedSourceExcerpt(String rawText, byte[] rawBytes, int maxChars) {
        int cap = Math.max(2048, maxChars);
        String src = (rawText != null && !rawText.isEmpty())
                ? rawText
                : (rawBytes != null && rawBytes.length > 0
                        ? new String(rawBytes, 0, Math.min(rawBytes.length, cap * 4), StandardCharsets.UTF_8)
                        : "");
        if (src.isEmpty()) return "";
        StringBuilder out = new StringBuilder(Math.min(src.length(), cap + 128));
        int i = 0;
        int n = src.length();
        boolean truncated = false;
        while (i < n && out.length() < cap) {
            if (i + 11 < n && src.regionMatches(true, i, "data:image/", 0, 11)) {
                int semi = src.indexOf(";base64,", i + 11);
                if (semi > i && semi - i < 48) {
                    int b64Start = semi + 8;
                    int b64End = b64Start;
                    while (b64End < n) {
                        char ch = src.charAt(b64End);
                        if (ch == '"' || ch == '\'' || ch == ')' || ch == ' ' || ch == '\n' || ch == '\r' || ch == '<' || ch == '>') {
                            break;
                        }
                        b64End++;
                    }
                    if (b64End - b64Start > 256) {
                        out.append(src, i, b64Start).append("[已省略内联图片数据]");
                        i = b64End;
                        continue;
                    }
                }
            }
            out.append(src.charAt(i));
            i++;
        }
        if (i < n || (rawBytes != null && rawBytes.length > cap * 4)) {
            truncated = true;
        }
        if (truncated) {
            out.append("\n\n……（内容较长，此处仅保留前段文本摘要）");
        }
        return out.toString();
    }

    private static ScrollView buildFallbackSourceView(
            Context ctx,
            String source,
            int bgColor,
            int textPrimary,
            int textSub
    ) {
        ScrollView sv = new ScrollView(ctx);
        sv.setBackgroundColor(bgColor);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 24));

        TextView tip = new TextView(ctx);
        tip.setText("离线精排视图未能初始化，以下为文本摘要：");
        tip.setTextColor(textSub);
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tip.setPadding(0, 0, 0, dp(ctx, 10));
        box.addView(tip);

        TextView code = new TextView(ctx);
        code.setText(source != null ? source : "");
        code.setTextColor(textPrimary);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextIsSelectable(true);
        code.setLineSpacing(dp(ctx, 2), 1.0f);
        box.addView(code);

        sv.addView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        return sv;
    }

    private static void destroyWebViewSafely(WebView webView) {
        if (webView == null) return;
        try {
            webView.removeJavascriptInterface(JS_BRIDGE_NAME);
        } catch (Throwable ignored) {}
        try {
            webView.stopLoading();
        } catch (Throwable ignored) {}
        try {
            webView.setWebChromeClient(null);
            webView.setWebViewClient(NO_OP_CLIENT);
        } catch (Throwable ignored) {}
        try {
            webView.clearHistory();
            webView.clearCache(false);
            webView.loadUrl("about:blank");
            webView.onPause();
            webView.removeAllViews();
        } catch (Throwable ignored) {}
        try {
            ViewParent parent = webView.getParent();
            if (parent instanceof ViewGroup) {
                ((ViewGroup) parent).removeView(webView);
            }
        } catch (Throwable ignored) {}
        try {
            webView.destroy();
        } catch (Throwable ignored) {}
    }
}
