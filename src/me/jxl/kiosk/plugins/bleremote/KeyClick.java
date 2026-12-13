// SPDX-License-Identifier: Apache-2.0
package me.jxl.kiosk.plugins.bleremote;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;

import java.io.File;
import java.lang.reflect.Method;

import me.jxl.kiosk.plugins.PluginHost;

/**
 * The two sounds that answer a hardware key press, from the plugin's own SoundPool.
 *
 * Two outcomes, two sounds: a short tick when the press was ACCEPTED, a low double thud when it was
 * received and REJECTED (a guard, a hold, or a power press while the TV is already starting). Silence
 * is a third answer: nothing was delivered to the plugin at all, as while a voice turn holds the
 * microphone. Keeping those apart is the point - the viewer can tell "did not arrive" from "arrived,
 * would not act".
 *
 * Both samples ship in the package (click.wav, reject.wav), so the timbre does not depend on what a
 * vendor's firmware maps into its ui sounds, and the volume is ours per play.
 *
 * Why not the plugin API: the host has no sound call, and its command allowlist refuses playChime and
 * playSound ("Command is not available through this plugin session"). Publishing a player to reach
 * openAudio would make the plugin the Now Playing pick and stop whatever music is playing, which a key
 * press must never do.
 *
 * A plugin runs inside Kiosk Satellite's own process, so Android's audio is reachable: the Context
 * comes from ActivityThread.currentApplication(), the handle the framework gives every View, and it is
 * used only to fetch the AudioManager. The pool plays on USAGE_ASSISTANCE_SONIFICATION, the stream the
 * system's own touch sounds ride, and takes no audio focus, so a key press neither ducks music nor
 * interrupts the assistant.
 *
 * If the pool cannot load (no asset, no audio path), the accepted sound falls back to the framework's
 * own FX_KEY_CLICK and the rejected sound stays silent: feedback never blocks a key.
 */
final class KeyClick {
    private static final String TAG = "key sounds";

    private final PluginHost host;
    private final Object audioManager;
    private final Method playEffect;
    private final int fxKeyClick;
    private final SoundPool pool;
    private final int clickId;
    private final int rejectId;
    private final int workingId;
    private boolean failureLogged;

    private KeyClick(PluginHost host, Object audioManager, Method playEffect, int fxKeyClick,
                     SoundPool pool, int clickId, int rejectId, int workingId) {
        this.host = host;
        this.audioManager = audioManager;
        this.playEffect = playEffect;
        this.fxKeyClick = fxKeyClick;
        this.pool = pool;
        this.clickId = clickId;
        this.rejectId = rejectId;
        this.workingId = workingId;
    }

    static KeyClick create(PluginHost host) {
        Object audioManager = null;
        Method playEffect = null;
        int fxKeyClick = 0;
        SoundPool pool = null;
        int clickId = 0;
        int rejectId = 0;
        int workingId = 0;
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Context context = (Context) activityThread.getMethod("currentApplication").invoke(null);
            if (context != null) {
                audioManager = context.getSystemService(Context.AUDIO_SERVICE);
                Class<?> audio = Class.forName("android.media.AudioManager");
                fxKeyClick = audio.getField("FX_KEY_CLICK").getInt(null);
                try {
                    // The volume overload is hidden from the public SDK, so it is reached reflectively.
                    playEffect = audio.getMethod("playSoundEffect", int.class, float.class);
                } catch (NoSuchMethodException ignored) {
                    // Older frameworks: the volume carries only on the one-argument call.
                    playEffect = audio.getMethod("playSoundEffect", int.class);
                }
                pool = new SoundPool.Builder()
                        .setMaxStreams(3)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build())
                        .build();
                clickId = load(host, pool, "click.wav");
                rejectId = load(host, pool, "reject.wav");
                workingId = load(host, pool, "working.wav");
                if (host != null) {
                    host.log(TAG + ": click " + (clickId != 0 ? "loaded" : "unavailable")
                            + ", reject " + (rejectId != 0 ? "loaded" : "unavailable")
                            + ", working " + (workingId != 0 ? "loaded" : "unavailable"));
                }
            }
        } catch (Throwable e) {
            if (host != null) host.log(TAG + ": no audio path (" + describe(e) + ")");
        }
        return new KeyClick(host, audioManager, playEffect, fxKeyClick, pool, clickId, rejectId,
                            workingId);
    }

    /** Load a packaged sample through the plugin's own asset path, assuming no KS install layout. */
    private static int load(PluginHost host, SoundPool pool, String name) {
        try {
            String path = host.assetPath(name);
            if (path == null || !new File(path).isFile()) return 0;
            return pool.load(path, 1);
        } catch (Throwable e) {
            if (host != null) host.log(TAG + ": " + name + " did not load (" + describe(e) + ")");
            return 0;
        }
    }

    /** The press was accepted: a short tick. */
    void accepted(double volume) {
        play(clickId, volume, true);
    }

    /** The press arrived and was refused: a low double thud. */
    void rejected(double volume) {
        play(rejectId, volume, false);
    }

    /**
     * A voice turn was heard and the assistant is working: a soft two-tone fall.
     *
     * It answers the one press that has no other answer - the voice key, whose result arrives many
     * seconds later. Silence under that wait reads as "it did not hear me". This is a third distinct
     * sound, never the accepted tick, so "heard you, working" cannot be confused with "press acted".
     * No framework fallback: a wrong timbre would say the wrong thing.
     */
    void working(double volume) {
        play(workingId, volume, false);
    }

    private void play(int id, double volume, boolean fallBackToFramework) {
        float level = (float) Math.max(0.0, Math.min(1.0, volume));
        if (pool != null && id != 0) {
            try {
                pool.play(id, level, level, 1, 0, 1.0f);
                return;
            } catch (Throwable e) {
                logOnce(describe(e));
            }
        }
        if (fallBackToFramework && playEffect != null && audioManager != null) {
            try {
                if (playEffect.getParameterTypes().length == 2) {
                    playEffect.invoke(audioManager, fxKeyClick, level);
                } else {
                    playEffect.invoke(audioManager, fxKeyClick);
                }
            } catch (Throwable e) {
                logOnce(describe(e));
            }
        }
    }

    private void logOnce(String message) {
        if (failureLogged) return;
        failureLogged = true;
        if (host != null) host.log(TAG + ": " + message);
    }

    private static String describe(Throwable e) {
        Throwable cause = e.getCause() != null ? e.getCause() : e;
        String message = cause.getMessage();
        return cause.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }
}
