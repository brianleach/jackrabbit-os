package com.resonolabs.voice;

import android.app.Activity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import com.resonolabs.feature.voice.VoicePageView;
import com.resonolabs.feature.voice.VoiceSessionHandoff;
import com.resonolabs.feature.voiceeleven.ElevenVoicePageView;
import com.resonolabs.feature.settings.SettingsPanelView;
import com.resonolabs.feature.settings.ManagementPairingSource;
import com.resonolabs.feature.cards.CardsPageView;
import com.resonolabs.runtime.host.ManagementOpenAiSource;
import com.resonolabs.feature.camera.CameraHandoffPage;
import com.resonolabs.hardware.motor.R1MotorServiceClient;
import com.resonolabs.ui.input.HardwareInputRouter;
import com.resonolabs.ui.input.UiInputIntent;
import com.resonolabs.feature.backgroundrun.BackgroundRunPanelView;
import com.resonolabs.runtime.host.RuntimeBackgroundRunClient;
import com.resonolabs.runtime.host.RuntimeCreationImportClient;
import com.resonolabs.feature.creationimport.CreationImportView;

final class ProductRootView extends FrameLayout {
    /** Spike: exactly one of {@code voice} / {@code elevenVoice} is non-null; {@code voicePage} is that view. */
    private final VoicePageView voice;
    private final ElevenVoicePageView elevenVoice;
    private final View voicePage;
    private final SettingsPanelView settings;
    private final CardsPageView cards;
    private final ProductChromeView chrome;
    private final R1MotorServiceClient motor;
    private final CameraHandoffPage camera;
    private final BackgroundRunPanelView runner;
    private final CreationImportView creationImport;
    private boolean settingsOpen;
    private boolean cardsOpen;
    private boolean cameraOpen;
    private boolean cardContentOpen;
    private boolean runnerOpen;
    private boolean creationImportOpen;
    private float gestureDownX;
    private float gestureDownY;
    private boolean horizontalGesture;

    ProductRootView(
            Activity activity,
            Runnable restart,
            ManagementPairingSource managementPairing,
            ManagementOpenAiSource openAiSource,
            RuntimeBackgroundRunClient backgroundRuns,
            RuntimeCreationImportClient creationImports
    ) {
        super(activity);
        motor = new R1MotorServiceClient(activity);
        if (BuildConfig.VOICE_ELEVEN) {
            // Spike: ElevenLabs agent page. It carries no image handoff, so the camera
            // page gets an unavailable handoff and never enters handoff mode.
            voice = null;
            elevenVoice = new ElevenVoicePageView(activity, BuildConfig.ELEVEN_API_KEY,
                    BuildConfig.ELEVEN_AGENT_ID);
            voicePage = elevenVoice;
            camera = new CameraHandoffPage(activity, motor, new VoiceSessionHandoff() {
                @Override public boolean isAvailable() { return false; }
                @Override public boolean submitImage(byte[] image, String mimeType, String filename) {
                    return false;
                }
            }, this::returnFromCamera);
        } else {
            voice = new VoicePageView(activity, this::openCameraHandoff);
            elevenVoice = null;
            voicePage = voice;
            camera = new CameraHandoffPage(activity, motor, voice, this::returnFromCamera);
        }
        camera.setVisibility(GONE);
        cards = new CardsPageView(activity, this::openVoice, this::showCreation);
        cards.setVisibility(GONE);
        chrome = new ProductChromeView(activity, this::openSettings, this::openVoice,
                this::openCards, this::openRunner);
        runner = new BackgroundRunPanelView(activity, backgroundRuns, chrome::showRuns,
                this::closeRunner);
        runner.setVisibility(GONE);
        creationImport = new CreationImportView(activity, motor, creationImports, this::closeCreationImport);
        creationImport.setVisibility(GONE);
        settings = new SettingsPanelView(activity, this::closeSettings, restart,
                this::openCreationImport, managementPairing, openAiSource);
        settings.setVisibility(GONE);
        addView(voicePage, match());
        addView(cards, match());
        addView(camera, match());
        addView(runner, match());
        addView(creationImport, match());
        LayoutParams chromeParams = new LayoutParams(LayoutParams.MATCH_PARENT, 142);
        addView(chrome, chromeParams);
        addView(settings, match());
        setFocusable(true);
        setFocusableInTouchMode(true);
        setContentDescription("ReSono R1 HOME");
        runner.start();
    }

    private LayoutParams match() {
        return new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
    }

    private void openSettings() {
        settingsOpen = true;
        voicePage.setVisibility(GONE);
        cards.setVisibility(GONE);
        cards.stop();
        chrome.setVisibility(GONE);
        settings.setVisibility(VISIBLE);
        settings.requestFocus();
    }

    private void openRunner() {
        runnerOpen = true;
        voicePage.setVisibility(GONE); cards.setVisibility(GONE); chrome.setVisibility(GONE);
        runner.setVisibility(VISIBLE); runner.opened(); runner.requestFocus();
    }

    private void closeRunner() {
        runnerOpen = false; runner.setVisibility(GONE); chrome.setVisibility(VISIBLE);
        if (cardsOpen) { cards.setVisibility(VISIBLE); cards.start(); cards.requestFocus(); }
        else { voicePage.setVisibility(VISIBLE); voicePage.requestFocus(); }
    }

    private void closeSettings() {
        settingsOpen = false;
        settings.setVisibility(GONE);
        chrome.setVisibility(VISIBLE);
        if (cardsOpen) {
            cards.setVisibility(VISIBLE);
            cards.start();
            cards.requestFocus();
        } else {
            voicePage.setVisibility(VISIBLE);
            voicePage.requestFocus();
        }
    }

    private void openCreationImport() {
        creationImportOpen = true;
        settings.setVisibility(GONE);
        creationImport.setVisibility(VISIBLE);
        creationImport.start();
        creationImport.requestFocus();
    }

    private void closeCreationImport() {
        creationImportOpen = false;
        creationImport.stop();
        creationImport.setVisibility(GONE);
        settings.setVisibility(VISIBLE);
        settings.requestFocus();
    }

    private void openCards() {
        cardsOpen = true;
        chrome.showCards(true);
        voicePage.setVisibility(GONE);
        cards.setVisibility(VISIBLE);
        cards.start();
        cards.requestFocus();
    }

    private void openVoice() {
        cardsOpen = false;
        chrome.showCards(false);
        cards.stop();
        cards.setVisibility(GONE);
        voicePage.setVisibility(VISIBLE);
        voicePage.requestFocus();
    }

    private void showCreation(boolean visible) {
        cardContentOpen = visible;
        chrome.setVisibility(visible ? GONE : VISIBLE);
    }

    private void openCameraHandoff() {
        cameraOpen = true;
        voicePage.setVisibility(GONE); cards.setVisibility(GONE); chrome.setVisibility(GONE);
        camera.setVisibility(VISIBLE); camera.startHandoff(); camera.requestFocus();
    }

    private void openCamera() {
        if (settingsOpen || cameraOpen) return;
        cameraOpen = true;
        voicePage.setVisibility(GONE); cards.setVisibility(GONE); chrome.setVisibility(GONE);
        camera.setVisibility(VISIBLE); camera.startPreview(); camera.requestFocus();
    }

    private void returnFromCamera() {
        cameraOpen = false;
        camera.setVisibility(GONE); chrome.setVisibility(cardContentOpen ? GONE : VISIBLE);
        if (cardsOpen) {
            cards.setVisibility(VISIBLE); cards.start(); cards.requestFocus();
        } else {
            voicePage.setVisibility(VISIBLE); voicePage.requestFocus();
        }
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (settingsOpen || runnerOpen || creationImportOpen) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                gestureDownX = event.getX();
                gestureDownY = event.getY();
                horizontalGesture = false;
            }
            case MotionEvent.ACTION_MOVE -> {
                float dx = event.getX() - gestureDownX;
                float dy = event.getY() - gestureDownY;
                if (Math.abs(dx) >= 42f && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                    horizontalGesture = true;
                    return true;
                }
            }
            default -> { }
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!horizontalGesture) return true;
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            float dx = event.getX() - gestureDownX;
            if (dx <= -72f && !cameraOpen) openCamera();
            else if (dx >= 72f && cameraOpen) {
                camera.stop();
                returnFromCamera();
            }
            horizontalGesture = false;
        } else if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            horizontalGesture = false;
        }
        return true;
    }

    boolean onHardwareKey(KeyEvent event) {
        UiInputIntent intent = HardwareInputRouter.keyIntent(event.getKeyCode());
        if (intent == null) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN) dispatch(intent);
        return true;
    }

    boolean onHardwareMotion(MotionEvent event) {
        UiInputIntent intent = HardwareInputRouter.motionIntent(event);
        if (intent == null) return false;
        dispatch(intent);
        return true;
    }

    boolean navigateBack() {
        if (creationImportOpen) return creationImport.onInput(UiInputIntent.BACK);
        if (runnerOpen) return runner.onInput(UiInputIntent.BACK);
        if (cameraOpen) {
            camera.stop();
            returnFromCamera();
            return true;
        }
        if (settingsOpen) return settings.onInput(UiInputIntent.BACK);
        if (cardsOpen) return cards.onInput(UiInputIntent.BACK);
        return true;
    }

    private void dispatch(UiInputIntent intent) {
        if (creationImportOpen) creationImport.onInput(intent);
        else if (runnerOpen) runner.onInput(intent);
        else if (settingsOpen) settings.onInput(intent);
        else if (cardsOpen) cards.onInput(intent);
        else if (elevenVoice != null) elevenVoice.onInput(intent);
        else voice.onInput(intent);
    }

    void close() {
        if (elevenVoice != null) elevenVoice.close();
        else voice.close();
        cards.close();
        camera.close();
        creationImport.close();
        runner.stop();
        motor.close();
    }
}
