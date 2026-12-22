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
 * and simulated OBD-II metrics (Battery, Coolant, IAT, Peak Speed, and RPM).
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
  public int peakSpeedKmh = 198;
  public int peakRpm = 6800;

  public int rpm = 2400;
  public int maxRpm = 7200;
  public boolean rMode = true; // true = Telemetry / R-Mode view, false = Map view

  // 0-100 km/h GPS Timer state
  private long accelStartMs = 0;
  private boolean accelArmed = false;

  private SensorManager sensorManager;
  private Sensor accelSensor;

  private final Handler handler = new Handler(Looper.getMainLooper());
  private Listener listener;
  private boolean running = false;
  private int revDirection = 1; // 1 = rev up, -1 = rev down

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
    if (speedKmh > peakSpeedKmh) peakSpeedKmh = Math.round(speedKmh);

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

  private final Runnable simTask = new Runnable() {
    @Override public void run() {
      if (!running) return;

      // Simulate RPM revving up and down (idling, accelerating, shifting gears)
      rpm += revDirection * (120 + (int) (Math.random() * 80));
      if (rpm >= 6800) {
        rpm = 6800;
        revDirection = -1; // "shift gear"
      } else if (rpm <= 1800) {
        rpm = 1800;
        revDirection = 1;
      }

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

  /** Calculates how many shift lights (0 to 8) should be lit based on current RPM. */
  public int getShiftLightCount() {
    float ratio = Math.max(0f, Math.min(1f, (rpm - 2000f) / (maxRpm - 2000f)));
    return Math.round(ratio * 8f);
  }
}
