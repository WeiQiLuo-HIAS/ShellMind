package io.github.shellmind;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * ShellMind 4×1 极速桌面小组件（ShellMindQuickWidgetProvider）：
 * 提供「语音」「识屏」「边看边问」「记事」4 枚纯暖纸白/森林青按钮，一键直达对应核心能力。
 */
public final class ShellMindQuickWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_WIDGET_QUICK = "io.github.shellmind.ACTION_WIDGET_QUICK";
    public static final String EXTRA_WIDGET_FEATURE = "widget_feature";

    public static final String FEATURE_VOICE = "voice";
    public static final String FEATURE_SCREEN_OCR = "screen_ocr";
    public static final String FEATURE_ASK_WITH_SCREEN = "ask_with_screen";
    public static final String FEATURE_QUICK_NOTE = "quick_note";

    private static final int REQ_VOICE = 6101;
    private static final int REQ_SCREEN = 6102;
    private static final int REQ_ASK_SCREEN = 6103;
    private static final int REQ_NOTE = 6104;

    public static final List<String> ORDERED_FEATURES = Collections.unmodifiableList(Arrays.asList(
            FEATURE_VOICE,
            FEATURE_SCREEN_OCR,
            FEATURE_ASK_WITH_SCREEN,
            FEATURE_QUICK_NOTE
    ));

    public static final List<String> ORDERED_LABELS = Collections.unmodifiableList(Arrays.asList(
            "语音",
            "识屏",
            "边看边问",
            "记事"
    ));

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        if (context == null || appWidgetManager == null || appWidgetIds == null) return;
        RemoteViews views = buildRemoteViews(context);
        for (int widgetId : appWidgetIds) {
            appWidgetManager.updateAppWidget(widgetId, views);
        }
    }

    public static void requestUpdateAll(Context context) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            AppWidgetManager mgr = AppWidgetManager.getInstance(app);
            if (mgr == null) return;
            ComponentName cn = new ComponentName(app, ShellMindQuickWidgetProvider.class);
            int[] ids = mgr.getAppWidgetIds(cn);
            if (ids != null && ids.length > 0) {
                RemoteViews views = buildRemoteViews(app);
                for (int id : ids) {
                    mgr.updateAppWidget(id, views);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static RemoteViews buildRemoteViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_shellmind_quick);
        views.setOnClickPendingIntent(
                R.id.widget_btn_voice,
                createActivityPendingIntent(context, REQ_VOICE, buildLaunchIntent(context, FEATURE_VOICE))
        );
        views.setOnClickPendingIntent(
                R.id.widget_btn_screen,
                createActivityPendingIntent(context, REQ_SCREEN, buildLaunchIntent(context, FEATURE_SCREEN_OCR))
        );
        views.setOnClickPendingIntent(
                R.id.widget_btn_ask_screen,
                createActivityPendingIntent(context, REQ_ASK_SCREEN, buildLaunchIntent(context, FEATURE_ASK_WITH_SCREEN))
        );
        views.setOnClickPendingIntent(
                R.id.widget_btn_note,
                createActivityPendingIntent(context, REQ_NOTE, buildLaunchIntent(context, FEATURE_QUICK_NOTE))
        );
        return views;
    }

    public static Intent buildLaunchIntent(Context context, String feature) {
        String safeFeature = feature != null ? feature.trim() : FEATURE_VOICE;
        if (FEATURE_VOICE.equals(safeFeature)) {
            Intent voiceIntent = new Intent(context, VoiceTriggerActivity.class);
            voiceIntent.setAction("io.github.shellmind.ACTION_VOICE_TRIGGER");
            voiceIntent.putExtra("request_mic_if_missing", true);
            voiceIntent.putExtra(EXTRA_WIDGET_FEATURE, FEATURE_VOICE);
            voiceIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            return voiceIntent;
        }
        Intent mainIntent = new Intent(context, MainActivity.class);
        mainIntent.setAction(ACTION_WIDGET_QUICK);
        mainIntent.putExtra("tab", "assistant");
        mainIntent.putExtra(EXTRA_WIDGET_FEATURE, safeFeature);
        mainIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return mainIntent;
    }

    public static String describeFeatureLabel(String feature) {
        if (FEATURE_VOICE.equals(feature)) return "语音";
        if (FEATURE_SCREEN_OCR.equals(feature)) return "识屏";
        if (FEATURE_ASK_WITH_SCREEN.equals(feature)) return "边看边问";
        if (FEATURE_QUICK_NOTE.equals(feature)) return "记事";
        return "";
    }

    private static PendingIntent createActivityPendingIntent(Context context, int requestCode, Intent intent) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(context, requestCode, intent, flags);
    }
}
