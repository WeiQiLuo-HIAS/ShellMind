package io.github.shellmind;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.List;

/**
 * 增强型系统分享承接（多图 / PDF / 短链）与视觉问答结果（圈屏 / 实时相机）控制器：
 * 从 {@link MainActivity} 拆出，专注管理跨应用分享流卡片和视觉结果回传闭环。
 */
final class EnhancedShareAndVisualController {

    private final MainActivity host;

    EnhancedShareAndVisualController(MainActivity host) {
        this.host = host;
    }

    void handleEnhancedShareIntent(Intent intent) {
        if (intent == null || !ShareIntakeHelper.isSupportedShareIntent(intent)) return;
        ShareIntakeHelper.parseIntentAsync(host, intent, true, payload -> {
            if (host.isFinishing() || host.isDestroyed()) return;
            if (payload == null || payload.isEmpty()) {
                host.handleShareSendIntent(intent);
                return;
            }
            renderEnhancedShareIntakeCard(payload);
        });
    }

    void renderEnhancedShareIntakeCard(final ShareIntakeHelper.SharePayload payload) {
        ThemeManager theme = host.currentTheme();
        if (host.shareIntakeContainer == null || theme == null || payload == null || payload.isEmpty()) return;
        final ConnectionStateEngine.Snapshot snap = host.captureCurrentConnectionSnapshot();
        host.activeShareCardTitle = payload.previewTitle;
        host.activeShareCardPreview = payload.previewSummary;
        host.activeShareCardFullText = payload.rawText;
        host.activeShareCardImageB64 = payload.primaryImageBase64;
        host.shareIntakeContainer.removeAllViews();
        host.shareIntakeContainer.setVisibility(View.VISIBLE);

        LinearLayout card = host.makeCard(theme.surface, theme.border, 16);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        LinearLayout head = new LinearLayout(host);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setBaselineAligned(false);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView ivSh = new ImageView(host);
        ivSh.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.SHARE, 15, textPrimary));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMarginEnd(host.dp(7));
        head.addView(ivSh, slp);

        TextView tvT = new TextView(host);
        tvT.setText(payload.previewTitle);
        tvT.setTextColor(textPrimary);
        tvT.setTextSize(13.5f);
        tvT.setTypeface(null, Typeface.BOLD);
        tvT.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(tvT);

        ImageView ivClose = new ImageView(host);
        ivClose.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.CLOSE, 15, textSub));
        ivClose.setPadding(host.dp(6), host.dp(6), host.dp(6), host.dp(6));
        ivClose.setOnClickListener(v -> host.clearShareIntakeCard());
        head.addView(ivClose, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(head);

        TextView tvPrev = new TextView(host);
        tvPrev.setText(payload.previewSummary);
        tvPrev.setTextColor(textSub);
        tvPrev.setTextSize(12.2f);
        tvPrev.setPadding(0, host.dp(6), 0, host.dp(10));
        card.addView(tvPrev);

        final boolean hasDirectAi = snap.isEngineConnected() || snap.localModelConfigured;
        List<ShareIntakeHelper.IntakeAction> actions =
                ShareIntakeHelper.buildShareIntakeActions(payload, hasDirectAi, snap.isEngineConnected());

        LinearLayout row1 = new LinearLayout(host);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setBaselineAligned(false);

        LinearLayout row2 = new LinearLayout(host);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setBaselineAligned(false);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = host.dp(6);
        row2.setLayoutParams(r2lp);

        for (int i = 0; i < actions.size(); i++) {
            final ShareIntakeHelper.IntakeAction act = actions.get(i);
            LinearLayout targetRow = (i < 2) ? row1 : row2;
            String bgHex = act.primary ? theme.accent : theme.bg;
            String fgHex = act.primary ? theme.primaryBtnFg : theme.textPrimary;
            host.addFlexBtnHelper(targetRow, act.label, bgHex, fgHex, v -> {
                if (ShareIntakeHelper.IntakeAction.ID_OFFLINE_OCR.equals(act.id)) {
                    host.toast("正在本机离线识字…");
                    ShareIntakeHelper.runOfflineChineseOcrAsync(host, payload.imagePaths, summary -> {
                        if (host.isFinishing() || host.isDestroyed()) return;
                        host.clearShareIntakeCard();
                        host.removeWelcomeCardIfPresent();
                        if (summary != null && summary.ok && !summary.combinedText.isEmpty()) {
                            host.addBubble("本地离线识字", summary.combinedText, false);
                        } else {
                            host.toast(summary != null && !summary.error.isEmpty()
                                    ? summary.error : "未识别到清晰文字");
                        }
                    });
                } else if (ShareIntakeHelper.IntakeAction.ID_SAVE_POCKET.equals(act.id)) {
                    AppExecutors.runIo(() -> {
                        ShareIntakeHelper.PocketSaveResult res =
                                ShareIntakeHelper.saveShareToPocket(host.getApplicationContext(), payload, "");
                        host.runOnUiThread(() -> {
                            if (host.isFinishing() || host.isDestroyed()) return;
                            host.refreshDrawerData();
                            host.refreshRedesignChromeAndPages();
                            host.clearShareIntakeCard();
                            host.toast(res != null && res.ok
                                    ? ("已存入临时备忘" + (!res.preservedAttachments.isEmpty()
                                            ? "（已留存 " + res.preservedAttachments.size() + " 份附件）" : ""))
                                    : "保存备忘失败");
                        });
                    });
                } else if (ShareIntakeHelper.IntakeAction.ID_ORGANIZE_OFFLINE.equals(act.id)) {
                    String body = (payload.linkDigest != null && payload.linkDigest.hasReadableContent())
                            ? payload.linkDigest.formatCleanSummary(600)
                            : payload.rawText;
                    host.clearShareIntakeCard();
                    host.removeWelcomeCardIfPresent();
                    host.addBubble("本地离线整理", FastNluEngine.organizeTextOffline(body), false);
                } else if (ShareIntakeHelper.IntakeAction.ID_SEND_TO_DESKTOP.equals(act.id)) {
                    host.clearShareIntakeCard();
                    if (!payload.primaryImageBase64.isEmpty()) {
                        host.promptNoteAndSendToExo(payload.primaryImageBase64, payload.previewTitle);
                    } else {
                        CommandCoordinator.dispatchAsync(
                                host, payload.buildAiPrompt("请转发给电脑端处理"), false);
                    }
                } else if (ShareIntakeHelper.IntakeAction.ID_SEND_TO_AI.equals(act.id)) {
                    host.clearShareIntakeCard();
                    host.removeWelcomeCardIfPresent();
                    String prompt = payload.buildAiPrompt("");
                    String imgB64 = !payload.primaryImageBase64.isEmpty() ? payload.primaryImageBase64 : null;
                    CommandCoordinator.dispatchMultimodalAsync(
                            host, prompt, imgB64, null, false, false, payload.attachments);
                }
            });
        }
        if (row1.getChildCount() > 0) card.addView(row1);
        if (row2.getChildCount() > 0) card.addView(row2);
        host.shareIntakeContainer.addView(card);
    }

    void handleVisualAskResultIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getStringExtra(ScreenCircleOverlayActivity.EXTRA_VISUAL_ACTION);
        String imagePath = intent.getStringExtra(ScreenCircleOverlayActivity.EXTRA_IMAGE_PATH);
        String prompt = intent.getStringExtra(ScreenCircleOverlayActivity.EXTRA_PROMPT_TEXT);
        String extracted = intent.getStringExtra(ScreenCircleOverlayActivity.EXTRA_EXTRACTED_TEXT);
        boolean autoDispatch = intent.getBooleanExtra(ScreenCircleOverlayActivity.EXTRA_AUTO_DISPATCH, true);

        host.switchMainNavTab(MobileRedesignViews.TAB_ASSISTANT);

        if (ScreenCircleOverlayActivity.VISUAL_ACTION_TODO.equals(action)) {
            String noteText = (extracted != null && !extracted.trim().isEmpty())
                    ? extracted.trim()
                    : (prompt != null && !prompt.trim().isEmpty() ? prompt.trim() : "来自圈屏识图的待办事项");
            String topic = noteText.length() > 36 ? noteText.substring(0, 36) + "…" : noteText;
            DualMemoryVault.addPocketItem(host, "todo", topic, noteText, 168);
            host.refreshDrawerData();
            host.refreshRedesignChromeAndPages();
            host.toast("已记入随身待办");
            return;
        }

        final String finalPrompt = (prompt != null && !prompt.trim().isEmpty())
                ? prompt.trim() : "请帮我看看这张图的内容";
        if (imagePath != null && !imagePath.trim().isEmpty()) {
            File imgFile = new File(imagePath.trim());
            if (imgFile.isFile()) {
                AppExecutors.runBackground(() -> {
                    VisionGateway.ImagePayload payload = VisionGateway.compressImageToJpegBase64(
                            host.getApplicationContext(), Uri.fromFile(imgFile), null, 1280);
                    host.runOnUiThread(() -> {
                        if (host.isFinishing() || host.isDestroyed()) return;
                        if (payload != null && autoDispatch) {
                            host.removeWelcomeCardIfPresent();
                            CommandCoordinator.dispatchMultimodalAsync(
                                    host, finalPrompt, payload.base64, null, false);
                        } else if (payload != null) {
                            host.handlePickedOrCapturedImageForChat(payload, "圈选截图");
                            if (host.etInput != null) {
                                host.etInput.setText(finalPrompt);
                                host.etInput.setSelection(host.etInput.getText().length());
                            }
                        } else {
                            CommandCoordinator.dispatchAsync(host, finalPrompt, false);
                        }
                    });
                });
                return;
            }
        }
        if (autoDispatch) {
            host.removeWelcomeCardIfPresent();
            CommandCoordinator.dispatchAsync(host, finalPrompt, false);
        } else if (host.etInput != null) {
            host.etInput.setText(finalPrompt);
            host.etInput.setSelection(host.etInput.getText().length());
        }
    }
}
