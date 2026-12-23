package com.polyvoice.studio;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.view.accessibility.AccessibilityEvent;

public final class PolyAccessibilityService extends AccessibilityService {

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        if (!RealtimeVoiceService.enabled) {
            Intent intent = new Intent(this, RealtimeVoiceService.class);
            intent.setAction("enable");
            intent.putExtra("captureOutput", true);
            startForegroundService(intent);
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }
}
