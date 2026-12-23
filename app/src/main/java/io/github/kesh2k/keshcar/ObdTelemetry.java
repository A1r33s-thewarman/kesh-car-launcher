package io.github.kesh2k.keshcar;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Vehicle telemetry data engine: GPS 0-100 acceleration timer, accelerometer G-force meter,
 * and simulated OBD-II metrics (Battery, Coolant, IAT, demo Peak Speed, and RPM).
 */
public class ObdTelemetry implements SensorEventListener {

  public interface Listener {
    void onTelemetryUpdate();
  }

  public float battVolts = 14.1f;
  public int coolantC = 88;
  public int iatC = 32;
  public float gForce = 0.85f;
  public float currentZeroToHundred = 6.82f;
  public float bestZeroToHundred = 6.75f;
  public int peakSpeedKmh = 213;
  public int peakRpm = 6800;

  public int rpm = 6800;
  public int maxRpm = 7200;
  public boolean rMode = true; // true = Telemetry / R-Mode view, false = Map view
  private float gpsSpeedKmh = Float.NaN;
  private float prevEcoSpeed = 0f;

  // 0-100 km/h GPS Timer state
  private long accelStartMs = 0;
  private boolean accelArmed = false;

  private SensorManager sensorManager;
  private Sensor accelSensor;

  private final Handler handler = new Handler(Looper.getMainLooper());
  private Listener listener;
  private boolean running = false;
  public void setListener(Listener l) {
    this.listener = l;
  }

  public void registerSensors(Context c) {
    try {
      sensorManager = (SensorManager) c.getSystemService(Context.SENSOR_SERVICE);
      if (sensorManager != null) {
        accelSensor = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (accelSensor != null) {
          sensorManager.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_UI);
        }
      }
    } catch (Exception ignored) {}
  }

  public void unregisterSensors() {
    if (sensorManager != null) {
      try { sensorManager.unregisterListener(this); } catch (Exception ignored) {}
    }
  }

  @Override public void onSensorChanged(SensorEvent event) {
    if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER) {
      float ax = event.values[0];
      float ay = event.values[1];
      float az = event.values[2];
      float rawG = (float) (Math.sqrt(ax * ax + ay * ay + az * az) / 9.80665f);
      float measuredG = Math.abs(rawG - 1.0f);
      if (measuredG > gForce) gForce = measuredG;
    }
  }

  @Override public void onAccuracyChanged(Sensor sensor, int accuracy) {}

  /** Updates 0-100 km/h timer based on live GPS speed. */
  public void updateGpsSpeed(float speedKmh) {
    gpsSpeedKmh = speedKmh;

    if (speedKmh <= 2f) {
      accelArmed = true;
      accelStartMs = 0;
    } else if (accelArmed && speedKmh > 5f && accelStartMs == 0) {
      accelStartMs = SystemClock.elapsedRealtime();
    } else if (accelArmed && speedKmh >= 100f && accelStartMs > 0) {
      currentZeroToHundred = (SystemClock.elapsedRealtime() - accelStartMs) / 1000f;
      if (currentZeroToHundred < bestZeroToHundred || bestZeroToHundred == 0f) {
        bestZeroToHundred = currentZeroToHundred;
      }
      accelArmed = false;
    }
  }

  public void resetPeakG() {
    gForce = 0.0f;
  }

  public void clearGpsSpeed() {
    gpsSpeedKmh = Float.NaN;
  }

  public float getGpsSpeedKmh() {
    return gpsSpeedKmh;
  }

  /** Progressive 9-LED eco estimate; returns 9 at idle (0 km/h) or when GPS speed is uninitialized. */
  public int getEcoLedCount() {
    float rawSpeed = (Float.isNaN(gpsSpeedKmh) || Float.isInfinite(gpsSpeedKmh)) ? 0f : Math.max(0f, gpsSpeedKmh);
    float avgSpeed = (prevEcoSpeed + rawSpeed) / 2f;
    prevEcoSpeed = rawSpeed;
    return computeEcoLedCount(avgSpeed);
  }

  public static int computeEcoLedCount(float speedKmh) {
    if (speedKmh < 5f) return 9;
    if (speedKmh < 15f) return 8;
    if (speedKmh < 30f) return 7;
    if (speedKmh < 40f) return 6;
    if (speedKmh < 50f) return 5;
    if (speedKmh < 60f) return 4;
    if (speedKmh < 70f) return 3;
    if (speedKmh < 75f) return 2;
    if (speedKmh <= 80f) return 1;
    if (speedKmh < 90f) return 4;
    if (speedKmh < 100f) return 5;
    if (speedKmh <= 105f) return 6;
    if (speedKmh < 110f) return 7;
    if (speedKmh <= 115f) return 8;
    return 9;
  }

  private final Runnable simTask = new Runnable() {
    @Override public void run() {
      if (!running) return;

      // Small realistic fluctuations
      battVolts = 14.0f + (float) (Math.random() * 0.2);
      coolantC = 88 + (int) (Math.random() * 2 - 1);
      iatC = 32 + (int) (Math.random() * 2 - 1);
      if (accelSensor == null) {
        gForce = 0.20f + (float) (Math.random() * 0.65);
      }

      if (listener != null) listener.onTelemetryUpdate();

      handler.postDelayed(this, 120);
    }
  };

  public void start() {
    if (running) return;
    running = true;
    handler.post(simTask);
  }

  public void stop() {
    running = false;
    handler.removeCallbacks(simTask);
    unregisterSensors();
  }

}
