package io.github.shellmind;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

/**
 * 0ms 透明无感唤醒跳板 Activity：
 * 承接系统数字助理 (ACTION_ASSIST)、长按快捷方式、通知栏磁贴与本地诊断广播，
 * 瞬间拉起无抢焦悬浮窗或执行快反射/体检并立即 finish()，绝不打断前台应用生命周期。
 */
public class VoiceTriggerActivity extends Activity {

    private static final int REQ_OVERLAY_RECORD_AUDIO = 4109;
    private boolean awaitingPermissionResult = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handleTriggerIntent(getIntent());
        if (!awaitingPermissionResult) {
            finish();
            overridePendingTransition(0, 0);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleTriggerIntent(intent);
        if (!awaitingPermissionResult) {
            finish();
            overridePendingTransition(0, 0);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        awaitingPermissionResult = false;
        if (requestCode == REQ_OVERLAY_RECORD_AUDIO) {
            boolean granted = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!AutoStealthGuard.isTrueStealthActive(getApplicationContext())) {
                if (granted) {
                    HudForegroundService.ensureStarted(getApplicationContext(), true);
                    OverlayHudManager.showInspector(this, true);
                } else if (UniversalVoiceEngine.canUseImeWithoutRecordAudio(getApplicationContext(), true)) {
                    HudForegroundService.ensureStarted(getApplicationContext(), false);
                    OverlayHudManager.showInspector(this, true);
                } else {
                    Toast.makeText(getApplicationContext(),
                            "尚未授予麦克风权限，可先用右上角「键盘」打字或输入法语音输入",
                            Toast.LENGTH_SHORT).show();
                }
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }

    private void handleTriggerIntent(Intent intent) {
        String action = intent != null ? intent.getAction() : "";
        if ("io.github.shellmind.ACTION_CLEAN_SHIELD".equals(action)) {
            boolean forceFull = intent.getBooleanExtra("force_full", false);
            AutoStealthGuard.StealthToggleResult res =
                    AutoStealthGuard.toggleTrueStealth(getApplicationContext(), forceFull);
            if (res.stealthActive || AutoStealthGuard.isTrueStealthActive(getApplicationContext())) {
                OverlayHudManager.dismissAll(getApplicationContext());
            } else {
                OverlayHudManager.updateStatus(this, res.title, res.message);
            }
            Toast.makeText(getApplicationContext(), res.message, Toast.LENGTH_SHORT).show();
            return;
        }

        if (AutoStealthGuard.isTrueStealthActive(getApplicationContext())) {
            OverlayHudManager.dismissAll(getApplicationContext());
            Toast.makeText(getApplicationContext(),
                    "当前处于真隐身模式，悬浮窗已隐藏；退出隐身后即可恢复使用",
                    Toast.LENGTH_SHORT).show();
            return;
        }

        if ("io.github.shellmind.ACTION_TOGGLE_HUD".equals(action)) {
            String mode = intent.getStringExtra("level");
            if ("L0".equalsIgnoreCase(mode)) {
                OverlayHudManager.showCapsule(this);
            } else if ("L1".equalsIgnoreCase(mode)) {
                OverlayHudManager.showInspector(this, false);
            } else {
                OverlayHudManager.toggleHud(this);
            }
            return;
        }

        boolean requestMicIfMissing = intent != null && intent.getBooleanExtra("request_mic_if_missing", false);
        boolean micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        if (requestMicIfMissing && !micGranted
                && !UniversalVoiceEngine.canUseImeWithoutRecordAudio(getApplicationContext(), true)) {
            awaitingPermissionResult = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_OVERLAY_RECORD_AUDIO);
            return;
        }

        // 默认：语音唤醒入口（有麦克风权限时瞬间将 FGS 提权为 MICROPHONE；无麦克风权限走输入法听写时不强制提权）
        FeedbackController.pulseListen(this);
        HudForegroundService.ensureStarted(getApplicationContext(), micGranted);
        new Thread(() -> DeviceAssetCard.ensureLoaded(getApplicationContext())).start();
        OverlayHudManager.showInspector(this, true);
    }
}
