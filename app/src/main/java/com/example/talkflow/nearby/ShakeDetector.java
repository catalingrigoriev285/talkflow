package com.example.talkflow.nearby;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;

import androidx.annotation.Nullable;

/**
 * Tells when the phone is shaken: two hard jolts shortly after each other, measured with the
 * accelerometer (no permission needed). After a shake it stays quiet for a moment, so one
 * shake is reported once.
 */
final class ShakeDetector implements SensorEventListener {

    /** A jolt is this many times gravity; walking and putting the phone down stay well under. */
    private static final float JOLT_G = 2.3f;
    private static final long JOLT_GAP_MS = 100;
    private static final long JOLT_WINDOW_MS = 600;
    private static final long QUIET_MS = 2_000;

    @Nullable
    private SensorManager sensors;
    @Nullable
    private Runnable onShake;
    private long lastJolt;
    private long lastShake;

    /** Starts listening; {@code onShake} runs on the main thread. Does nothing without an accelerometer. */
    void start(Context context, Runnable onShake) {
        stop();
        SensorManager manager = context.getSystemService(SensorManager.class);
        Sensor accelerometer = manager == null ? null : manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (accelerometer == null) return;
        this.onShake = onShake;
        sensors = manager;
        manager.registerListener(this, accelerometer, SensorManager.SENSOR_DELAY_UI);
    }

    void stop() {
        if (sensors != null) sensors.unregisterListener(this);
        sensors = null;
        onShake = null;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        float x = event.values[0];
        float y = event.values[1];
        float z = event.values[2];
        double g = Math.sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH;
        if (g < JOLT_G) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastShake < QUIET_MS || now - lastJolt < JOLT_GAP_MS) return; // same swing
        boolean second = now - lastJolt <= JOLT_WINDOW_MS;
        lastJolt = now;
        if (!second) return;
        lastShake = now;
        if (onShake != null) onShake.run();
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
