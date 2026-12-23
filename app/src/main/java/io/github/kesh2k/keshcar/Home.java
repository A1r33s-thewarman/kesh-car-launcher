package io.github.kesh2k.keshcar;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Point;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONObject;
import org.osmdroid.config.Configuration;
import org.osmdroid.events.MapListener;
import org.osmdroid.events.ScrollEvent;
import org.osmdroid.events.ZoomEvent;
import org.osmdroid.tileprovider.MapTileProviderBasic;
import org.osmdroid.tileprovider.cachemanager.CacheManager;
import org.osmdroid.tileprovider.modules.ArchiveFileFactory;
import org.osmdroid.tileprovider.modules.IArchiveFile;
import org.osmdroid.tileprovider.modules.SqliteArchiveTileWriter;
import org.osmdroid.tileprovider.tilesource.ITileSource;
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase;
import org.osmdroid.tileprovider.tilesource.XYTileSource;
import org.osmdroid.util.BoundingBox;
import org.osmdroid.util.MapTileIndex;
import org.osmdroid.util.GeoPoint;
import org.osmdroid.views.MapView;
import org.osmdroid.views.overlay.Overlay;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Scanner;

/**
 * Kesh Car: sidebar (clock, date, app shortcuts), map in the middle (OpenStreetMap, follows the GPS, swipe to the
 * "My car" page) and, on the right, quick tiles (Wi-Fi, Bluetooth, weather) + the now-playing card.
 * Everything is built in code with plain Android views to stay light on cheap head units.
 */
public class Home extends AppCompatActivity {
  static final int TXT = 0xFFF8FAFC, MUTED = 0xB3FFFFFF, ACCENT = 0xFFFF4D6D, GLASS = 0x40000000, LINE = 0x22FFFFFF;
  static final String USER_AGENT = "KeshCar/1.0 (+https://github.com/Kesh-2k/kesh-car-launcher)";
  static final String PREF_THEME_OVERRIDE_UNTIL = "theme_override_until";

  /**
   * Default sidebar shortcuts, one row per slot. Each row lists candidates {package, activity (null = default)};
   * the first installed one wins, so head-unit specific apps (Jancar, FYT/SYU, MTCD...) are only fallbacks and
   * are skipped when missing. A slot with nothing installed shows "+".
   */
  static final String[][][] DEFAULTS = {
      {{"com.waze", null}},
      {{"com.google.android.apps.maps", null}},
      {{"com.google.android.youtube", null}, {"com.google.android.apps.youtube.music", null}},
      {{"com.spotify.music", null}, {"com.tw.music", null}},
      {{"com.tw.radio", null}, {"com.jancar.radio", null}, {"com.syu.radio", null}, {"com.microntek.radio", null}, {"com.android.fmradio", null}},
      {{"com.tw.bt", null}, {"com.jancar.bluetooth", "com.jancar.bluetooth.activity.MainActivity"}, {"com.syu.bt", null}, {"com.microntek.bluetooth", null},
          {"com.google.android.dialer", null}, {"com.android.dialer", null}},
  };
  static final int SLOTS = 6;

  final Handler ui = new Handler(Looper.getMainLooper());
  FrameLayout root, drawer;
  TextView streetLabel, clock, dockTemp, speedNum, street, mTitle, mArtist, mApp;
  ImageView mArt, mBg;
  Btn bPrev, bPlay, bNext;
  View mBar;
  TextView mPos, mDur;
  FrameLayout mBarBox;
  View mProgressHandle, mArtRow, visorDot;
  TextView visorStatus;
  LinearLayout dockApps, quick;
  MapView map;
  Me me;
  boolean dark, following = true;

  final ObdTelemetry telemetry = new ObdTelemetry();
  TextView tvBatt, tvCoolant, tvIat, tvPeakG, tvAccel;
  TextView tvMetricZero, tvMetricZeroSub, tvMetricG, tvMetricGSub, tvMetricCoolant, tvMetricIat, tvMetricPeak, tvMetricRpm;
  SpeedZoneLightsView speedZoneLights;
  ImageView ivVtecBadge;
  private float prevEcoSpeed = 0f;
  private float prevSpeedKmh = -1f;
  private long prevLocationTimeMs = 0L;

  private final Runnable vtecResetRunnable = () -> {
    if (ivVtecBadge != null) {
      ivVtecBadge.setColorFilter(0xFF334155);
      ivVtecBadge.setAlpha(0.45f);
    }
  };

  public int updateEcoLedBar(float speedKmh, boolean isAggressive) {
    float speed = Math.max(0f, speedKmh);
    float avgSpeed = (prevEcoSpeed + speed) / 2f;
    prevEcoSpeed = speed;
    int baseLeds = ObdTelemetry.computeEcoLedCount(avgSpeed);
    int finalLeds = isAggressive ? Math.min(9, baseLeds + 3) : baseLeds;
    triggerVtecIllumination(isAggressive);
    return finalLeds;
  }

  public int updateEcoLedBar(float speedKmh) {
    return updateEcoLedBar(speedKmh, false);
  }

  private void triggerVtecIllumination(boolean isAggressive) {
    if (ivVtecBadge == null) return;
    if (isAggressive) {
      ivVtecBadge.setColorFilter(0xFFFF2A3C);
      ivVtecBadge.setAlpha(1.0f);
      ui.removeCallbacks(vtecResetRunnable);
      ui.postDelayed(vtecResetRunnable, 1200L);
    }
  }
  GForceRadarView gForceRadar;
  View telemetryView, mapContainer;
  TextView rModeBtn;

  LocationManager lm;
  Location lastLoc, geoLoc;
  long lastWeatherAt, lastGeoAt;
  MediaSessionManager msm;
  MediaController ctl;
  ComponentName listener;
  Bitmap lastArt;

  void applyInitialNightMode() {
    android.content.SharedPreferences prefs = getSharedPreferences("home", MODE_PRIVATE);
    long now = System.currentTimeMillis();
    long overrideUntil = prefs.getLong(PREF_THEME_OVERRIDE_UNTIL, 0);
    boolean night;
    if (overrideUntil > now) {
      night = prefs.getBoolean("theme_override_night", false);
    } else {
      prefs.edit().remove(PREF_THEME_OVERRIDE_UNTIL).remove("theme_override_night").apply();
      night = isScheduledNight();
    }
    AppCompatDelegate.setDefaultNightMode(night
        ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO);
  }

  void refreshScheduledNightMode() {
    android.content.SharedPreferences prefs = getSharedPreferences("home", MODE_PRIVATE);
    long now = System.currentTimeMillis();
    long overrideUntil = prefs.getLong(PREF_THEME_OVERRIDE_UNTIL, 0);
    boolean night;
    if (overrideUntil > now) {
      night = prefs.getBoolean("theme_override_night", false);
    } else {
      if (overrideUntil != 0) {
        prefs.edit().remove(PREF_THEME_OVERRIDE_UNTIL).remove("theme_override_night").apply();
      }
      night = isScheduledNight();
    }
    int mode = night ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO;
    if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode);
  }

  static boolean isScheduledNight() {
    int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
    return hour >= 18 || hour < 6;
  }

  long nextThemeBoundaryMillis() {
    Calendar boundary = Calendar.getInstance();
    int hour = boundary.get(Calendar.HOUR_OF_DAY);
    if (hour < 6) {
      boundary.set(Calendar.HOUR_OF_DAY, 6);
    } else if (hour < 18) {
      boundary.set(Calendar.HOUR_OF_DAY, 18);
    } else {
      boundary.add(Calendar.DAY_OF_YEAR, 1);
      boundary.set(Calendar.HOUR_OF_DAY, 6);
    }
    boundary.set(Calendar.MINUTE, 0);
    boundary.set(Calendar.SECOND, 0);
    boundary.set(Calendar.MILLISECOND, 0);
    return boundary.getTimeInMillis();
  }

  void toggleManualNightMode() {
    boolean night = !isNight();
    getSharedPreferences("home", MODE_PRIVATE).edit()
        .putBoolean("theme_override_night", night)
        .putLong(PREF_THEME_OVERRIDE_UNTIL, nextThemeBoundaryMillis())
        .apply();
    AppCompatDelegate.setDefaultNightMode(night
        ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO);
    updateVisorThemeUi();
  }

  void updateVisorThemeUi() {
    boolean night = isNight();
    if (visorStatus != null) visorStatus.setText(night ? "NIGHT SPEC" : "DAY SPEC");
    if (visorDot != null) {
      int accent = getResources().getColor(night ? R.color.accent_cyan : R.color.accent_amber);
      GradientDrawable glow = new GradientDrawable();
      glow.setShape(GradientDrawable.OVAL);
      glow.setGradientType(GradientDrawable.RADIAL_GRADIENT);
      glow.setGradientCenter(0.5f, 0.5f);
      glow.setGradientRadius(hud(5));
      glow.setColors(new int[]{accent, accent & 0x00FFFFFF});
      visorDot.setBackground(glow);
    }
  }

  // ---------- lifecycle ----------

  @Override protected void onCreate(Bundle b) {
    applyInitialNightMode();
    super.onCreate(b);
    org.osmdroid.config.IConfigurationProvider c = Configuration.getInstance();
    c.setUserAgentValue(USER_AGENT);
    // base path = where osmdroid looks for offline archives (downloaded areas); the tile cache stays in cache/
    File osm = OfflineMaps.dir(this);
    osm.mkdirs();
    c.setOsmdroidBasePath(osm);
    c.setOsmdroidTileCache(new File(getCacheDir(), "osm/tiles"));
    c.setTileFileSystemCacheMaxBytes(300L * 1024 * 1024);
    c.setTileFileSystemCacheTrimBytes(250L * 1024 * 1024);
    try { ArchiveFileFactory.registerArchiveFileProvider(UniversalDatabaseFileArchive.class, "sqlite"); } catch (Exception ignored) {}
    lm = (LocationManager) getSystemService(LOCATION_SERVICE);
    msm = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
    listener = new ComponentName(this, MediaListener.class);
    mph = getSharedPreferences("home", MODE_PRIVATE).getBoolean("mph", false);
    telemetry.setListener(this::onTelemetryUpdate);
    setContentView(build());
    fillApps();
    new Thread(() -> { streets.load(this); ui.post(this::maybeStreet); }).start();
  }

  void onTelemetryUpdate() {
    if (tvBatt != null) setIfChanged(tvBatt, String.format(Locale.US, "%.1f V", telemetry.battVolts));
    if (tvCoolant != null) setIfChanged(tvCoolant, telemetry.coolantC + " °C");
    if (tvIat != null) setIfChanged(tvIat, telemetry.iatC + " °C");
    if (tvPeakG != null) setIfChanged(tvPeakG, String.format(Locale.US, "%.2f G", telemetry.gForce));
    if (tvAccel != null) setIfChanged(tvAccel, telemetry.bestZeroToHundred > 0
        ? String.format(Locale.US, "%.2f s", telemetry.bestZeroToHundred) : "--");
    if (tvMetricZero != null) setIfChanged(tvMetricZero, String.format(Locale.US, "%.2f s", telemetry.currentZeroToHundred));
    if (tvMetricZeroSub != null) setIfChanged(tvMetricZeroSub, telemetry.bestZeroToHundred > 0
        ? String.format(Locale.US, "BEST %.2fs", telemetry.bestZeroToHundred) : "BEST --");
    if (tvMetricG != null) setIfChanged(tvMetricG, String.format(Locale.US, "%.2f G", telemetry.gForce));
    if (tvMetricCoolant != null) setIfChanged(tvMetricCoolant, telemetry.coolantC + "°C");
    if (tvMetricIat != null) setIfChanged(tvMetricIat, telemetry.iatC + "°C");
    if (tvMetricPeak != null) setIfChanged(tvMetricPeak, telemetry.peakSpeedKmh + " km/h");
    if (tvMetricRpm != null) setIfChanged(tvMetricRpm, "SIM · RPM " + String.format(Locale.US, "%,d", telemetry.rpm));
    if (gForceRadar != null) gForceRadar.setG(telemetry.gForce);
    if (speedZoneLights != null) {
      float currentSpeedKmh = lastMps >= 0 ? lastMps * 3.6f : (telemetry.getGpsSpeedKmh() > 0 ? telemetry.getGpsSpeedKmh() : 0f);
      speedZoneLights.setCount(updateEcoLedBar(currentSpeedKmh));
    }
  }

  @Override protected void onStart() {
    super.onStart();
    IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
    f.addAction(Intent.ACTION_TIME_CHANGED);
    f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
    registerReceiver(tick, f);
    IntentFilter p = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
    p.addAction(Intent.ACTION_PACKAGE_REMOVED);
    p.addAction(Intent.ACTION_PACKAGE_CHANGED);
    p.addDataScheme("package");
    registerReceiver(pkgs, p);
    updateClock();
    askLocation();
    startGps();
    startMedia();
    startStatus();
    maybeWeather();
    telemetry.registerSensors(this);
    telemetry.start();
  }

  @Override protected void onResume() { super.onResume(); immersive(); map.onResume(); }

  @Override protected void onPause() { super.onPause(); map.onPause(); }

  @Override protected void onStop() {
    super.onStop();
    telemetry.stop();
    try { unregisterReceiver(tick); } catch (Exception ignored) {}
    try { unregisterReceiver(pkgs); } catch (Exception ignored) {}
    try { unregisterReceiver(netBt); } catch (Exception ignored) {}
    try { lm.removeUpdates(gps); } catch (Exception ignored) {}
    try { lm.unregisterGnssStatusCallback(gnss); } catch (Exception ignored) {}
    stopMedia();
    getSharedPreferences("home", MODE_PRIVATE).edit().putLong("stopped_at", System.currentTimeMillis()).apply();
    if (tripLoaded) saveTrip();
    if (browser != null) { try { browser.disconnect(); } catch (Exception ignored) {} browser = null; }
  }

  boolean askedLocation;

  /** Runtime location permission, asked once per launch (ADB-provisioned units already have it). */
  void askLocation() {
    if (askedLocation || checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) return;
    askedLocation = true;
    requestPermissions(new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION}, 1);
  }

  @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
    super.onRequestPermissionsResult(req, perms, res);
    if (req == REQUEST_IMPORT_STORAGE) {
      if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
        showOfflineMapFiles(externalMapImportDirectory());
      } else {
        Toast.makeText(this, R.string.offline_import_storage_denied, Toast.LENGTH_LONG).show();
      }
      return;
    }
    if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
      street.setText(R.string.searching_gps);
      streetLabel.setText(gpsLabel());
      startGps();
    }
  }

  @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (f) immersive(); }

  @Override public void onBackPressed() { if (drawer != null) closeDrawer(); else if (areaBox != null) closeAreaPicker(); else showPage(0); }

  @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); if (drawer != null) closeDrawer(); }

  /** Sticky immersive mode: the system bars show up on a swipe and hide again by themselves. */
  void immersive() {
    getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
  }

  final BroadcastReceiver tick = new BroadcastReceiver() {
    @Override public void onReceive(Context c, Intent i) { updateClock(); maybeWeather(); }
  };
  final BroadcastReceiver pkgs = new BroadcastReceiver() {
    @Override public void onReceive(Context c, Intent i) { favsCache = null; fillApps(); updateCanChip(); }
  };

  // ---------- layout ----------

  View build() {
    root = new FrameLayout(this);
    root.setBackgroundColor(0xFF020304);

    LinearLayout main = new LinearLayout(this);
    main.setPadding(hud(12), hud(12), hud(12), hud(12));
    root.addView(main, new FrameLayout.LayoutParams(-1, -1));

    main.addView(buildDock(), new LinearLayout.LayoutParams(hud(84), -1));
    LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, -1, 1);
    mp.leftMargin = hud(12);
    main.addView(buildPager(), mp);

    LinearLayout right = new LinearLayout(this);
    right.setOrientation(LinearLayout.VERTICAL);
    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(hud(272), -1);
    rp.leftMargin = hud(12);
    main.addView(right, rp);
    rightPanel = right;
    quick = panelBg(hud(16));
    quick.setOrientation(LinearLayout.HORIZONTAL);
    quick.setGravity(Gravity.CENTER);
    quick.setPadding(hud(8), hud(8), hud(8), hud(8));
    right.addView(quick, new LinearLayout.LayoutParams(-1, hud(126)));
    buildStatus();
    LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, 0, 1);
    mlp.topMargin = hud(12);
    right.addView(buildMedia(), mlp);
    panelSize = getSharedPreferences("home", MODE_PRIVATE).getInt("panel_size", PANEL_AUTO);
    root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
      if (r - l != or - ol || b - t != ob - ot) ui.post(this::fitPanel);
    });
    return root;
  }

  // ---------- right panel size (map gets the rest) ----------

  static final int PANEL_AUTO = -1, PANEL_HIDDEN = 0;
  /** Settings choices: auto, then the panel's share of the screen width in % (0 = hidden, map only). */
  static final int[] PANEL_CHOICES = {PANEL_AUTO, 32, 20, PANEL_HIDDEN};
  int panelSize = PANEL_AUTO;
  LinearLayout rightPanel, mCol;
  View mTimes;

  void setPanelSize(int v) {
    panelSize = v;
    getSharedPreferences("home", MODE_PRIVATE).edit().putInt("panel_size", v).apply();
    fitPanel();
  }

  /**
   * Sizes the right panel from the real screen instead of fixed dp. The dashboard follows the 1024px reference
   * layout; quick tiles and artwork shrink to fit the height, and on very short screens artwork is hidden.
   */
  void fitPanel() {
    if (root == null || rightPanel == null) return;
    int w = root.getWidth(), h = root.getHeight();
    if (w == 0 || h == 0) return;
    LinearLayout.LayoutParams rp = (LinearLayout.LayoutParams) rightPanel.getLayoutParams();
    if (panelSize == PANEL_HIDDEN) {
      rightPanel.setVisibility(View.GONE);
      return;
    }
    rightPanel.setVisibility(View.VISIBLE);
    int pw = panelSize == PANEL_AUTO ? Math.min(hud(272), Math.round(w * 0.25f)) : Math.round(w * panelSize / 100f);
    pw = Math.max(pw, hud(220));
    int innerH = h - hud(24);
    int quickH = Math.min(hud(126), innerH / 3);
    int mediaH = innerH - quickH - hud(12);
    boolean compact = mediaH < hud(330);
    mApp.setVisibility(compact ? View.GONE : View.VISIBLE);
    mTimes.setVisibility(View.GONE);
    mCol.setPadding(hud(16), hud(16), hud(16), hud(16));
    int fixed = hud(compact ? 154 : 182);
    int art = Math.min(hud(136), Math.min(pw - hud(32), mediaH - fixed));
    sizeBtn(bPrev, 42, 0);
    sizeBtn(bPlay, 54, 18);
    sizeBtn(bNext, 42, 0);
    LinearLayout.LayoutParams al = (LinearLayout.LayoutParams) mArt.getLayoutParams();
    LinearLayout.LayoutParams artRowParams = (LinearLayout.LayoutParams) mArtRow.getLayoutParams();
    mArtRow.setVisibility(art < hud(56) ? View.GONE : View.VISIBLE);
    boolean changed = rp.width != pw || quick.getLayoutParams().height != quickH
        || (art >= hud(56) && (al.width != art || artRowParams.height != art));
    if (!changed) return;
    rp.width = pw;
    rightPanel.setLayoutParams(rp);
    quick.getLayoutParams().height = quickH;
    quick.requestLayout();
    if (art >= hud(56)) {
      al.width = al.height = art;
      mArt.setLayoutParams(al);
      artRowParams.height = art;
      mArtRow.setLayoutParams(artRowParams);
    }
  }

  void sizeBtn(View v, int size, int margin) {
    LinearLayout.LayoutParams l = (LinearLayout.LayoutParams) v.getLayoutParams();
    if (l.width == hud(size) && l.leftMargin == hud(margin)) return;
    l.width = l.height = hud(size);
    l.leftMargin = l.rightMargin = hud(margin);
    v.setLayoutParams(l);
  }

  View telemetryPill(String label, String defVal, int accentColor, int type) {
    LinearLayout card = panelBg(hud(9));
    card.setPadding(hud(4), hud(3), hud(4), hud(3));
    card.setGravity(Gravity.CENTER);
    card.setOrientation(LinearLayout.VERTICAL);

    TextView lbl = dashboardText(8.5f, 0xFF8B9BB0, "sans-serif-bold");
    lbl.setText(label);
    lbl.setLetterSpacing(0.06f);
    lbl.setGravity(Gravity.CENTER);
    card.addView(lbl);

    TextView val = dashboardText(13.5f, TXT, "sans-serif-black");
    val.setText(defVal);
    val.setTextColor(type == 2 ? 0xFFF1F5F9 : accentColor);
    val.setIncludeFontPadding(false);
    val.setGravity(Gravity.CENTER);
    card.addView(val);

    int iconResource = type == 1 ? R.drawable.ic_dock_battery
        : type == 3 ? R.drawable.ic_dock_temp
        : type == 5 ? R.drawable.ic_dock_flag : 0;
    if (iconResource != 0) {
      ImageView icon = new ImageView(this);
      icon.setImageResource(iconResource);
      icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
      icon.setAlpha(0.8f);
      LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(hud(14), hud(12));
      iconParams.gravity = Gravity.CENTER_HORIZONTAL;
      iconParams.topMargin = hud(2);
      card.addView(icon, iconParams);
    } else if (type == 6) {
      LinearLayout icons = new LinearLayout(this);
      icons.setGravity(Gravity.CENTER);
      ImageView camera = new ImageView(this);
      camera.setImageResource(R.drawable.ic_dock_camera);
      camera.setColorFilter(0xFF18C5E8, android.graphics.PorterDuff.Mode.SRC_IN);
      icons.addView(camera, new LinearLayout.LayoutParams(hud(13), hud(13)));
      ImageView equalizer = new ImageView(this);
      equalizer.setImageResource(R.drawable.ic_dock_equalizer);
      LinearLayout.LayoutParams equalizerParams = new LinearLayout.LayoutParams(hud(16), hud(14));
      equalizerParams.leftMargin = hud(4);
      icons.addView(equalizer, equalizerParams);
      LinearLayout.LayoutParams iconsParams = new LinearLayout.LayoutParams(-1, hud(18));
      iconsParams.topMargin = hud(3);
      card.addView(icons, iconsParams);
    }

    if (type == 2) {
      ThermalBar thermal = new ThermalBar(this);
      LinearLayout.LayoutParams thermalParams = new LinearLayout.LayoutParams(-1, hud(4));
      thermalParams.topMargin = hud(4);
      card.addView(thermal, thermalParams);
    } else if (type == 4) {
      View dot = new View(this);
      GradientDrawable dotBg = new GradientDrawable();
      dotBg.setShape(GradientDrawable.OVAL);
      dotBg.setColor(0xFF18C5E8);
      dot.setBackground(dotBg);
      LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(hud(5), hud(5));
      dotParams.gravity = Gravity.CENTER_HORIZONTAL;
      dotParams.topMargin = hud(3);
      card.addView(dot, dotParams);
    }

    if (type == 1) tvBatt = val;
    else if (type == 2) tvCoolant = val;
    else if (type == 3) tvIat = val;
    else if (type == 4) {
      card.setClickable(true);
      card.setOnClickListener(v -> {
        telemetry.resetPeakG();
        onTelemetryUpdate();
      });
    }
    else if (type == 5) tvAccel = val;

    return card;
  }

  View buildDock() {
    LinearLayout d = panelBg(hud(16));
    d.setGravity(Gravity.CENTER_HORIZONTAL);
    d.setPadding(hud(6), hud(10), hud(6), hud(8));

    clock = dashboardText(21, TXT, "sans-serif-bold");
    clock.setGravity(Gravity.CENTER);
    clock.setOnLongClickListener(v -> { if (!open("com.jancar.settings", null)) start(new Intent(android.provider.Settings.ACTION_SETTINGS)); return true; });
    d.addView(clock);

    dockTemp = dashboardText(9.5f, 0xFF8B9BB0, "sans-serif-bold");
    dockTemp.setGravity(Gravity.CENTER);
    dockTemp.setLetterSpacing(0.04f);
    d.addView(dockTemp);

    View divider = new View(this);
    divider.setBackgroundColor(0xFF252D38);
    LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(-1, hud(1));
    dividerParams.topMargin = hud(8);
    dividerParams.bottomMargin = hud(4);
    d.addView(divider, dividerParams);

    LinearLayout pills = new LinearLayout(this);
    pills.setOrientation(LinearLayout.VERTICAL);
    pills.setGravity(Gravity.CENTER_HORIZONTAL);

    LinearLayout.LayoutParams slotParams = new LinearLayout.LayoutParams(-1, 0, 1);
    slotParams.topMargin = hud(4);
    pills.addView(telemetryPill("BATT", "14.1 V", 0xFF18C5E8, 1), slotParams);
    pills.addView(telemetryPill("COOLANT", "88 °C", 0xFFF1F5F9, 2), slotParams);
    pills.addView(telemetryPill("IAT", "32°C", 0xFF18C5E8, 3), slotParams);
    pills.addView(telemetryPill("PEAK G", "0.85 G", 0xFF18C5E8, 4), slotParams);
    pills.addView(telemetryPill("0-100", telemetry.bestZeroToHundred > 0
        ? String.format(Locale.US, "%.2f s", telemetry.bestZeroToHundred) : "--", 0xFFE62434, 5), slotParams);
    pills.addView(telemetryPill("CAM / EQ", "", 0xFF18C5E8, 6), slotParams);

    LinearLayout.LayoutParams pillsParams = new LinearLayout.LayoutParams(-1, 0, 1);
    d.addView(pills, pillsParams);

    ImageView all = new ImageView(this);
    all.setImageResource(R.drawable.ic_apps_grid);
    all.setPadding(hud(8), hud(8), hud(8), hud(8));
    all.setOnClickListener(v -> openDrawer(-1));
    press(all);
    d.addView(all, new LinearLayout.LayoutParams(hud(42), hud(34)));
    return d;
  }

  // ---------- central telemetry & map display ----------

  View buildPager() {
    LinearLayout box = panelBg(hud(16));
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(hud(18), 0, hud(18), hud(10));

    FrameLayout header = new FrameLayout(this);
    LinearLayout.LayoutParams headerParams = new LinearLayout.LayoutParams(-1, hud(72));

    LinearLayout titleBox = new LinearLayout(this);
    titleBox.setOrientation(LinearLayout.VERTICAL);
    titleBox.setGravity(Gravity.CENTER_VERTICAL);

    LinearLayout titleRow = new LinearLayout(this);
    titleRow.setGravity(Gravity.CENTER_VERTICAL);

    TextView title = dashboardText(22, TXT, "sans-serif-black");
    title.setText("CIVIC FD1");
    titleRow.addView(title);
    titleBox.addView(titleRow);

    TextView subtitle = dashboardText(10, 0xFF8B9BB0, "sans-serif-medium");
    subtitle.setText("TYPE S / TELEMETRY");
    subtitle.setLetterSpacing(0.08f);
    LinearLayout.LayoutParams subtitleParams = new LinearLayout.LayoutParams(-2, -2);
    subtitleParams.topMargin = hud(2);
    titleBox.addView(subtitle, subtitleParams);
    FrameLayout.LayoutParams titleBoxParams = new FrameLayout.LayoutParams(-1, -1, Gravity.START | Gravity.TOP);
    titleBoxParams.topMargin = hud(10);
    header.addView(titleBox, titleBoxParams);

    LinearLayout centerBox = new LinearLayout(this);
    centerBox.setOrientation(LinearLayout.VERTICAL);
    centerBox.setGravity(Gravity.CENTER_HORIZONTAL);
    FrameLayout.LayoutParams centerBoxParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    centerBoxParams.topMargin = hud(4);

    LinearLayout shiftHousing = new LinearLayout(this);
    shiftHousing.setOrientation(LinearLayout.HORIZONTAL);
    shiftHousing.setGravity(Gravity.CENTER_VERTICAL);
    shiftHousing.setBackground(new ShiftHousingDrawable());
    shiftHousing.setPadding(hud(14), hud(4), hud(14), hud(4));

    speedZoneLights = new SpeedZoneLightsView(this);
    speedZoneLights.setCount(updateEcoLedBar(0f, false));
    LinearLayout.LayoutParams ledParams = new LinearLayout.LayoutParams(hud(210), hud(20));
    shiftHousing.addView(speedZoneLights, ledParams);

    View divider = new View(this);
    divider.setBackgroundColor(0xFF262F3C);
    LinearLayout.LayoutParams divParams = new LinearLayout.LayoutParams(hud(1), hud(14));
    divParams.leftMargin = hud(8);
    divParams.rightMargin = hud(8);
    shiftHousing.addView(divider, divParams);

    ivVtecBadge = new ImageView(this);
    ivVtecBadge.setId(R.id.iv_vtec_badge);
    ivVtecBadge.setImageResource(R.drawable.ic_vtec_badge);
    ivVtecBadge.setContentDescription("VTEC Indicator");
    ivVtecBadge.setScaleType(ImageView.ScaleType.FIT_CENTER);
    ivVtecBadge.setColorFilter(0xFF334155);
    ivVtecBadge.setAlpha(0.45f);
    LinearLayout.LayoutParams vtecParams = new LinearLayout.LayoutParams(hud(64), hud(11));
    shiftHousing.addView(ivVtecBadge, vtecParams);

    LinearLayout.LayoutParams shiftParams = new LinearLayout.LayoutParams(-2, hud(28));
    shiftParams.gravity = Gravity.CENTER_HORIZONTAL;
    centerBox.addView(shiftHousing, shiftParams);

    ImageView badge = new ImageView(this);
    badge.setImageResource(R.drawable.ic_r_telemetry_badge);
    badge.setContentDescription("R Telemetry");
    LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(hud(116), hud(18));
    badgeParams.topMargin = hud(5);
    badgeParams.gravity = Gravity.CENTER_HORIZONTAL;
    centerBox.addView(badge, badgeParams);

    header.addView(centerBox, centerBoxParams);

    rModeBtn = dashboardText(9, TXT, "sans-serif-bold");
    rModeBtn.setText("R-MODE / CONFIG");
    rModeBtn.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_tune, 0, 0, 0);
    rModeBtn.setCompoundDrawablePadding(hud(5));
    rModeBtn.setPadding(hud(9), hud(5), hud(9), hud(5));
    GradientDrawable rb = new GradientDrawable();
    rb.setColor(0xFF161B22);
    rb.setCornerRadius(hud(7));
    rb.setStroke(hud(1), 0xFF2A3442);
    rModeBtn.setBackground(rb);
    rModeBtn.setOnClickListener(v -> {
      telemetry.rMode = !telemetry.rMode;
      if (telemetryView != null) telemetryView.setVisibility(telemetry.rMode ? View.VISIBLE : View.GONE);
      if (mapContainer != null) mapContainer.setVisibility(telemetry.rMode ? View.GONE : View.VISIBLE);
      rModeBtn.setText(telemetry.rMode ? "R-MODE / CONFIG" : "MAP / CONFIG");
    });
    FrameLayout.LayoutParams modeParams = new FrameLayout.LayoutParams(-2, -2, Gravity.END | Gravity.CENTER_VERTICAL);
    modeParams.topMargin = hud(10);
    header.addView(rModeBtn, modeParams);

    box.addView(header, headerParams);

    // Main Central View Container (Telemetry + Map)
    FrameLayout mainContent = new FrameLayout(this);
    clip(mainContent, hud(18));

    // 1. Telemetry View
    LinearLayout telView = new LinearLayout(this);
    telView.setOrientation(LinearLayout.VERTICAL);

    FrameLayout carStage = new FrameLayout(this);
    carStage.setBackground(new BlueprintBackground(this));
    ImageView carGraphic = new ImageView(this);
    carGraphic.setImageResource(R.drawable.civic_fd1);
    carGraphic.setScaleType(ImageView.ScaleType.FIT_CENTER);
    FrameLayout.LayoutParams carGraphicParams = new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER);
    carGraphicParams.leftMargin = hud(12);
    carGraphicParams.rightMargin = hud(12);
    carStage.addView(carGraphic, carGraphicParams);
    LinearLayout.LayoutParams stageParams = new LinearLayout.LayoutParams(-1, 0, 1f);
    stageParams.bottomMargin = hud(8);
    telView.addView(carStage, stageParams);

    LinearLayout metricsRow = new LinearLayout(this);
    metricsRow.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams metricParams = new LinearLayout.LayoutParams(0, hud(82), 1f);
    metricParams.rightMargin = hud(10);
    metricsRow.addView(buildMetricCard("0-100 KM/H", 1), metricParams);
    metricsRow.addView(buildMetricCard("G-FORCE", 2), metricParams);
    metricsRow.addView(buildMetricCard("COOLANT / IAT", 3), metricParams);
    metricsRow.addView(buildMetricCard("DEMO PEAK SPEED", 4), new LinearLayout.LayoutParams(0, hud(82), 1f));
    telView.addView(metricsRow, new LinearLayout.LayoutParams(-1, hud(82)));

    LinearLayout footer = new LinearLayout(this);
    footer.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout.LayoutParams footerParams = new LinearLayout.LayoutParams(-1, hud(20));
    footerParams.topMargin = hud(4);
    View liveDot = new View(this);
    GradientDrawable liveDotBg = new GradientDrawable();
    liveDotBg.setShape(GradientDrawable.OVAL);
    liveDotBg.setColor(0xFF1ED760);
    liveDot.setBackground(liveDotBg);
    footer.addView(liveDot, new LinearLayout.LayoutParams(hud(6), hud(6)));
    TextView footerText = dashboardText(8, 0xFF8B9BB0, "sans-serif-bold");
    footerText.setText("GPS SPEED ZONE ESTIMATE  ·  SIMULATED OBD-II");
    footerText.setLetterSpacing(0.05f);
    LinearLayout.LayoutParams footerTextParams = new LinearLayout.LayoutParams(-2, -2);
    footerTextParams.leftMargin = hud(7);
    footer.addView(footerText, footerTextParams);
    telView.addView(footer, footerParams);
    telemetryView = telView;
    mainContent.addView(telemetryView, new FrameLayout.LayoutParams(-1, -1));

    // 2. Map Container
    mapContainer = buildMap();
    mapContainer.setVisibility(View.GONE);
    mainContent.addView(mapContainer, new FrameLayout.LayoutParams(-1, -1));

    LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, 0, 1f);
    mlp.topMargin = hud(4);
    box.addView(mainContent, mlp);

    return box;
  }

  View buildMetricCard(String title, int type) {
    LinearLayout card = panelBg(hud(10));
    card.setPadding(hud(10), hud(7), hud(8), hud(7));
    card.setGravity(Gravity.CENTER_VERTICAL);
    TextView label = dashboardText(8, 0xFF8B9BB0, "sans-serif-bold");
    label.setText(title);
    label.setLetterSpacing(0.04f);
    if (type == 3) {
      card.setPadding(hud(10), hud(7), hud(10), hud(7));
      card.addView(label);
      LinearLayout values = new LinearLayout(this);
      values.setGravity(Gravity.CENTER_VERTICAL);
      tvMetricCoolant = dashboardText(16, 0xFFE62434, "sans-serif-black");
      tvMetricCoolant.setText("88°C");
      values.addView(tvMetricCoolant);
      TextView slash = dashboardText(14, 0xFF5A687A, "sans-serif");
      slash.setText(" / ");
      values.addView(slash);
      tvMetricIat = dashboardText(16, 0xFF18C5E8, "sans-serif-black");
      tvMetricIat.setText("32°C");
      values.addView(tvMetricIat);
      LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(-1, 0, 1f);
      valueParams.topMargin = hud(2);
      card.addView(values, valueParams);
      LinearLayout thermalRows = new LinearLayout(this);
      thermalRows.setOrientation(LinearLayout.VERTICAL);
      thermalRows.addView(new ThermalTrack(this, 0xFFE62434, 0.78f),
          new LinearLayout.LayoutParams(-1, hud(8)));
      thermalRows.addView(new ThermalTrack(this, 0xFF18C5E8, 0.45f),
          new LinearLayout.LayoutParams(-1, hud(8)));
      card.addView(thermalRows, new LinearLayout.LayoutParams(-1, hud(16)));
      return card;
    }

    LinearLayout row = new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    LinearLayout textCol = new LinearLayout(this);
    textCol.setOrientation(LinearLayout.VERTICAL);
    textCol.addView(label);
    TextView value = dashboardText(type == 4 ? 15 : 19, TXT, "sans-serif-black");
    if (type == 4) value.setSingleLine(true);
    value.setIncludeFontPadding(false);
    TextView sub = dashboardText(8, 0xFF5A687A, "sans-serif-bold");
    sub.setLetterSpacing(0.02f);
    if (type == 1) {
      tvMetricZero = value;
      value.setText("6.82 s");
      tvMetricZeroSub = sub;
      sub.setText("BEST 6.75s");
      sub.setTextColor(0xFFE62434);
    } else if (type == 2) {
      tvMetricG = value;
      value.setText("0.85 G");
      tvMetricGSub = sub;
      sub.setText("LIVE LATERAL");
      sub.setTextColor(0xFF18C5E8);
    } else {
      tvMetricPeak = value;
      value.setText("213 km/h");
      tvMetricRpm = sub;
      sub.setText("SIM · RPM 6,800");
    }
    textCol.addView(value);
    textCol.addView(sub);
    row.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1f));
    View graphic = type == 1 ? new MiniGaugeView(this)
        : type == 2 ? new GForceRadarView(this) : new SpeedSparklineView(this);
    if (type == 2) gForceRadar = (GForceRadarView) graphic;
    row.addView(graphic, new LinearLayout.LayoutParams(hud(48), hud(48)));
    card.addView(row, new LinearLayout.LayoutParams(-1, -1));
    return card;
  }
  void showPage(int p) {
    if (telemetryView != null) telemetryView.setVisibility(p == 0 ? View.VISIBLE : View.GONE);
    if (mapContainer != null) mapContainer.setVisibility(p == 1 ? View.VISIBLE : View.GONE);
  }

  TextView carName, carDetails, tripKm, tripTime, tripMax, totalKm, tripSince;
  ImageView carImg;
  int page;
  static final int PICK_PHOTO = 41;
  static final String CAR_PHOTO = "car_photo";

  /** "My car" page: the user's car (generic illustration or their own photo) + trip numbers measured by the GPS. */
  View buildCar() {
    FrameLayout c = new FrameLayout(this);
    c.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF0F172A, 0xFF1E1B4B, 0xFF0B1020}));
    c.setClickable(true);
    // "showroom" light behind the car
    View spot = glow(0x5594A3B8, 620);
    c.addView(spot, new FrameLayout.LayoutParams(dp(620), dp(620), Gravity.CENTER));
    spot.setTranslationY(-dp(40));

    LinearLayout col = new LinearLayout(this);
    col.setOrientation(LinearLayout.VERTICAL);
    col.setPadding(dp(30), dp(44), dp(30), dp(20));
    c.addView(col, new FrameLayout.LayoutParams(-1, -1));

    LinearLayout head = new LinearLayout(this);
    head.setGravity(Gravity.TOP);
    LinearLayout names = new LinearLayout(this);
    names.setOrientation(LinearLayout.VERTICAL);
    TextView brand = text(13, MUTED, "sans-serif-medium");
    brand.setLetterSpacing(0.3f);
    brand.setText(R.string.car_label);
    names.addView(brand);
    carName = text(38, TXT, "sans-serif-black");
    carName.setIncludeFontPadding(false);
    carName.setSingleLine(true);
    carName.setEllipsize(TextUtils.TruncateAt.END);
    names.addView(carName);
    carDetails = text(15, MUTED, "sans-serif");
    carDetails.setSingleLine(true);
    carDetails.setEllipsize(TextUtils.TruncateAt.END);
    names.addView(carDetails);
    head.addView(names, new LinearLayout.LayoutParams(0, -2, 1));
    TextView edit = chip(getString(R.string.car_edit));
    edit.setOnClickListener(v -> editCar());
    head.addView(edit);
    col.addView(head);

    FrameLayout stage = new FrameLayout(this);
    View floor = new View(this) {
      final Paint sh = new Paint(Paint.ANTI_ALIAS_FLAG);
      @Override protected void onDraw(Canvas cv) {
        float w = getWidth(), h = getHeight();
        sh.setShader(new android.graphics.RadialGradient(w / 2, h / 2, w / 2, 0xAA000000, 0x00000000, android.graphics.Shader.TileMode.CLAMP));
        cv.save();
        cv.scale(1f, h / w, w / 2, h / 2);
        cv.drawCircle(w / 2, h / 2, w / 2, sh);
        cv.restore();
      }
    };
    FrameLayout.LayoutParams fl = new FrameLayout.LayoutParams(-1, dp(46), Gravity.BOTTOM);
    fl.leftMargin = fl.rightMargin = dp(10);
    stage.addView(floor, fl);
    carImg = new ImageView(this);
    carImg.setAdjustViewBounds(true);
    carImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
    carImg.setOnLongClickListener(v -> { editCar(); return true; });
    FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
    cl.bottomMargin = dp(16);
    stage.addView(carImg, cl);
    col.addView(stage, new LinearLayout.LayoutParams(-1, 0, 1));
    showCarInfo();
    loadCarImage();

    // trip numbers
    LinearLayout stats = new LinearLayout(this);
    stats.setPadding(0, dp(6), 0, 0);
    tripKm = stat(stats, getString(R.string.trip));
    tripTime = stat(stats, getString(R.string.driving));
    tripMax = stat(stats, getString(R.string.top_speed));
    totalKm = stat(stats, getString(R.string.total));
    col.addView(stats, new LinearLayout.LayoutParams(-1, dp(92)));

    LinearLayout foot = new LinearLayout(this);
    foot.setGravity(Gravity.CENTER_VERTICAL);
    foot.setPadding(0, dp(12), 0, 0);
    tripSince = text(12, MUTED, "sans-serif");
    foot.addView(tripSince, new LinearLayout.LayoutParams(0, -2, 1));
    // CAN-bus vehicle data app of Jancar units: only shown when it is installed (see updateCanChip)
    canChip = chip(getString(R.string.vehicle_data));
    canChip.setOnClickListener(v -> open("com.can.activity", "com.can.ui.CanActivity"));
    foot.addView(canChip);
    updateCanChip();
    col.addView(foot);

    updateTrip();
    return c;
  }

  TextView canChip;

  void updateCanChip() {
    if (canChip != null) canChip.setVisibility(launchIntent("com.can.activity", "com.can.ui.CanActivity") != null ? View.VISIBLE : View.GONE);
  }

  /** Small rounded "glass" button. */
  TextView chip(String label) {
    TextView t = text(15, TXT, "sans-serif-medium");
    t.setText(label);
    t.setPadding(dp(18), dp(10), dp(18), dp(10));
    GradientDrawable cb = new GradientDrawable();
    cb.setColor(0x26FFFFFF);
    cb.setCornerRadius(dp(14));
    t.setBackground(cb);
    press(t);
    return t;
  }

  void showCarInfo() {
    android.content.SharedPreferences sp = getSharedPreferences("home", MODE_PRIVATE);
    String n = sp.getString("car_name", ""), d = sp.getString("car_details", "");
    carName.setText(n.isEmpty() ? getString(R.string.car_default_name) : n);
    carDetails.setText(n.isEmpty() && d.isEmpty() ? getString(R.string.car_default_details) : d);
  }

  /** The user's photo (files/car_photo) or the generic illustration. Decoded off the UI thread. */
  void loadCarImage() {
    final File f = new File(getFilesDir(), CAR_PHOTO);
    if (!f.isFile()) { carImg.setImageResource(R.drawable.car_generic); return; }
    new Thread(() -> {
      final Bitmap b = BitmapFactory.decodeFile(f.getPath());
      ui.post(() -> { if (b != null) carImg.setImageBitmap(b); else carImg.setImageResource(R.drawable.car_generic); });
    }).start();
  }

  /** Dialog to set the car name/details and pick or remove the photo (Edit button or long-press on the car). */
  void editCar() {
    final android.content.SharedPreferences sp = getSharedPreferences("home", MODE_PRIVATE);
    LinearLayout form = new LinearLayout(this);
    form.setOrientation(LinearLayout.VERTICAL);
    form.setPadding(dp(24), dp(8), dp(24), 0);
    final EditText name = new EditText(this), details = new EditText(this);
    name.setHint(R.string.car_name_hint);
    name.setText(sp.getString("car_name", ""));
    details.setHint(R.string.car_details_hint);
    details.setText(sp.getString("car_details", ""));
    for (EditText e : new EditText[]{name, details}) {
      e.setSingleLine(true);
      e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
      form.addView(e, new LinearLayout.LayoutParams(-1, -2));
    }
    final Runnable save = () -> {
      sp.edit().putString("car_name", name.getText().toString().trim()).putString("car_details", details.getText().toString().trim()).apply();
      showCarInfo();
    };
    final File photo = new File(getFilesDir(), CAR_PHOTO);
    AlertDialog.Builder b = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        .setTitle(R.string.car_edit_title)
        .setView(form)
        .setPositiveButton(R.string.save, (d, w) -> save.run())
        .setNegativeButton(R.string.cancel, null)
        .setNeutralButton(R.string.car_choose_photo, (d, w) -> { save.run(); pickPhoto(); });
    if (photo.isFile()) {
      TextView rm = text(15, 0xFFFDA4AF, "sans-serif-medium");
      rm.setText(R.string.car_remove_photo);
      rm.setPadding(0, dp(14), 0, dp(6));
      form.addView(rm);
      final AlertDialog[] dlg = new AlertDialog[1];
      rm.setOnClickListener(v -> { save.run(); photo.delete(); loadCarImage(); if (dlg[0] != null) dlg[0].dismiss(); });
      dlg[0] = b.create();
      dlg[0].setOnDismissListener(d -> immersive());
      dlg[0].show();
      return;
    }
    AlertDialog d = b.create();
    d.setOnDismissListener(x -> immersive());
    d.show();
  }

  void pickPhoto() {
    Intent get = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
    try { startActivityForResult(get, PICK_PHOTO); return; } catch (Exception ignored) {}
    try { startActivityForResult(new Intent(Intent.ACTION_PICK, android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI), PICK_PHOTO); return; }
    catch (Exception ignored) {}
    Toast.makeText(this, R.string.car_no_gallery, Toast.LENGTH_LONG).show();
  }

  static final int PICK_STREETS = 42;
  static final int PICK_OFFLINE_MAP = 43;
  static final int REQUEST_IMPORT_STORAGE = 44;

  void pickStreets() {
    Intent get = new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
    try { startActivityForResult(get, PICK_STREETS); }
    catch (Exception e) { Toast.makeText(this, R.string.car_no_gallery, Toast.LENGTH_LONG).show(); }
  }

  void pickOfflineMap() {
    if (android.os.Build.VERSION.SDK_INT >= 23
        && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQUEST_IMPORT_STORAGE);
      return;
    }
    showOfflineMapFiles(externalMapImportDirectory());
  }

  File externalMapImportDirectory() {
    File downloads = android.os.Environment.getExternalStoragePublicDirectory(
        android.os.Environment.DIRECTORY_DOWNLOADS);
    if (downloads.isDirectory()) return downloads;
    File externalRoot = android.os.Environment.getExternalStorageDirectory();
    return externalRoot.isDirectory() ? externalRoot : getFilesDir();
  }

  void showOfflineMapFiles(File directory) {
    File[] entries = directory.listFiles(file -> file.isDirectory() || isOfflineMapFile(file));
    if (entries == null) entries = new File[0];
    java.util.Arrays.sort(entries, (a, b) -> {
      if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
      return a.getName().compareToIgnoreCase(b.getName());
    });

    List<File> choices = new ArrayList<>();
    List<String> labels = new ArrayList<>();
    File parent = directory.getParentFile();
    if (parent != null) {
      choices.add(parent);
      labels.add("..");
    }
    for (File entry : entries) {
      choices.add(entry);
      labels.add(entry.isDirectory() ? entry.getName() + "/" : entry.getName());
    }
    if (choices.isEmpty()) labels.add(getString(R.string.offline_import_empty_folder));

    AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        .setTitle(directory.getAbsolutePath())
        .setItems(labels.toArray(new String[0]), (d, which) -> {
          if (choices.isEmpty()) return;
          File selected = choices.get(which);
          if (selected.isDirectory()) showOfflineMapFiles(selected);
          else importOfflineMap(android.net.Uri.fromFile(selected));
        })
        .setNegativeButton(R.string.cancel, null)
        .create();
    dialog.setOnDismissListener(d -> immersive());
    dialog.show();
  }

  boolean isOfflineMapFile(File file) {
    String name = file.getName().toLowerCase(Locale.ROOT);
    return file.isFile() && (name.endsWith(".sqlite") || name.endsWith(".sqlite3") || name.endsWith(".db"));
  }

  void importOfflineMap(android.net.Uri uri) {
    new Thread(() -> {
      File dir = OfflineMaps.dir(this);
      File temp = null;
      String error = null;
      OfflineMaps.Area imported = null;
      try {
        if (!dir.exists() && !dir.mkdirs()) throw new java.io.IOException("Could not create the offline map folder.");
        String id = Long.toString(System.currentTimeMillis(), 36);
        File destination = new File(dir, "area-" + id + ".sqlite");
        temp = new File(dir, "area-" + id + ".sqlite.tmp");
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(temp)) {
          if (in == null) throw new java.io.IOException("The selected file could not be opened.");
          byte[] buffer = new byte[65536];
          int n;
          while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
          out.getFD().sync();
        }
        String name = importDisplayName(uri);
        imported = OfflineMaps.inspectArchive(temp, id, name);
        if (TextUtils.isEmpty(imported.source)) imported.source = tiles().name();
        if (!temp.renameTo(destination)) throw new java.io.IOException("Could not save the imported map.");
        OfflineMaps.add(this, imported);
      } catch (Exception e) {
        error = e.getMessage();
        if (temp != null) temp.delete();
      }
      final OfflineMaps.Area result = imported;
      final String failure = error;
      ui.post(() -> {
        if (result != null) {
          reloadTiles();
          fillSettings();
          Toast.makeText(this, getString(R.string.offline_imported, result.name), Toast.LENGTH_LONG).show();
        } else {
          Toast.makeText(this, TextUtils.isEmpty(failure)
              ? getString(R.string.offline_import_failed)
              : getString(R.string.offline_import_failed_detail, failure), Toast.LENGTH_LONG).show();
        }
      });
    }).start();
  }

  String importDisplayName(android.net.Uri uri) {
    String name = null;
    try (Cursor cursor = getContentResolver().query(uri,
        new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
      if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
    } catch (Exception ignored) {}
    if (TextUtils.isEmpty(name)) name = uri.getLastPathSegment();
    if (TextUtils.isEmpty(name)) name = "Imported map";
    name = name.replace('\\', '/');
    int slash = name.lastIndexOf('/');
    if (slash >= 0) name = name.substring(slash + 1);
    if (name.toLowerCase(Locale.ROOT).endsWith(".sqlite")) name = name.substring(0, name.length() - 7);
    else if (name.toLowerCase(Locale.ROOT).endsWith(".db")) name = name.substring(0, name.length() - 3);
    return TextUtils.isEmpty(name) ? "Imported map" : name;
  }

  /** Copies the picked file to files/streets.bin if it is a valid street file, then reloads it. */
  void importStreets(final android.net.Uri uri) {
    new Thread(() -> {
      File tmp = new File(getFilesDir(), Streets.FILE + ".tmp");
      boolean ok = false;
      try (InputStream in = getContentResolver().openInputStream(uri); FileOutputStream out = new FileOutputStream(tmp)) {
        byte[] buf = new byte[65536];
        int n, total = 0;
        while ((n = in.read(buf)) > 0) {
          if (total == 0 && (n < 4 || buf[0] != 'K' || buf[1] != 'C' || buf[2] != 'R' || buf[3] != '1')) break;
          out.write(buf, 0, n);
          total += n;
        }
        ok = total > 0;
      } catch (Exception ignored) {}
      Streets fresh = null;
      if (ok && tmp.renameTo(new File(getFilesDir(), Streets.FILE))) {
        fresh = new Streets();
        fresh.load(this);
      } else tmp.delete();
      final Streets loaded = fresh != null && fresh.ready ? fresh : null;
      ui.post(() -> {
        Toast.makeText(this, loaded != null ? R.string.streets_imported : R.string.streets_invalid, Toast.LENGTH_LONG).show();
        if (loaded != null) { streets = loaded; offlineShown = null; maybeStreet(); }
      });
    }).start();
  }

  @Override protected void onActivityResult(int req, int res, Intent data) {
    super.onActivityResult(req, res, data);
    if (res != RESULT_OK || data == null || data.getData() == null) return;
    if (req == PICK_STREETS) { importStreets(data.getData()); return; }
    if (req == PICK_OFFLINE_MAP) { importOfflineMap(data.getData()); return; }
    if (req != PICK_PHOTO) return;
    final android.net.Uri uri = data.getData();
    new Thread(() -> {
      final boolean ok = saveCarPhoto(uri);
      ui.post(() -> { if (ok) loadCarImage(); else Toast.makeText(this, R.string.car_photo_error, Toast.LENGTH_LONG).show(); });
    }).start();
  }

  /** Copies the picked image to files/car_photo: at most 1200 px, EXIF rotation applied, PNG if it has transparency. */
  boolean saveCarPhoto(android.net.Uri uri) {
    try {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      try (InputStream in = getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
      if (o.outWidth <= 0 || o.outHeight <= 0) return false;
      int sample = 1;
      while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= 1200) sample *= 2;
      BitmapFactory.Options o2 = new BitmapFactory.Options();
      o2.inSampleSize = sample;
      Bitmap b;
      try (InputStream in = getContentResolver().openInputStream(uri)) { b = BitmapFactory.decodeStream(in, null, o2); }
      if (b == null) return false;
      int rot = 0;
      try (InputStream in = getContentResolver().openInputStream(uri)) {
        int or = new android.media.ExifInterface(in).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1);
        rot = or == 6 ? 90 : or == 3 ? 180 : or == 8 ? 270 : 0;
      } catch (Exception ignored) {}
      float sc = Math.min(1f, 1200f / Math.max(b.getWidth(), b.getHeight()));
      if (rot != 0 || sc < 1f) {
        android.graphics.Matrix m = new android.graphics.Matrix();
        m.postScale(sc, sc);
        m.postRotate(rot);
        b = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
      }
      File tmp = new File(getFilesDir(), CAR_PHOTO + ".tmp");
      try (FileOutputStream out = new FileOutputStream(tmp)) {
        if (b.hasAlpha()) b.compress(Bitmap.CompressFormat.PNG, 100, out);
        else b.compress(Bitmap.CompressFormat.JPEG, 90, out);
      }
      return tmp.renameTo(new File(getFilesDir(), CAR_PHOTO));
    } catch (Exception | OutOfMemoryError e) { return false; }
  }

  TextView stat(LinearLayout row, String label) {
    LinearLayout b = new LinearLayout(this);
    b.setOrientation(LinearLayout.VERTICAL);
    b.setGravity(Gravity.CENTER);
    GradientDrawable g = new GradientDrawable();
    g.setColor(0x1AFFFFFF);
    g.setStroke(1, LINE);
    g.setCornerRadius(dp(18));
    b.setBackground(g);
    TextView v = text(24, TXT, "sans-serif-medium");
    v.setGravity(Gravity.CENTER);
    v.setSingleLine(true);
    b.addView(v);
    TextView l = text(11, MUTED, "sans-serif-medium");
    l.setLetterSpacing(0.12f);
    l.setText(label);
    l.setGravity(Gravity.CENTER);
    l.setPadding(0, dp(2), 0, 0);
    b.addView(l);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1);
    if (row.getChildCount() > 0) lp.leftMargin = dp(10);
    row.addView(b, lp);
    return v;
  }

  // ---------- trip (GPS): ends after 20 min stopped ----------

  float tripM, totalM, tripMaxKmh;
  long tripMs, tripStart, tripLastAt;
  boolean tripLoaded;

  void loadTrip() {
    if (tripLoaded) return;
    tripLoaded = true;
    android.content.SharedPreferences sp = getSharedPreferences("home", MODE_PRIVATE);
    tripM = sp.getFloat("trip_m", 0);
    totalM = sp.getFloat("total_m", 0);
    tripMaxKmh = sp.getFloat("trip_max", 0);
    tripMs = sp.getLong("trip_ms", 0);
    tripStart = sp.getLong("trip_start", 0);
    tripLastAt = sp.getLong("trip_last", 0);
  }

  void saveTrip() {
    getSharedPreferences("home", MODE_PRIVATE).edit()
        .putFloat("trip_m", tripM).putFloat("total_m", totalM).putFloat("trip_max", tripMaxKmh)
        .putLong("trip_ms", tripMs).putLong("trip_start", tripStart).putLong("trip_last", tripLastAt).apply();
  }

  /** Distance driven between two GPS fixes (already filtered: >= 8 m). */
  void addTrip(float meters, float secs, int kmh) {
    loadTrip();
    long now = System.currentTimeMillis();
    if (tripLastAt == 0 || now - tripLastAt > 20 * 60_000L) { tripM = 0; tripMs = 0; tripMaxKmh = 0; tripStart = now; }
    tripLastAt = now;
    if (meters < 400) { tripM += meters; totalM += meters; }
    if (secs > 0 && secs < 15) tripMs += (long) (secs * 1000);
    if (kmh > tripMaxKmh && kmh < 220) tripMaxKmh = kmh;
    if (page == 1) updateTrip();
  }

  void updateTrip() {
    if (tripKm == null) return;
    loadTrip();
    boolean old = tripLastAt == 0 || System.currentTimeMillis() - tripLastAt > 20 * 60_000L || tripM < 100;
    setIfChanged(tripKm, distance(old ? 0 : tripM, false));
    long min = old ? 0 : tripMs / 60_000;
    setIfChanged(tripTime, min >= 60 ? (min / 60) + "h" + String.format(Locale.US, "%02d", min % 60) : min + " min");
    setIfChanged(tripMax, (old ? 0 : Math.round(mph ? tripMaxKmh / KM_PER_MI : tripMaxKmh)) + " " + speedUnitLabel());
    setIfChanged(totalKm, distance(totalM, true));
    setIfChanged(tripSince, old ? getString(R.string.trip_none)
        : getString(R.string.trip_since, DateFormat.getTimeFormat(this).format(new Date(tripStart))));
  }

  // ---------- units: km/h + km or mph + miles ----------

  static final float KM_PER_MI = 1.609344f;
  boolean mph;
  float lastMps = -1;
  TextView speedUnit;

  String speedUnitLabel() { return mph ? "mph" : "km/h"; }

  /** Distance in the chosen unit: one decimal below 10 (100 for the odometer-like total), whole numbers above. */
  String distance(float meters, boolean total) {
    float v = meters / 1000f / (mph ? KM_PER_MI : 1f);
    String u = mph ? " mi" : " km";
    Locale loc = Locale.getDefault();
    return v < (total ? 100 : 10) ? String.format(loc, "%.1f", v) + u : String.format(loc, "%,d", Math.round(v)) + u;
  }

  void showSpeed() {
    if (lastMps < 0) return;
    int v = Math.round(lastMps * (mph ? 2.2369363f : 3.6f));
    setIfChanged(speedNum, String.valueOf(v < 2 ? 0 : v));
  }

  void setMph(boolean on) {
    if (on == mph) return;
    mph = on;
    getSharedPreferences("home", MODE_PRIVATE).edit().putBoolean("mph", on).apply();
    speedUnit.setText(speedUnitLabel());
    showSpeed();
    updateTrip();
  }

  FrameLayout mapBox;
  View speedBox, recenterBtn, gearBtn, streetBar, dotsBar;
  int mapOffsetY;

  View buildMap() {
    FrameLayout box = new FrameLayout(this);
    mapBox = box;
    clip(box, dp(26));
    map = new MapView(this);
    dark = isNight();
    map.setTileSource(tiles());
    applyNight();
    map.setMultiTouchControls(true);
    map.setTilesScaledToDpi(false);
    map.getZoomController().setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER);
    map.setMinZoomLevel(4.0);
    map.setMaxZoomLevel(19.0);
    // no position yet: whole-world view until the first GPS fix (or the saved position) zooms in
    map.getController().setZoom(4.0);
    map.getController().setCenter(new GeoPoint(20.0, 0.0));
    me = new Me();
    // the car sits in the lower third of the map to show more of the road ahead
    map.addOnFirstLayoutListener((v, l, t, r, b) -> { mapOffsetY = (b - t) / 5; if (areaBox == null) map.setMapCenterOffset(0, mapOffsetY); });
    map.getOverlays().add(me);
    map.setOnTouchListener((v, e) -> { if (e.getActionMasked() == MotionEvent.ACTION_MOVE) following = false; return false; });
    box.addView(map, new FrameLayout.LayoutParams(-1, -1));

    // map data attribution (required by the OpenStreetMap license)
    TextView attr = text(10, 0xCCFFFFFF, "sans-serif");
    attr.setText(R.string.osm_attribution);
    attr.setPadding(dp(8), dp(3), dp(8), dp(3));
    GradientDrawable ab = new GradientDrawable();
    ab.setColor(0x80000000);
    ab.setCornerRadius(dp(8));
    attr.setBackground(ab);
    FrameLayout.LayoutParams al = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
    al.setMargins(dp(14), dp(14), 0, 0);
    box.addView(attr, al);

    // offline map download in progress (tap to cancel)
    dlChip = text(13, TXT, "sans-serif-medium");
    dlChip.setPadding(dp(12), dp(6), dp(12), dp(6));
    GradientDrawable dcb = new GradientDrawable();
    dcb.setColor(0xE6111827);
    dcb.setCornerRadius(dp(10));
    dlChip.setBackground(dcb);
    dlChip.setVisibility(View.GONE);
    dlChip.setOnClickListener(v -> confirmCancelDownload());
    FrameLayout.LayoutParams dcl = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
    dcl.setMargins(dp(14), dp(44), 0, 0);
    box.addView(dlChip, dcl);

    // speed in the corner
    LinearLayout sp = new LinearLayout(this);
    sp.setOrientation(LinearLayout.VERTICAL);
    sp.setGravity(Gravity.CENTER);
    GradientDrawable sb = new GradientDrawable();
    sb.setShape(GradientDrawable.OVAL);
    sb.setColor(0xF2111827);
    sb.setStroke(dp(5), ACCENT);
    sp.setBackground(sb);
    sp.setElevation(dp(6));
    speedNum = text(34, TXT, "sans-serif-medium");
    speedNum.setIncludeFontPadding(false);
    speedNum.setGravity(Gravity.CENTER);
    speedNum.setText("--");
    sp.addView(speedNum, new LinearLayout.LayoutParams(-2, -2));
    speedUnit = text(12, MUTED, "sans-serif");
    speedUnit.setText(speedUnitLabel());
    sp.addView(speedUnit, new LinearLayout.LayoutParams(-2, -2));
    FrameLayout.LayoutParams spl = new FrameLayout.LayoutParams(dp(100), dp(100), Gravity.TOP | Gravity.END);
    spl.setMargins(0, dp(16), dp(16), 0);
    box.addView(sp, spl);
    speedBox = sp;

    // re-center on the car
    ImageView rc = new ImageView(this);
    rc.setImageDrawable(new Target());
    rc.setPadding(dp(14), dp(14), dp(14), dp(14));
    GradientDrawable rb = new GradientDrawable();
    rb.setShape(GradientDrawable.OVAL);
    rb.setColor(0xF2FFFFFF);
    rc.setBackground(rb);
    rc.setElevation(dp(4));
    rc.setOnClickListener(v -> {
      following = true;
      map.getController().setZoom(16.5);
      if (lastLoc != null) map.getController().animateTo(new GeoPoint(lastLoc));
      if (headingOk) rotateMap(-heading);
    });
    press(rc);
    FrameLayout.LayoutParams rcl = new FrameLayout.LayoutParams(dp(54), dp(54), Gravity.BOTTOM | Gravity.END);
    rcl.setMargins(0, 0, dp(18), dp(104));
    box.addView(rc, rcl);
    recenterBtn = rc;

    // settings: units, offline maps, street file
    ImageView gear = new ImageView(this);
    gear.setImageDrawable(new Gear());
    gear.setPadding(dp(14), dp(14), dp(14), dp(14));
    GradientDrawable gb0 = new GradientDrawable();
    gb0.setShape(GradientDrawable.OVAL);
    gb0.setColor(0xF2FFFFFF);
    gear.setBackground(gb0);
    gear.setElevation(dp(4));
    gear.setContentDescription(getString(R.string.settings));
    gear.setOnClickListener(v -> openSettings());
    press(gear);
    FrameLayout.LayoutParams gl = new FrameLayout.LayoutParams(dp(54), dp(54), Gravity.BOTTOM | Gravity.END);
    gl.setMargins(0, 0, dp(18), dp(170));
    box.addView(gear, gl);
    gearBtn = gear;

    // bottom bar: current street + "Where to?"
    LinearLayout bar = new LinearLayout(this);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setPadding(dp(22), 0, dp(10), 0);
    GradientDrawable bb = new GradientDrawable();
    bb.setColor(0xF7FFFFFF);
    bb.setCornerRadius(dp(22));
    bar.setBackground(bb);
    bar.setElevation(dp(6));
    LinearLayout st = new LinearLayout(this);
    st.setOrientation(LinearLayout.VERTICAL);
    TextView sl = text(11, 0xFF64748B, "sans-serif-medium");
    sl.setLetterSpacing(0.12f);
    sl.setText(R.string.you_are_on);
    streetLabel = sl;
    st.addView(sl);
    street = text(19, 0xFF0F172A, "sans-serif-medium");
    street.setSingleLine(true);
    street.setEllipsize(TextUtils.TruncateAt.END);
    street.setText(R.string.searching_gps);
    st.addView(street);
    // long-press: import an offline street file (streets.bin, see tools/build-streets.py)
    st.setOnLongClickListener(v -> { pickStreets(); return true; });
    bar.addView(st, new LinearLayout.LayoutParams(0, -2, 1));
    TextView go = text(17, Color.WHITE, "sans-serif-medium");
    go.setText(R.string.where_to);
    go.setGravity(Gravity.CENTER);
    go.setPadding(dp(22), 0, dp(22), 0);
    GradientDrawable gb = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFFFF4D6D, 0xFFE11D48});
    gb.setCornerRadius(dp(16));
    go.setBackground(gb);
    go.setOnClickListener(v -> { if (!open("com.waze", null)) open("com.google.android.apps.maps", null); });
    press(go);
    bar.addView(go, new LinearLayout.LayoutParams(-2, dp(52)));
    FrameLayout.LayoutParams bl = new FrameLayout.LayoutParams(-1, dp(76), Gravity.BOTTOM);
    bl.setMargins(dp(14), 0, dp(14), dp(14));
    box.addView(bar, bl);
    streetBar = bar;
    return box;
  }

  View buildMedia() {
    FrameLayout c = new FrameLayout(this);
    clip(c, hud(16));
    c.setBackground(panelDrawable(hud(16)));
    mBg = new ImageView(this);
    mBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
    mBg.setVisibility(View.GONE);
    c.addView(mBg, new FrameLayout.LayoutParams(-1, -1));
    c.setOnClickListener(v -> openPlayer());

    LinearLayout col = new LinearLayout(this);
    col.setOrientation(LinearLayout.VERTICAL);
    col.setGravity(Gravity.CENTER_HORIZONTAL);
    col.setPadding(hud(16), hud(16), hud(16), hud(14));
    c.addView(col, new FrameLayout.LayoutParams(-1, -1));
    mCol = col;

    mArt = new ImageView(this);
    mArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
    GradientDrawable ab = new GradientDrawable(
        GradientDrawable.Orientation.TL_BR, new int[]{0xFF272E38, 0xFF191E26});
    ab.setCornerRadius(hud(16));
    ab.setStroke(hud(1), 0xFF2A3442);
    mArt.setBackground(ab);
    clip(mArt, hud(16));
    mArt.setElevation(hud(4));
    LinearLayout artRow = new LinearLayout(this);
    artRow.setGravity(Gravity.CENTER_VERTICAL);
    AudioWaveformView leftWave = new AudioWaveformView(this);
    AudioWaveformView rightWave = new AudioWaveformView(this);
    leftWave.setAlpha(0.35f);
    rightWave.setAlpha(0.35f);
    artRow.addView(leftWave, new LinearLayout.LayoutParams(0, -1, 1));
    artRow.addView(mArt, new LinearLayout.LayoutParams(hud(136), hud(136)));
    artRow.addView(rightWave, new LinearLayout.LayoutParams(0, -1, 1));
    col.addView(artRow, new LinearLayout.LayoutParams(-1, hud(136)));
    mArtRow = artRow;

    mApp = dashboardText(9, 0xFF8B9BB0, "sans-serif-bold");
    mApp.setLetterSpacing(0.14f);
    mApp.setPadding(0, hud(8), 0, hud(2));
    mApp.setGravity(Gravity.CENTER);
    col.addView(mApp, new LinearLayout.LayoutParams(-1, -2));
    mTitle = dashboardText(17, TXT, "sans-serif-black");
    mTitle.setSingleLine(true);
    mTitle.setEllipsize(TextUtils.TruncateAt.END);
    mTitle.setGravity(Gravity.CENTER);
    col.addView(mTitle, new LinearLayout.LayoutParams(-1, -2));
    mArtist = dashboardText(11, 0xFF8B9BB0, "sans-serif");
    mArtist.setSingleLine(true);
    mArtist.setEllipsize(TextUtils.TruncateAt.END);
    mArtist.setGravity(Gravity.CENTER);
    col.addView(mArtist, new LinearLayout.LayoutParams(-1, -2));

    mBarBox = new FrameLayout(this);
    GradientDrawable track = new GradientDrawable();
    track.setColor(0xFF232B36);
    track.setCornerRadius(hud(3));
    mBarBox.setBackground(track);
    mBarBox.setClipChildren(false);
    mBarBox.setClipToPadding(false);
    mBar = new View(this);
    GradientDrawable fill = new GradientDrawable();
    fill.setColor(0xFFE62434);
    fill.setCornerRadius(hud(3));
    mBar.setBackground(fill);
    mBar.setPivotX(0);
    mBar.setScaleX(0);
    mBarBox.addView(mBar, new FrameLayout.LayoutParams(-1, -1));
    mProgressHandle = new ProgressHandleView(this);
    FrameLayout.LayoutParams handleParams = new FrameLayout.LayoutParams(hud(8), hud(8), Gravity.START | Gravity.CENTER_VERTICAL);
    mBarBox.addView(mProgressHandle, handleParams);
    mBarBox.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> updateProgressHandle());
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, hud(3));
    bp.topMargin = hud(8);
    col.addView(mBarBox, bp);
    LinearLayout times = new LinearLayout(this);
    mPos = dashboardText(10, MUTED, "sans-serif-medium");
    mDur = dashboardText(10, MUTED, "sans-serif-medium");
    mDur.setGravity(Gravity.END);
    times.addView(mPos, new LinearLayout.LayoutParams(0, -2, 1));
    times.addView(mDur, new LinearLayout.LayoutParams(0, -2, 1));
    LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, -2);
    tp.topMargin = hud(4);
    tp.bottomMargin = hud(2);
    col.addView(times, tp);
    mTimes = times;

    LinearLayout ctrls = new LinearLayout(this);
    ctrls.setGravity(Gravity.CENTER);
    bPrev = new Btn(this, Btn.PREV, false);
    bPlay = new Btn(this, Btn.PLAY, true);
    bNext = new Btn(this, Btn.NEXT, false);
    ctrls.addView(bPrev, new LinearLayout.LayoutParams(hud(42), hud(42)));
    LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(hud(54), hud(54));
    pp.leftMargin = hud(18);
    pp.rightMargin = hud(18);
    ctrls.addView(bPlay, pp);
    ctrls.addView(bNext, new LinearLayout.LayoutParams(hud(42), hud(42)));
    col.addView(ctrls);

    LinearLayout visor = new LinearLayout(this);
    visor.setGravity(Gravity.CENTER_VERTICAL);
    visor.setPadding(hud(9), 0, hud(9), 0);
    visor.setBackgroundResource(R.drawable.bg_dock_module);
    visor.setClickable(true);
    visor.setFocusable(true);
    LinearLayout.LayoutParams visorParams = new LinearLayout.LayoutParams(-1, hud(32));
    visorParams.topMargin = hud(8);

    visorDot = new View(this);
    visor.addView(visorDot, new LinearLayout.LayoutParams(hud(6), hud(6)));
    TextView visorLabel = dashboardText(9.5f, TXT, "sans-serif-bold");
    visorLabel.setText("VISOR");
    LinearLayout.LayoutParams visorLabelParams = new LinearLayout.LayoutParams(-2, -2);
    visorLabelParams.leftMargin = hud(6);
    visor.addView(visorLabel, visorLabelParams);
    TextView separator = dashboardText(9.5f, 0xFFE62434, "sans-serif-bold");
    separator.setText("//");
    LinearLayout.LayoutParams separatorParams = new LinearLayout.LayoutParams(-2, -2);
    separatorParams.leftMargin = hud(7);
    separatorParams.rightMargin = hud(7);
    visor.addView(separator, separatorParams);
    visorStatus = dashboardText(9.5f, TXT, "sans-serif-bold");
    visor.addView(visorStatus, new LinearLayout.LayoutParams(-2, -2));
    visor.setOnClickListener(v -> toggleManualNightMode());
    press(visor);
    col.addView(visor, visorParams);
    updateVisorThemeUi();

    bPrev.setOnClickListener(v -> { if (ctl != null) ctl.getTransportControls().skipToPrevious(); else systemKey(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS); });
    bNext.setOnClickListener(v -> { if (ctl != null) ctl.getTransportControls().skipToNext(); else systemKey(android.view.KeyEvent.KEYCODE_MEDIA_NEXT); });
    bPlay.setOnClickListener(v -> {
      if (ctl == null) {
        if (twTitle != null || btAudio()) {
          twPlaying = !twPlaying;
          showMedia();
          systemKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE);
        } else {
          resumeLast();
        }
        return;
      }
      PlaybackState s = ctl.getPlaybackState();
      if (s != null && s.getState() == PlaybackState.STATE_PLAYING) ctl.getTransportControls().pause();
      else ctl.getTransportControls().play();
    });
    showMedia();
    return c;
  }

  // ---------- shortcuts (sidebar) ----------

  /** Parsed shortcuts {label, package, activity}; cached, reset when they change or apps are (un)installed. */
  String[][] favsCache;

  String[][] loadFavs() {
    if (favsCache != null) return favsCache;
    String raw = getSharedPreferences("home", MODE_PRIVATE).getString("favs2", null);
    String[][] out = new String[SLOTS][];
    if (raw == null) {
      // never customized: first installed candidate of each slot (not saved, so apps installed later show up)
      for (int i = 0; i < SLOTS; i++)
        for (String[] c : DEFAULTS[i])
          if (launchIntent(c[0], c[1]) != null) { out[i] = new String[]{pmLabel(c[0]), c[0], c[1]}; break; }
      return favsCache = out;
    }
    String[] lines = raw.split("\n", -1);
    for (int i = 0; i < SLOTS && i < lines.length; i++) {
      String[] f = lines[i].split("\\|", -1);
      if (f.length == 3 && !f[1].isEmpty()) out[i] = new String[]{f[0], f[1], f[2].isEmpty() ? null : f[2]};
    }
    return favsCache = out;
  }

  void saveFav(int slot, String[] fav) {
    String[][] favs = loadFavs();
    favs[slot] = fav;
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < SLOTS; i++) {
      if (i > 0) sb.append('\n');
      String[] f = favs[i];
      if (f != null) sb.append(f[0].replace("|", " ")).append('|').append(f[1]).append('|').append(f[2] == null ? "" : f[2]);
    }
    getSharedPreferences("home", MODE_PRIVATE).edit().putString("favs2", sb.toString()).apply();
    favsCache = null;
    fillApps();
  }

  void fillApps() {
    if (dockApps == null) return;
    dockApps.removeAllViews();
    String[][] favs = loadFavs();
    for (int s = 0; s < SLOTS; s++) {
      final int slot = s;
      String[] f = favs[s];
      Intent i = f == null ? null : launchIntent(f[1], f[2]);
      Drawable ic = null;
      if (i != null) try { ic = getPackageManager().getActivityIcon(i); } catch (Exception e) { ic = null; }
      final String pkg = f == null ? null : f[1], act = f == null ? null : f[2];
      final boolean empty = ic == null;
      ImageView v = new ImageView(this);
      v.setImageDrawable(empty ? new Plus() : ic);
      v.setPadding(dp(8), dp(8), dp(8), dp(8));
      LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(80), dp(80));
      lp.topMargin = dp(6);
      dockApps.addView(v, lp);
      if (empty) v.setAlpha(0.6f);
      v.setOnClickListener(x -> { if (empty) openDrawer(slot); else open(pkg, act); });
      v.setOnLongClickListener(x -> { openDrawer(slot); return true; });
      press(v);
    }
  }

  // ---------- app drawer ----------

  /** `slot` >= 0: picking the app for that shortcut; -1: just launching apps. */
  void openDrawer(int slot) {
    if (drawer != null) return;
    PackageManager pm = getPackageManager();
    List<ResolveInfo> all = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
    final List<ResolveInfo> apps = new ArrayList<>();
    for (ResolveInfo r : all) if (!r.activityInfo.packageName.equals(getPackageName())) apps.add(r);
    final List<String> names = new ArrayList<>();
    for (ResolveInfo r : apps) names.add(String.valueOf(r.loadLabel(pm)));
    final List<Integer> idx = new ArrayList<>();
    for (int i = 0; i < apps.size(); i++) idx.add(i);
    Collections.sort(idx, (a, b) -> names.get(a).compareToIgnoreCase(names.get(b)));

    drawer = new FrameLayout(this);
    drawer.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xFF1E1B4B, 0xFF3B0D4F, 0xFF4A0E2E}));
    drawer.setOnClickListener(v -> closeDrawer());
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(dp(36), dp(24), dp(36), dp(16));
    drawer.addView(box, new FrameLayout.LayoutParams(-1, -1));
    LinearLayout head = new LinearLayout(this);
    head.setGravity(Gravity.CENTER_VERTICAL);
    TextView h = text(26, TXT, "sans-serif-light");
    h.setText(slot < 0 ? R.string.all_apps : R.string.choose_shortcut_app);
    head.addView(h, new LinearLayout.LayoutParams(0, -2, 1));
    if (slot >= 0 && loadFavs()[slot] != null) {
      TextView rm = text(17, 0xFFFDA4AF, "sans-serif-medium");
      rm.setText(R.string.remove_shortcut);
      rm.setPadding(dp(20), dp(10), dp(20), dp(10));
      rm.setOnClickListener(v -> { closeDrawer(); saveFav(slot, null); });
      head.addView(rm);
    }
    TextView close = text(17, TXT, "sans-serif-medium");
    close.setText(R.string.close);
    close.setPadding(dp(20), dp(10), dp(4), dp(10));
    close.setOnClickListener(v -> closeDrawer());
    head.addView(close);
    box.addView(head);

    GridView gv = new GridView(this);
    gv.setNumColumns(7);
    gv.setVerticalSpacing(dp(6));
    gv.setHorizontalSpacing(dp(6));
    gv.setSelector(new GradientDrawable());
    gv.setPadding(0, dp(16), 0, 0);
    gv.setClipToPadding(false);
    gv.setAdapter(new BaseAdapter() {
      @Override public int getCount() { return idx.size(); }
      @Override public Object getItem(int p) { return apps.get(idx.get(p)); }
      @Override public long getItemId(int p) { return p; }
      @Override public View getView(int p, View cv, ViewGroup parent) {
        LinearLayout t;
        if (cv == null) {
          t = new LinearLayout(Home.this);
          t.setOrientation(LinearLayout.VERTICAL);
          t.setGravity(Gravity.CENTER);
          t.setPadding(dp(4), dp(10), dp(4), dp(8));
          GradientDrawable pr = new GradientDrawable();
          pr.setColor(0x1FFFFFFF);
          pr.setCornerRadius(dp(20));
          StateListDrawable st = new StateListDrawable();
          st.addState(new int[]{android.R.attr.state_pressed}, pr);
          t.setBackground(st);
          t.addView(new ImageView(Home.this), new LinearLayout.LayoutParams(dp(64), dp(64)));
          TextView l = text(15, TXT, "sans-serif");
          l.setGravity(Gravity.CENTER);
          l.setSingleLine(true);
          l.setEllipsize(TextUtils.TruncateAt.END);
          l.setPadding(0, dp(8), 0, 0);
          t.addView(l, new LinearLayout.LayoutParams(-1, -2));
        } else t = (LinearLayout) cv;
        ResolveInfo r = apps.get(idx.get(p));
        ((ImageView) t.getChildAt(0)).setImageDrawable(r.loadIcon(getPackageManager()));
        ((TextView) t.getChildAt(1)).setText(names.get(idx.get(p)));
        return t;
      }
    });
    gv.setOnItemClickListener((a, v, p, id) -> {
      ResolveInfo r = apps.get(idx.get(p));
      closeDrawer();
      if (slot >= 0) { saveFav(slot, new String[]{names.get(idx.get(p)), r.activityInfo.packageName, r.activityInfo.name}); return; }
      start(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(r.activityInfo.packageName, r.activityInfo.name));
    });
    box.addView(gv, new LinearLayout.LayoutParams(-1, 0, 1));
    drawer.setAlpha(0f);
    root.addView(drawer, new FrameLayout.LayoutParams(-1, -1));
    drawer.animate().alpha(1f).setDuration(120).start();
  }

  void closeDrawer() {
    if (drawer == null) return;
    root.removeView(drawer);
    drawer = null;
  }

  // ---------- settings ----------

  AlertDialog settingsDlg;
  LinearLayout settingsBody;

  /** Settings dialog (gear button on the map). */
  void openSettings() {
    android.widget.ScrollView sv = new android.widget.ScrollView(this);
    settingsBody = new LinearLayout(this);
    settingsBody.setOrientation(LinearLayout.VERTICAL);
    settingsBody.setPadding(dp(24), dp(4), dp(24), dp(8));
    sv.addView(settingsBody);
    settingsDlg = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        .setTitle(R.string.settings)
        .setView(sv)
        .setPositiveButton(R.string.close, null)
        .create();
    settingsDlg.setOnDismissListener(d -> { settingsDlg = null; settingsBody = null; immersive(); });
    fillSettings();
    settingsDlg.show();
  }

  /** (Re)draws the settings content, so a change shows up right away. */
  void fillSettings() {
    LinearLayout col = settingsBody;
    if (col == null) return;
    col.removeAllViews();

    settingsHead(col, R.string.settings_units);
    LinearLayout units = new LinearLayout(this);
    TextView km = choice(getString(R.string.units_metric), !mph), mi = choice(getString(R.string.units_imperial), mph);
    km.setOnClickListener(v -> { setMph(false); fillSettings(); });
    mi.setOnClickListener(v -> { setMph(true); fillSettings(); });
    units.addView(km);
    LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(-2, -2);
    ml.leftMargin = dp(10);
    units.addView(mi, ml);
    col.addView(units);

    settingsHead(col, R.string.settings_panel);
    LinearLayout panel = new LinearLayout(this);
    int[] labels = {R.string.panel_auto, R.string.panel_medium, R.string.panel_small, R.string.panel_hidden};
    for (int i = 0; i < PANEL_CHOICES.length; i++) {
      final int v = PANEL_CHOICES[i];
      TextView t = choice(getString(labels[i]), panelSize == v);
      t.setOnClickListener(x -> { setPanelSize(v); fillSettings(); });
      LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-2, -2);
      if (i > 0) pl.leftMargin = dp(10);
      panel.addView(t, pl);
    }
    col.addView(panel);

    settingsHead(col, R.string.settings_offline_maps);
    java.util.List<OfflineMaps.Area> areas = OfflineMaps.load(this);
    if (areas.isEmpty() && dlArea == null) {
      TextView none = text(14, MUTED, "sans-serif");
      none.setText(R.string.offline_none);
      col.addView(none);
    }
    for (final OfflineMaps.Area a : areas) {
      LinearLayout row = new LinearLayout(this);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setPadding(0, dp(4), 0, dp(4));
      LinearLayout t = new LinearLayout(this);
      t.setOrientation(LinearLayout.VERTICAL);
      TextView n = text(16, TXT, "sans-serif-medium");
      n.setText(a.name);
      n.setSingleLine(true);
      n.setEllipsize(TextUtils.TruncateAt.END);
      t.addView(n);
      TextView d = text(13, MUTED, "sans-serif");
      d.setText(getString(R.string.offline_area_info, android.text.format.Formatter.formatShortFileSize(this, a.file(this).length()),
          detailName(a.maxZoom), a.source.equals(tiles().name()) ? "" : " · " + getString(R.string.offline_other_server)));
      t.addView(d);
      row.addView(t, new LinearLayout.LayoutParams(0, -2, 1));
      TextView show = text(15, TXT, "sans-serif-medium");
      show.setText(R.string.offline_show);
      show.setPadding(dp(14), dp(10), dp(14), dp(10));
      show.setOnClickListener(v -> {
        if (settingsDlg != null) settingsDlg.dismiss();
        following = false;
        map.zoomToBoundingBox(new BoundingBox(a.north, a.east, a.south, a.west), true, dp(30));
      });
      row.addView(show);
      TextView rm = text(15, 0xFFFDA4AF, "sans-serif-medium");
      rm.setText(R.string.offline_delete);
      rm.setPadding(dp(14), dp(10), 0, dp(10));
      rm.setOnClickListener(v -> new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
          .setMessage(getString(R.string.offline_delete_confirm, a.name))
          .setPositiveButton(R.string.offline_delete, (x, w) -> { OfflineMaps.remove(this, a); reloadTiles(); fillSettings(); })
          .setNegativeButton(R.string.cancel, null).show());
      row.addView(rm);
      col.addView(row);
    }
    if (dlArea != null) {
      TextView p = text(14, TXT, "sans-serif");
      p.setText(dlChip.getText());
      col.addView(p);
    } else {
      LinearLayout actions = new LinearLayout(this);
      actions.setGravity(Gravity.CENTER_VERTICAL);
      TextView add = chip(getString(R.string.offline_choose_area));
      add.setOnClickListener(v -> { if (settingsDlg != null) settingsDlg.dismiss(); startAreaPicker(); });
      actions.addView(add);
      TextView importMap = chip(getString(R.string.offline_import_button));
      importMap.setOnClickListener(v -> {
        if (settingsDlg != null) settingsDlg.dismiss();
        pickOfflineMap();
      });
      LinearLayout.LayoutParams importParams = new LinearLayout.LayoutParams(-2, -2);
      importParams.leftMargin = dp(10);
      actions.addView(importMap, importParams);
      LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(-2, -2);
      actionsParams.topMargin = dp(10);
      col.addView(actions, actionsParams);
    }

    settingsHead(col, R.string.settings_server);
    TextView srv = text(14, TXT, "sans-serif");
    srv.setText(tileUrl().isEmpty() ? getString(R.string.server_osm) : tileUrl());
    col.addView(srv);
    TextView sh0 = text(13, MUTED, "sans-serif");
    sh0.setText(R.string.server_hint);
    sh0.setPadding(0, dp(4), 0, 0);
    col.addView(sh0);
    TextView chg = chip(getString(R.string.server_change));
    chg.setOnClickListener(v -> editServer());
    LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
    cl.topMargin = dp(10);
    col.addView(chg, cl);

    settingsHead(col, R.string.settings_streets);
    TextView sh = text(14, MUTED, "sans-serif");
    sh.setText(R.string.settings_streets_hint);
    col.addView(sh);
    TextView imp = chip(getString(R.string.settings_streets_import));
    imp.setOnClickListener(v -> { if (settingsDlg != null) settingsDlg.dismiss(); pickStreets(); });
    LinearLayout.LayoutParams il = new LinearLayout.LayoutParams(-2, -2);
    il.topMargin = dp(10);
    col.addView(imp, il);
  }

  /** Tile server URL template (empty = OpenStreetMap). */
  void editServer() {
    final EditText e = new EditText(this);
    e.setSingleLine(true);
    e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    e.setHint("https://tile.example.com/{z}/{x}/{y}.png");
    e.setText(tileUrl());
    FrameLayout f = new FrameLayout(this);
    f.setPadding(dp(24), dp(8), dp(24), 0);
    f.addView(e);
    AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        .setTitle(R.string.server_title)
        .setMessage(R.string.server_help)
        .setView(f)
        .setPositiveButton(R.string.save, (x, w) -> {
          String u = e.getText().toString().trim();
          if (!u.isEmpty() && (!u.matches("(?i)https?://.+") || !u.contains("{z}") || !u.contains("{x}") || !u.contains("{y}"))) {
            Toast.makeText(this, R.string.server_invalid, Toast.LENGTH_LONG).show();
            return;
          }
          getSharedPreferences("home", MODE_PRIVATE).edit().putString("tile_url", u).apply();
          reloadTiles();
          fillSettings();
        })
        .setNeutralButton(R.string.server_osm_short, (x, w) -> {
          getSharedPreferences("home", MODE_PRIVATE).edit().putString("tile_url", "").apply();
          reloadTiles();
          fillSettings();
        })
        .setNegativeButton(R.string.cancel, null)
        .create();
    d.show();
  }

  String detailName(int zoom) {
    int[] names = {R.string.detail_low, R.string.detail_medium, R.string.detail_high, R.string.detail_max};
    for (int i = 0; i < OfflineMaps.DETAIL.length; i++) if (OfflineMaps.DETAIL[i] == zoom) return getString(names[i]);
    return "z" + zoom;
  }

  // ---------- offline map: choose an area on the map, then download it ----------

  FrameLayout areaBox;
  AreaFrame areaFrame;
  TextView areaInfo, areaDetail, areaGo;
  EditText areaSearch;
  String areaName;
  boolean areaOk;
  MapListener areaListener;
  final Runnable areaUpdate = this::updateArea;

  /** Rectangle in the middle of the map that will be downloaded; outside it is dimmed. */
  class AreaFrame extends View {
    final Paint dim = new Paint(), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    final android.graphics.Rect r = new android.graphics.Rect();
    AreaFrame(Context c) {
      super(c);
      dim.setColor(0x8C000000);
      line.setColor(Color.WHITE);
      line.setStyle(Paint.Style.STROKE);
      line.setStrokeWidth(dp(3));
    }
    android.graphics.Rect hole() {
      r.set(dp(30), dp(88), getWidth() - dp(30), getHeight() - dp(150));
      return r;
    }
    @Override protected void onDraw(Canvas c) {
      android.graphics.Rect h = hole();
      int w = getWidth(), ht = getHeight();
      c.drawRect(0, 0, w, h.top, dim);
      c.drawRect(0, h.bottom, w, ht, dim);
      c.drawRect(0, h.top, h.left, h.bottom, dim);
      c.drawRect(h.right, h.top, w, h.bottom, dim);
      c.drawRoundRect(h.left, h.top, h.right, h.bottom, dp(6), dp(6), line);
    }
  }

  void startAreaPicker() {
    if (areaBox != null || dlArea != null) return;
    showPage(0);
    following = false;
    if (rotAnim != null) rotAnim.cancel();
    map.setMapOrientation(0);
    map.setMapCenterOffset(0, 0);
    if (map.getZoomLevelDouble() > 13 || map.getZoomLevelDouble() < 9) map.getController().setZoom(12.0);
    for (View v : new View[]{speedBox, recenterBtn, gearBtn, streetBar, dotsBar}) v.setVisibility(View.GONE);
    areaName = null;

    areaBox = new FrameLayout(this);
    areaFrame = new AreaFrame(this);
    areaBox.addView(areaFrame, new FrameLayout.LayoutParams(-1, -1));

    // search a place
    LinearLayout top = new LinearLayout(this);
    top.setGravity(Gravity.CENTER_VERTICAL);
    areaSearch = new EditText(this);
    areaSearch.setSingleLine(true);
    areaSearch.setHint(R.string.area_search_hint);
    areaSearch.setTextColor(0xFF0F172A);
    areaSearch.setHintTextColor(0xFF64748B);
    areaSearch.setTextSize(17);
    areaSearch.setPadding(dp(18), 0, dp(18), 0);
    areaSearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
    GradientDrawable sbg = new GradientDrawable();
    sbg.setColor(0xF7FFFFFF);
    sbg.setCornerRadius(dp(16));
    areaSearch.setBackground(sbg);
    areaSearch.setOnEditorActionListener((v, id, ev) -> { searchArea(); return true; });
    top.addView(areaSearch, new LinearLayout.LayoutParams(0, dp(52), 1));
    TextView find = chip(getString(R.string.area_search));
    find.setGravity(Gravity.CENTER);
    find.setOnClickListener(v -> searchArea());
    GradientDrawable fbg = new GradientDrawable();
    fbg.setColor(0xE6111827);
    fbg.setCornerRadius(dp(16));
    find.setBackground(fbg);
    LinearLayout.LayoutParams fl = new LinearLayout.LayoutParams(-2, dp(52));
    fl.leftMargin = dp(10);
    top.addView(find, fl);
    FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
    tl.setMargins(dp(14), dp(20), dp(14), 0);
    areaBox.addView(top, tl);

    // bottom card: size, detail, cancel, download
    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setPadding(dp(20), dp(12), dp(12), dp(12));
    GradientDrawable cb = new GradientDrawable();
    cb.setColor(0xF7FFFFFF);
    cb.setCornerRadius(dp(22));
    card.setBackground(cb);
    card.setElevation(dp(6));
    card.setClickable(true);
    TextView head = text(11, 0xFF64748B, "sans-serif-medium");
    head.setLetterSpacing(0.12f);
    head.setText(R.string.area_title);
    card.addView(head);
    areaInfo = text(15, 0xFF0F172A, "sans-serif-medium");
    areaInfo.setMaxLines(2);
    card.addView(areaInfo);
    LinearLayout btns = new LinearLayout(this);
    btns.setGravity(Gravity.CENTER_VERTICAL);
    btns.setPadding(0, dp(8), 0, 0);
    areaDetail = lightChip("");
    areaDetail.setOnClickListener(v -> {
      int i = detailIndex();
      getSharedPreferences("home", MODE_PRIVATE).edit().putInt("offline_detail", (i + 1) % OfflineMaps.DETAIL.length).apply();
      updateArea();
    });
    btns.addView(areaDetail);
    btns.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
    TextView cancel = lightChip(getString(R.string.cancel));
    cancel.setOnClickListener(v -> closeAreaPicker());
    btns.addView(cancel);
    areaGo = text(16, Color.WHITE, "sans-serif-medium");
    areaGo.setText(R.string.area_download);
    areaGo.setGravity(Gravity.CENTER);
    areaGo.setPadding(dp(20), 0, dp(20), 0);
    GradientDrawable gb = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{0xFFFF4D6D, 0xFFE11D48});
    gb.setCornerRadius(dp(14));
    areaGo.setBackground(gb);
    areaGo.setOnClickListener(v -> { if (areaOk) askAreaName(); });
    press(areaGo);
    LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-2, dp(46));
    gl.leftMargin = dp(10);
    btns.addView(areaGo, gl);
    card.addView(btns);
    FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
    cl.setMargins(dp(14), 0, dp(14), dp(14));
    areaBox.addView(card, cl);

    mapBox.addView(areaBox, new FrameLayout.LayoutParams(-1, -1));
    areaListener = new MapListener() {
      @Override public boolean onScroll(ScrollEvent e) { ui.removeCallbacks(areaUpdate); ui.postDelayed(areaUpdate, 150); return false; }
      @Override public boolean onZoom(ZoomEvent e) { ui.removeCallbacks(areaUpdate); ui.postDelayed(areaUpdate, 150); return false; }
    };
    map.addMapListener(areaListener);
    areaBox.post(this::updateArea);
  }

  TextView lightChip(String label) {
    TextView t = text(15, 0xFF0F172A, "sans-serif-medium");
    t.setText(label);
    t.setGravity(Gravity.CENTER_VERTICAL);
    t.setPadding(dp(16), dp(11), dp(16), dp(11));
    GradientDrawable g = new GradientDrawable();
    g.setColor(0xFFE2E8F0);
    g.setCornerRadius(dp(14));
    t.setBackground(g);
    press(t);
    return t;
  }

  void closeAreaPicker() {
    if (areaBox == null) return;
    hideKeyboard();
    ui.removeCallbacks(areaUpdate);
    map.removeMapListener(areaListener);
    mapBox.removeView(areaBox);
    areaBox = null;
    for (View v : new View[]{speedBox, recenterBtn, gearBtn, streetBar, dotsBar}) v.setVisibility(View.VISIBLE);
    map.setMapCenterOffset(0, mapOffsetY);
    following = true;
    if (lastLoc != null) { map.getController().setZoom(16.5); map.getController().setCenter(new GeoPoint(lastLoc)); }
    if (headingOk) rotateMap(-heading);
  }

  void hideKeyboard() {
    try {
      ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(mapBox.getWindowToken(), 0);
    } catch (Exception ignored) {}
  }

  int detailIndex() {
    int i = getSharedPreferences("home", MODE_PRIVATE).getInt("offline_detail", 1);
    return i < 0 || i >= OfflineMaps.DETAIL.length ? 1 : i;
  }

  /** Geographic box under the frame (the map is north-up while choosing). */
  BoundingBox areaBounds() {
    android.graphics.Rect h = areaFrame.hole();
    org.osmdroid.api.IGeoPoint a = map.getProjection().fromPixels(h.left, h.top), b = map.getProjection().fromPixels(h.right, h.bottom);
    return new BoundingBox(a.getLatitude(), b.getLongitude(), b.getLatitude(), a.getLongitude());
  }

  void updateArea() {
    if (areaBox == null || areaFrame.getWidth() == 0) return;
    int zmax = OfflineMaps.DETAIL[detailIndex()];
    areaDetail.setText(getString(R.string.area_detail, detailName(zmax)));
    BoundingBox bb = areaBounds();
    long total = OfflineMaps.tileCount(bb.getLatNorth(), bb.getLatSouth(), bb.getLonEast(), bb.getLonWest(), OfflineMaps.MIN_ZOOM, zmax);
    long detail = OfflineMaps.tileCount(bb.getLatNorth(), bb.getLatSouth(), bb.getLonEast(), bb.getLonWest(), OfflineMaps.OSM_DETAIL_ZOOM, zmax);
    boolean osm = tileUrl().isEmpty();
    areaOk = false;
    if (osm && detail > OfflineMaps.OSM_MAX_DETAIL_TILES) {
      areaInfo.setTextColor(0xFFE11D48);
      areaInfo.setText(R.string.area_osm_limit);
    } else if (total > OfflineMaps.MAX_TILES) {
      areaInfo.setTextColor(0xFFE11D48);
      areaInfo.setText(R.string.area_too_big);
    } else {
      areaOk = true;
      areaInfo.setTextColor(0xFF0F172A);
      areaInfo.setText(getString(R.string.area_size, String.format(Locale.getDefault(), "%,d", total),
          android.text.format.Formatter.formatShortFileSize(this, total * OfflineMaps.AVG_TILE_BYTES)));
    }
    areaGo.setAlpha(areaOk ? 1f : 0.4f);
  }

  /** Finds a place with Nominatim (one request per search) and fits it in the frame. */
  void searchArea() {
    final String q = areaSearch.getText().toString().trim();
    if (q.isEmpty()) return;
    hideKeyboard();
    new Thread(() -> {
      String name = null;
      BoundingBox bb = null;
      try {
        URL u = new URL("https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&accept-language="
            + Locale.getDefault().toLanguageTag() + "&q=" + java.net.URLEncoder.encode(q, "UTF-8"));
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setRequestProperty("User-Agent", USER_AGENT);
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        String body;
        try (InputStream in = c.getInputStream(); Scanner sc = new Scanner(in, "UTF-8").useDelimiter("\\A")) { body = sc.hasNext() ? sc.next() : "[]"; }
        org.json.JSONArray a = new org.json.JSONArray(body);
        if (a.length() > 0) {
          JSONObject o = a.getJSONObject(0);
          org.json.JSONArray b = o.getJSONArray("boundingbox"); // south, north, west, east
          bb = new BoundingBox(b.getDouble(1), b.getDouble(3), b.getDouble(0), b.getDouble(2));
          name = o.optString("name", "");
          if (name.isEmpty()) name = o.optString("display_name", q).split(",")[0];
        }
      } catch (Exception ignored) {}
      final BoundingBox fb = bb;
      final String fn = name;
      ui.post(() -> {
        if (areaBox == null) return;
        if (fb == null) { Toast.makeText(this, R.string.area_not_found, Toast.LENGTH_LONG).show(); return; }
        areaName = fn;
        double pad = 0.02; // a little margin around the place
        double dl = (fb.getLatNorth() - fb.getLatSouth()) * pad, dn = (fb.getLonEast() - fb.getLonWest()) * pad;
        map.zoomToBoundingBox(new BoundingBox(fb.getLatNorth() + dl, fb.getLonEast() + dn, fb.getLatSouth() - dl, fb.getLonWest() - dn), true, dp(160));
      });
    }).start();
  }

  void askAreaName() {
    final EditText e = new EditText(this);
    e.setSingleLine(true);
    e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
    e.setHint(R.string.area_name_hint);
    e.setText(areaName != null ? areaName : "");
    FrameLayout f = new FrameLayout(this);
    f.setPadding(dp(24), dp(8), dp(24), 0);
    f.addView(e);
    AlertDialog d = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        .setTitle(R.string.area_name_title)
        .setView(f)
        .setPositiveButton(R.string.area_download, (x, w) -> {
          String n = e.getText().toString().trim();
          startDownload(areaBounds(), OfflineMaps.DETAIL[detailIndex()], n.isEmpty() ? getString(R.string.area_default_name, OfflineMaps.load(this).size() + 1) : n);
          closeAreaPicker();
        })
        .setNegativeButton(R.string.cancel, null)
        .create();
    d.setOnDismissListener(x -> immersive());
    d.show();
  }

  // ---------- offline map download (osmdroid CacheManager into a SQLite archive) ----------

  OfflineMaps.Area dlArea;
  CacheManager dlManager;
  SqliteArchiveTileWriter dlWriter;
  TextView dlChip;
  int dlTotal;

  void startDownload(BoundingBox bb, int zmax, String name) {
    if (dlArea != null) return;
    final OfflineMaps.Area a = new OfflineMaps.Area();
    a.id = Long.toString(System.currentTimeMillis(), 36);
    a.name = name;
    a.north = bb.getLatNorth();
    a.south = bb.getLatSouth();
    a.east = bb.getLonEast();
    a.west = bb.getLonWest();
    a.maxZoom = zmax;
    OnlineTileSourceBase src = tiles();
    a.source = src.name();
    try {
      dlWriter = new SqliteArchiveTileWriter(a.file(this).getPath());
      dlManager = new CacheManager(src, dlWriter, OfflineMaps.MIN_ZOOM, zmax);
    } catch (Exception e) {
      if (dlWriter != null) dlWriter.onDetach();
      dlWriter = null;
      a.file(this).delete();
      Toast.makeText(this, R.string.offline_failed, Toast.LENGTH_LONG).show();
      return;
    }
    dlArea = a;
    dlTotal = 0;
    dlProgress(0);
    dlChip.setVisibility(View.VISIBLE);
    final CacheManager mgr = dlManager;
    dlManager.downloadAreaAsyncNoUI(getApplicationContext(), bb, OfflineMaps.MIN_ZOOM, zmax, new CacheManager.CacheManagerCallback() {
      @Override public void onTaskComplete() { if (dlManager == mgr) finishDownload(0); }
      @Override public void onTaskFailed(int errors) { if (dlManager == mgr) finishDownload(errors); }
      @Override public void updateProgress(int progress, int zoom, int zmin, int zmax2) { if (dlManager == mgr) dlProgress(progress); }
      @Override public void downloadStarted() {}
      @Override public void setPossibleTilesInArea(int total) { dlTotal = total; }
    });
  }

  void dlProgress(int done) {
    int pct = dlTotal > 0 ? Math.min(100, done * 100 / dlTotal) : 0;
    dlChip.setText(getString(R.string.offline_downloading, dlArea.name, pct));
  }

  void finishDownload(int errors) {
    OfflineMaps.Area a = dlArea;
    if (dlWriter != null) dlWriter.onDetach();
    dlWriter = null;
    dlManager = null;
    dlArea = null;
    dlChip.setVisibility(View.GONE);
    if (a == null) return;
    if (dlTotal > 0 && errors >= dlTotal) {
      a.file(this).delete();
      Toast.makeText(this, R.string.offline_failed, Toast.LENGTH_LONG).show();
    } else {
      a.tiles = dlTotal - errors;
      OfflineMaps.add(this, a);
      reloadTiles();
      Toast.makeText(this, errors > 0 ? getString(R.string.offline_partial, a.name, errors) : getString(R.string.offline_done, a.name), Toast.LENGTH_LONG).show();
    }
    fillSettings();
  }

  void confirmCancelDownload() {
    if (dlArea == null) return;
    new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
        .setMessage(getString(R.string.offline_cancel_confirm, dlArea.name))
        .setPositiveButton(R.string.offline_stop, (x, w) -> cancelDownload())
        .setNegativeButton(R.string.offline_keep, null)
        .show();
  }

  void cancelDownload() {
    if (dlManager == null) return;
    final OfflineMaps.Area a = dlArea;
    final SqliteArchiveTileWriter w = dlWriter;
    dlManager.cancelAllJobs();
    dlManager = null;
    dlWriter = null;
    dlArea = null;
    dlChip.setVisibility(View.GONE);
    // the background task may still be writing its last tile: close and delete a moment later
    ui.postDelayed(() -> { try { w.onDetach(); } catch (Exception ignored) {} a.file(this).delete(); new File(a.file(this).getPath() + "-journal").delete(); }, 3000);
  }

  void settingsHead(LinearLayout col, int res) {
    TextView h = text(12, MUTED, "sans-serif-medium");
    h.setLetterSpacing(0.12f);
    h.setText(res);
    h.setPadding(0, dp(col.getChildCount() == 0 ? 8 : 22), 0, dp(8));
    col.addView(h);
  }

  /** Chip that shows whether it is the selected option. */
  TextView choice(String label, boolean on) {
    TextView t = chip(label);
    GradientDrawable g = new GradientDrawable();
    g.setColor(on ? ACCENT : 0x26FFFFFF);
    g.setCornerRadius(dp(14));
    t.setBackground(g);
    return t;
  }

  // ---------- clock and day/night map ----------

  void updateClock() {
    Date now = new Date();
    Locale loc = Locale.getDefault();
    // no AM/PM marker: it does not fit the sidebar
    setIfChanged(clock, new SimpleDateFormat(DateFormat.is24HourFormat(this) ? "HH:mm" : "h:mm", loc).format(now));
    // short weekday + day/month in the device's order, e.g. "SAT 11/14" / "SÁB 14/11"
    if (datePattern == null) datePattern = DateFormat.getBestDateTimePattern(loc, "EEEddMM");
    setIfChanged(dockTemp, new SimpleDateFormat(datePattern, loc).format(now).replace(".", "").replace(",", "").toUpperCase(loc));
    refreshScheduledNightMode();
    boolean n = isNight();
    if (n != dark) { dark = n; applyNight(); }
    updateVisorThemeUi();
  }

  String datePattern;

  boolean isNight() {
    int current = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
    return current == android.content.res.Configuration.UI_MODE_NIGHT_YES;
  }

  /**
   * Map tiles: OpenStreetMap (free, no key) unless the user set their own server in Settings.
   * At night the colors are inverted to darken it.
   */
  OnlineTileSourceBase tiles() {
    String url = tileUrl();
    if (url.isEmpty()) return new XYTileSource("osm", 3, 19, 256, ".png", new String[]{"https://tile.openstreetmap.org/"}, "© OpenStreetMap contributors");
    return new UrlTiles(url);
  }

  String tileUrl() { return getSharedPreferences("home", MODE_PRIVATE).getString("tile_url", ""); }

  /** Tile server given as a URL template: https://example.com/{z}/{x}/{y}.png ({s} becomes "a"). */
  static class UrlTiles extends OnlineTileSourceBase {
    final String tpl;
    UrlTiles(String tpl) {
      super("url-" + Integer.toHexString(tpl.hashCode()), 3, 19, 256, "", new String[]{tpl}, "© OpenStreetMap contributors");
      this.tpl = tpl;
    }
    @Override public String getTileURLString(long i) {
      return tpl.replace("{z}", String.valueOf(MapTileIndex.getZoom(i))).replace("{x}", String.valueOf(MapTileIndex.getX(i)))
          .replace("{y}", String.valueOf(MapTileIndex.getY(i))).replace("{s}", "a");
    }
  }

  /** Universal SQLite Archive Reader: matches tiles by key regardless of provider name. */
  public static class UniversalDatabaseFileArchive implements IArchiveFile {
    private SQLiteDatabase mDatabase;

    @Override public void init(File pFile) throws Exception {
      mDatabase = SQLiteDatabase.openDatabase(pFile.getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
    }

    @Override public InputStream getInputStream(ITileSource pTileSource, long pMapTileIndex) {
      if (mDatabase == null || !mDatabase.isOpen()) return null;
      try {
        int z = MapTileIndex.getZoom(pMapTileIndex);
        int x = MapTileIndex.getX(pMapTileIndex);
        int y = MapTileIndex.getY(pMapTileIndex);
        long legacyKey = (((long) z << z) + x << z) + y;

        Cursor cur = mDatabase.query("tiles", new String[]{"tile"},
            "key = " + pMapTileIndex + " OR key = " + legacyKey, null, null, null, null);
        if (cur.moveToFirst()) {
          byte[] bits = cur.getBlob(0);
          cur.close();
          return new ByteArrayInputStream(bits);
        }
        cur.close();
      } catch (Exception ignored) {}
      return null;
    }

    @Override public void close() {
      if (mDatabase != null) {
        try { mDatabase.close(); } catch (Exception ignored) {}
        mDatabase = null;
      }
    }

    @Override public void setIgnoreTileSource(boolean pIgnoreTileSource) {}

    @Override public java.util.Set<String> getTileSources() {
      return Collections.emptySet();
    }
  }

  /** New tile provider: picks up added/removed offline archives and a changed tile server. */
  void reloadTiles() {
    map.setTileProvider(new MapTileProviderBasic(getApplicationContext(), tiles()));
    applyNight();
  }

  void applyNight() {
    map.getOverlayManager().getTilesOverlay().setColorFilter(dark ? night() : null);
    map.invalidate();
  }

  /** Inverts the colors and tints them dark blue (GPS-style "night mode"). */
  static android.graphics.ColorMatrixColorFilter night() {
    android.graphics.ColorMatrix inv = new android.graphics.ColorMatrix(new float[]{
        -1, 0, 0, 0, 255, 0, -1, 0, 0, 255, 0, 0, -1, 0, 255, 0, 0, 0, 1, 0});
    android.graphics.ColorMatrix tint = new android.graphics.ColorMatrix(new float[]{
        0.75f, 0, 0, 0, 0, 0, 0.8f, 0, 0, 5, 0, 0, 0.95f, 0, 20, 0, 0, 0, 1, 0});
    android.graphics.ColorMatrix sat = new android.graphics.ColorMatrix();
    sat.setSaturation(0.35f);
    inv.postConcat(sat);
    inv.postConcat(tint);
    return new android.graphics.ColorMatrixColorFilter(inv);
  }

  // ---------- GPS ----------

  final LocationListener gps = new LocationListener() {
    @Override public void onLocationChanged(Location l) { onLocation(l); }
    @Override public void onStatusChanged(String p, int s, Bundle e) {}
    @Override public void onProviderEnabled(String p) { if (!hasFix) { streetLabel.setText(gpsLabel()); if (lastLoc == null) street.setText(R.string.searching_gps); } }
    @Override public void onProviderDisabled(String p) {
      hasFix = false;
      lastMps = -1;
      telemetry.clearGpsSpeed();
      speedNum.setText("--");
      streetLabel.setText(R.string.gps_off_label);
      if (speedZoneLights != null) speedZoneLights.setCount(updateEcoLedBar(0f));
      onTelemetryUpdate();
    }
  };

  /** true after the first real GPS fix (the saved position does not count). */
  boolean hasFix;
  int satsSeen, satsUsed;
  long lastSavedAt;

  /** Satellites while searching: shows whether the GPS is getting a signal (it won't in a garage). */
  final android.location.GnssStatus.Callback gnss = new android.location.GnssStatus.Callback() {
    @Override public void onSatelliteStatusChanged(android.location.GnssStatus st) {
      int seen = st.getSatelliteCount(), used = 0;
      for (int i = 0; i < seen; i++) if (st.usedInFix(i)) used++;
      satsSeen = seen;
      satsUsed = used;
      if (!hasFix) setIfChanged(streetLabel, gpsLabel());
      updateGpsTile();
    }
  };

  String gpsLabel() {
    String base = getString(lastLoc != null ? R.string.gps_last_position_label : R.string.gps_searching_label);
    return satsSeen > 0 ? base + " · " + getResources().getQuantityString(R.plurals.satellites, satsSeen, satsSeen) : base;
  }

  /** Saves the position (at most every 30 s): when the car starts without a signal, map, street and weather show up right away. */
  void saveLoc(Location l) {
    long now = SystemClock.elapsedRealtime();
    if (lastSavedAt != 0 && now - lastSavedAt < 30_000) return;
    lastSavedAt = now;
    if (tripLoaded) saveTrip();
    getSharedPreferences("home", MODE_PRIVATE).edit()
        .putString("loc", l.getLatitude() + "," + l.getLongitude() + "," + l.getTime()).apply();
  }

  Location savedLoc() {
    String raw = getSharedPreferences("home", MODE_PRIVATE).getString("loc", null);
    if (raw == null) return null;
    try {
      String[] f = raw.split(",");
      Location l = new Location("saved");
      l.setLatitude(Double.parseDouble(f[0]));
      l.setLongitude(Double.parseDouble(f[1]));
      l.setTime(Long.parseLong(f[2]));
      return l;
    } catch (Exception e) { return null; }
  }

  /** Shows the saved position without pretending it is current: speed stays "--" and it is not used for the heading. */
  void showSavedLoc(Location l) {
    lastLoc = l;
    me.set(l, Float.NaN);
    zoomInIfWorld();
    map.getController().setCenter(new GeoPoint(l));
    streetLabel.setText(gpsLabel());
    maybeWeather();
    maybeStreet();
  }

  Location prevLoc, mapLoc;
  float heading;
  boolean headingOk;
  android.animation.ValueAnimator rotAnim;

  void onLocation(Location l) {
    boolean first = !hasFix;
    hasFix = true;
    updateGpsTile();
    lastLoc = l;
    saveLoc(l);
    if (first) { streetLabel.setText(R.string.you_are_on); lastWeatherAt = 0; zoomInIfWorld(); }
    float dist = prevLoc == null ? 0 : prevLoc.distanceTo(l);
    float secs = prevLoc == null ? 0 : (l.getTime() - prevLoc.getTime()) / 1000f;
    float mps = l.hasSpeed() ? l.getSpeed() : (secs > 0 ? dist / secs : 0);
    if (mps < 0.83f || (l.hasAccuracy() && l.getAccuracy() > 35f)) mps = 0f;
    int kmh = Math.round(mps * 3.6f);

    long nowMs = l.getTime() > 0 ? l.getTime() : SystemClock.elapsedRealtime();
    float rawSpeedKmh = mps * 3.6f;
    float dtSeconds = (prevLocationTimeMs > 0 && nowMs > prevLocationTimeMs) ? (nowMs - prevLocationTimeMs) / 1000f : 0f;
    float accelKmhPerSec = (dtSeconds > 0.2f && prevSpeedKmh >= 0f) ? (rawSpeedKmh - prevSpeedKmh) / dtSeconds : 0f;
    prevSpeedKmh = rawSpeedKmh;
    prevLocationTimeMs = nowMs;

    boolean isAggressive = (rawSpeedKmh >= 20f) && (accelKmhPerSec >= 6.5f) && (!l.hasAccuracy() || l.getAccuracy() < 25f);

    telemetry.updateGpsSpeed(rawSpeedKmh);
    lastMps = mps;
    showSpeed();
    if (speedZoneLights != null) speedZoneLights.setCount(updateEcoLedBar(rawSpeedKmh, isAggressive));
    // heading: the GPS bearing while moving; otherwise computed from the displacement (some GPS chips don't send it)
    if (l.hasBearing() && mps > 1.5f) { heading = l.getBearing(); headingOk = true; }
    else if (prevLoc != null && dist >= 8) { heading = (prevLoc.bearingTo(l) + 360) % 360; headingOk = true; }
    // trip: real movement only (a stationary GPS "wanders" a few meters and reports fake speeds)
    if (prevLoc != null && dist >= 8 && kmh >= 8 && (!l.hasAccuracy() || l.getAccuracy() < 30)) addTrip(dist, secs, kmh);
    if (prevLoc == null || dist >= 8) prevLoc = l;
    // Stopped (or the GPS jittering a few meters): don't touch the map, it is the most expensive part
    float moved = mapLoc == null ? Float.MAX_VALUE : mapLoc.distanceTo(l);
    if (moved >= 4) {
      mapLoc = l;
      me.set(l, headingOk ? heading : Float.NaN);
      if (following) {
        GeoPoint gp = new GeoPoint(l);
        // Small steps (up to ~40 m per second) are just a few pixels: re-center directly, without animation
        if (moved > 60 && moved < 300) map.getController().animateTo(gp, null, 500L);
        else map.getController().setCenter(gp);
        if (headingOk) rotateMap(-heading);
      } else map.invalidate();
    }
    maybeWeather();
    maybeStreet();
  }

  /** First position after the initial world view: zoom in to street level. */
  void zoomInIfWorld() {
    if (map.getZoomLevelDouble() < 10) map.getController().setZoom(16.5);
  }

  /** Rotates the map smoothly the shortest way (car heading always up). */
  void rotateMap(float target) {
    float from = map.getMapOrientation();
    float diff = ((target - from) % 360 + 540) % 360 - 180;
    if (Math.abs(diff) < 6) return;
    if (rotAnim != null) rotAnim.cancel();
    rotAnim = android.animation.ValueAnimator.ofFloat(from, from + diff);
    rotAnim.setDuration(600);
    rotAnim.addUpdateListener(a -> map.setMapOrientation((Float) a.getAnimatedValue()));
    rotAnim.start();
  }

  void startGps() {
    try {
      lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, gps, Looper.getMainLooper());
      Location best = null;
      for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER}) {
        Location l = lm.getLastKnownLocation(p);
        if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
      }
      try { lm.registerGnssStatusCallback(gnss, ui); } catch (Exception ignored) {}
      // stale system fix (> 10 min) or none: use the saved position, labeled as "last known position"
      boolean fresh = best != null && System.currentTimeMillis() - best.getTime() < 10 * 60_000L;
      if (fresh) { onLocation(best); map.getController().setCenter(new GeoPoint(best)); }
      else if (!hasFix) {
        Location saved = savedLoc();
        if (best != null && (saved == null || best.getTime() > saved.getTime())) saved = best;
        if (saved != null) showSavedLoc(saved);
        else { streetLabel.setText(gpsLabel()); street.setText(lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ? R.string.searching_gps : R.string.gps_off); maybeWeather(); }
      }
    } catch (SecurityException e) {
      street.setText(R.string.no_location_permission);
    } catch (Exception ignored) {}
  }

  // ---------- street name ----------

  Location streetOkLoc;
  boolean streetBusy;
  /** Replaced by a freshly loaded instance after importing a new file. */
  volatile Streets streets = new Streets();
  String offlineShown;

  /**
   * Street name: 1) the offline streets.bin (instant, no internet; optional), else 2) Android's Geocoder and then
   * 3) Nominatim (OpenStreetMap), both online. Online lookups run every 15 s or 60 m (Nominatim at most every
   * 10 s, see {@link #nominatim}). If the car moved more than 150 m since the last good name, says it is stale.
   */
  void maybeStreet() {
    if (lastLoc == null) return;
    final Streets st = streets;
    if (st.ready) {
      String name = st.street(lastLoc.getLatitude(), lastLoc.getLongitude(), headingOk && lastLoc.getSpeed() > 1.5f ? heading : Float.NaN);
      if (name != null) {
        String city = st.city(lastLoc.getLatitude(), lastLoc.getLongitude());
        String txt = city != null ? name + " · " + city : name;
        if (!txt.equals(offlineShown)) { street.setText(txt); offlineShown = txt; }
        setIfChanged(streetLabel, hasFix ? getString(R.string.you_are_on) : gpsLabel());
        streetOkLoc = lastLoc;
        return;
      }
    }
    offlineShown = null;
    if (hasFix && streetOkLoc != null && lastLoc.distanceTo(streetOkLoc) > 150) streetLabel.setText(R.string.offline_last_street);
    long now = SystemClock.elapsedRealtime();
    if (streetBusy || (geoLoc != null && now - lastGeoAt < 15_000 && lastLoc.distanceTo(geoLoc) < 60)) return;
    lastGeoAt = now;
    geoLoc = lastLoc;
    streetBusy = true;
    final Location at = lastLoc;
    final double lat = at.getLatitude(), lon = at.getLongitude();
    new Thread(() -> {
      String s = null;
      try {
        if (Geocoder.isPresent()) {
          List<Address> a = new Geocoder(this, Locale.getDefault()).getFromLocation(lat, lon, 1);
          if (a != null && !a.isEmpty()) {
            Address ad = a.get(0);
            String road = ad.getThoroughfare();
            String city = ad.getSubAdminArea() != null ? ad.getSubAdminArea() : ad.getLocality();
            s = road != null ? road + (city != null ? " · " + city : "") : city;
          }
        }
      } catch (Exception ignored) {}
      if (s == null) s = nominatim(lat, lon);
      final String r = s;
      ui.post(() -> {
        streetBusy = false;
        if (r == null) return;
        street.setText(r);
        streetLabel.setText(hasFix ? getString(R.string.you_are_on) : gpsLabel());
        streetOkLoc = at;
      });
    }).start();
  }

  /** Last Nominatim request (elapsedRealtime); failures push the next try further away. */
  static long nominatimAt, nominatimWait = 10_000;

  /**
   * Reverse geocoding with Nominatim. Follows its usage policy: identifying User-Agent, at most one request every
   * 10 s (well below the 1 req/s limit), backing off up to 5 min after errors.
   */
  static String nominatim(double lat, double lon) {
    long now = SystemClock.elapsedRealtime();
    if (nominatimAt != 0 && now - nominatimAt < nominatimWait) return null;
    nominatimAt = now;
    try {
      URL u = new URL(String.format(Locale.US, "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=17&accept-language=%s&lat=%.6f&lon=%.6f",
          Locale.getDefault().toLanguageTag(), lat, lon));
      HttpURLConnection c = (HttpURLConnection) u.openConnection();
      c.setRequestProperty("User-Agent", USER_AGENT);
      c.setConnectTimeout(7000);
      c.setReadTimeout(7000);
      String body;
      try (InputStream in = c.getInputStream(); Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A")) { body = s.hasNext() ? s.next() : ""; }
      nominatimWait = 10_000;
      JSONObject ad = new JSONObject(body).optJSONObject("address");
      if (ad == null) return null;
      String road = ad.optString("road", null);
      String city = ad.optString("city", ad.optString("town", ad.optString("village", ad.optString("municipality", null))));
      if (road == null && city == null) return null;
      return road != null ? road + (city != null ? " · " + city : "") : city;
    } catch (Exception e) {
      nominatimWait = Math.min(nominatimWait * 2, 5 * 60_000L);
      return null;
    }
  }

  // ---------- weather (Open-Meteo, no key) ----------

  void maybeWeather() {
    long now = SystemClock.elapsedRealtime();
    if (lastWeatherAt != 0 && now - lastWeatherAt < 30 * 60_000L) return;
    // no position at all yet: wait for one (onLocation/showSavedLoc call this again)
    if (lastLoc == null) return;
    lastWeatherAt = now;
    final double lat = lastLoc.getLatitude(), lon = lastLoc.getLongitude();
    new Thread(() -> {
      try {
        URL u = new URL(String.format(Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f&current=temperature_2m,weather_code&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timezone=auto", lat, lon));
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setRequestProperty("User-Agent", USER_AGENT);
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        String body;
        try (InputStream in = c.getInputStream(); Scanner s = new Scanner(in, "UTF-8").useDelimiter("\\A")) { body = s.hasNext() ? s.next() : ""; }
        JSONObject j = new JSONObject(body), cur = j.getJSONObject("current");
        final int t = (int) Math.round(cur.getDouble("temperature_2m"));
        final int code = cur.getInt("weather_code");
        ui.post(() -> {
          weatherSummary = t + "° " + weatherText(code).toUpperCase(Locale.getDefault());
          updateGpsTile();
        });
      } catch (Exception e) {
        lastWeatherAt = SystemClock.elapsedRealtime() - 25 * 60_000L;
      }
    }).start();
  }

  /** WMO weather code -> short description. */
  String weatherText(int c) {
    int id;
    if (c == 0) id = R.string.weather_clear;
    else if (c <= 2) id = R.string.weather_partly_cloudy;
    else if (c == 3) id = R.string.weather_overcast;
    else if (c == 45 || c == 48) id = R.string.weather_fog;
    else if (c >= 95) id = R.string.weather_thunderstorm;
    else if (c >= 80) id = R.string.weather_showers;
    else if (c >= 61) id = R.string.weather_rain;
    else if (c >= 51) id = R.string.weather_drizzle;
    else id = R.string.weather_overcast;
    return getString(id);
  }

  // ---------- quick tiles: Wi-Fi, Bluetooth and weather ----------

  TextView wifiVal, wifiSub, btVal, btSub, wVal, wSub;
  ImageView wifiIc, btIc, wIc;
  GradientDrawable wifiBg, btBg;
  String weatherSummary = "";
  final java.util.Set<String> btNames = new java.util.LinkedHashSet<>();

  void buildStatus() {
    wifiIc = new ImageView(this);
    wifiIc.setImageResource(R.drawable.ic_status_wifi);
    btIc = new ImageView(this);
    btIc.setImageResource(R.drawable.ic_status_bluetooth);
    wIc = new ImageView(this);
    wIc.setImageResource(R.drawable.ic_status_gps);
    wifiBg = circleBg(0xFF202832);
    btBg = circleBg(0xFF202832);
    View w = statusTile(wifiBg, wifiIc, getString(R.string.wifi), 0);
    View b = statusTile(btBg, btIc, getString(R.string.bluetooth), 1);
    View t = statusTile(circleBg(0xFF202832), wIc, "GPS", 2);
    setIconTint(wifiIc, false);
    setIconTint(btIc, false);
    setIconTint(wIc, false);
    w.setOnClickListener(v -> { if (!start(new Intent("android.settings.panel.action.WIFI"))) start(new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)); });
    b.setOnClickListener(v -> { if (!open("com.jancar.bluetooth", "com.jancar.bluetooth.activity.MainActivity")) start(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)); });
    t.setOnClickListener(v -> start(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)));
    updateGpsTile();
  }

  GradientDrawable circleBg(int color) {
    GradientDrawable g = new GradientDrawable();
    g.setShape(GradientDrawable.OVAL);
    g.setColor(color);
    g.setStroke(hud(1), 0xFF35404D);
    return g;
  }

  View statusTile(GradientDrawable bg, ImageView icon, String title, int idx) {
    LinearLayout q = new LinearLayout(this);
    q.setOrientation(LinearLayout.VERTICAL);
    q.setGravity(Gravity.CENTER);
    q.setPadding(hud(6), 0, hud(6), 0);
    icon.setBackground(bg);
    icon.setPadding(hud(12), hud(12), hud(12), hud(12));
    icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
    q.addView(icon, new LinearLayout.LayoutParams(hud(48), hud(48)));
    TextView v = dashboardText(11, TXT, "sans-serif-bold");
    v.setText(title);
    v.setSingleLine(true);
    v.setEllipsize(TextUtils.TruncateAt.END);
    v.setGravity(Gravity.CENTER);
    v.setPadding(0, hud(5), 0, 0);
    q.addView(v, new LinearLayout.LayoutParams(-1, -2));
    TextView sub = dashboardText(8.5f, 0xFF8B9BB0, "sans-serif-bold");
    sub.setSingleLine(true);
    sub.setEllipsize(TextUtils.TruncateAt.END);
    sub.setGravity(Gravity.CENTER);
    q.addView(sub, new LinearLayout.LayoutParams(-1, -2));
    if (idx == 0) { wifiVal = v; wifiSub = sub; } else if (idx == 1) { btVal = v; btSub = sub; } else { wVal = v; wSub = sub; }
    press(q);
    quick.addView(q, new LinearLayout.LayoutParams(0, -1, 1));
    return q;
  }

  final BroadcastReceiver netBt = new BroadcastReceiver() {
    @Override public void onReceive(Context c, Intent i) {
      android.bluetooth.BluetoothDevice d = i.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE);
      if (d != null && android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED.equals(i.getAction())) btNames.add(btName(d));
      if (d != null && android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(i.getAction())) btNames.remove(btName(d));
      updateStatus();
    }
  };

  void startStatus() {
    IntentFilter f = new IntentFilter(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION);
    f.addAction(android.net.wifi.WifiManager.NETWORK_STATE_CHANGED_ACTION);
    f.addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED);
    f.addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED);
    f.addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED);
    registerReceiver(netBt, f);
    // devices connected before the launcher started: ask each audio/phone profile
    android.bluetooth.BluetoothAdapter ad = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
    if (ad != null && ad.isEnabled()) {
      for (int prof : new int[]{1, 2, 11, 16}) {
        try {
          ad.getProfileProxy(this, new android.bluetooth.BluetoothProfile.ServiceListener() {
            @Override public void onServiceConnected(int p, android.bluetooth.BluetoothProfile proxy) {
              for (android.bluetooth.BluetoothDevice d : proxy.getConnectedDevices()) btNames.add(btName(d));
              ad.closeProfileProxy(p, proxy);
              ui.post(Home.this::updateStatus);
            }
            @Override public void onServiceDisconnected(int p) {}
          }, prof);
        } catch (Exception ignored) {}
      }
    }
    updateStatus();
  }

  String btName(android.bluetooth.BluetoothDevice d) {
    try { String n = d.getName(); return n == null ? d.getAddress() : n; } catch (Exception e) { return getString(R.string.bt_device); }
  }

  void updateStatus() {
    if (wifiSub == null) return;
    android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
    boolean on = wm != null && wm.isWifiEnabled();
    String ssid = null;
    if (on) {
      try {
        android.net.wifi.WifiInfo wi = wm.getConnectionInfo();
        if (wi != null && wi.getNetworkId() != -1) {
          ssid = wi.getSSID();
          if (ssid != null) ssid = ssid.replace("\"", "");
          if (ssid == null || ssid.contains("unknown ssid")) ssid = getString(R.string.wifi_connected);
        }
      } catch (Exception ignored) {}
    }
    boolean wifiConnected = on && ssid != null;
    wifiSub.setText(!on ? getString(R.string.state_off) : wifiConnected ? "CONNECTED" : getString(R.string.wifi_no_network));
    wifiSub.setTextColor(wifiConnected ? 0xFF18C5E8 : 0xFF8B9BB0);
    setStatusCircle(wifiBg, on);
    setIconTint(wifiIc, on);

    android.bluetooth.BluetoothAdapter ad = android.bluetooth.BluetoothAdapter.getDefaultAdapter();
    boolean bt = ad != null && ad.isEnabled();
    if (!bt) btNames.clear();
    String dev = btNames.isEmpty() ? null : btNames.iterator().next();
    btSub.setText(!bt ? getString(R.string.state_off) : dev == null ? "ON" : "CONNECTED");
    btSub.setTextColor(bt ? 0xFF18C5E8 : 0xFF8B9BB0);
    setStatusCircle(btBg, bt);
    setIconTint(btIc, bt);
    updateGpsTile();
  }

  void updateGpsTile() {
    if (wVal == null || wSub == null) return;
    setIfChanged(wVal, "GPS");
    String status = satsUsed > 0 ? satsUsed + " SAT" : hasFix ? "FIX" : "SEARCHING";
    if (!weatherSummary.isEmpty()) status += " · " + weatherSummary;
    setIfChanged(wSub, status);
    setIconTint(wIc, hasFix);
  }

  void setIconTint(ImageView icon, boolean active) {
    icon.setColorFilter(active ? 0xFF18C5E8 : 0xFF8B9BB0, android.graphics.PorterDuff.Mode.SRC_IN);
  }

  void setStatusCircle(GradientDrawable bg, boolean active) {
    if (active) {
      bg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
      bg.setGradientCenter(0.5f, 0.5f);
      bg.setGradientRadius(hud(32));
      bg.setColors(new int[]{0x5545E4FF, 0xFF202832});
      bg.setStroke(hud(1), 0xFF18C5E8);
    } else {
      bg.setColor(0xFF202832);
      bg.setStroke(hud(1), 0xFF35404D);
    }
  }

  /** Quick-tile icons, drawn in code. */
  static abstract class Shape extends Drawable {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    @Override public void setAlpha(int a) {}
    @Override public void setColorFilter(android.graphics.ColorFilter f) {}
    @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
  }

  static class BlueprintBackground extends Drawable {
    final Context context;
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Path path = new Path();
    BlueprintBackground(Context context) { this.context = context; }
    @Override public void draw(Canvas canvas) {
      float w = getBounds().width(), h = getBounds().height();
      if (w <= 0 || h <= 0) return;
      canvas.save();
      canvas.translate(getBounds().left, getBounds().top);
      canvas.scale(w / 620f, h / 310f);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(1);
      p.setColor(0x0CFFFFFF);
      for (int i = 1; i < 10; i++) {
        float x = i * 62;
        canvas.drawLine(x, 12, x, 298, p);
      }
      for (int i = 1; i < 6; i++) {
        float y = i * 52;
        canvas.drawLine(12, y, 608, y, p);
      }
      p.setColor(0x26FFFFFF);
      p.setStrokeWidth(1.5f);
      p.setTextSize(58);
      p.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
      canvas.drawText("FD1", 16, 84, p);

      p.setColor(0x38FFFFFF);
      p.setStrokeWidth(1);
      path.reset();
      path.moveTo(355, 168);
      path.lineTo(402, 112);
      path.lineTo(486, 112);
      canvas.drawPath(path, p);
      canvas.drawCircle(355, 168, 2, p);
      p.setColor(0x558B9BB0);
      path.reset();
      path.moveTo(90, 138);
      path.cubicTo(200, 80, 320, 86, 392, 110);
      canvas.drawPath(path, p);
      path.reset();
      path.moveTo(88, 153);
      path.cubicTo(190, 108, 304, 102, 380, 119);
      canvas.drawPath(path, p);
      path.reset();
      path.moveTo(112, 150);
      path.lineTo(145, 118);
      path.lineTo(208, 118);
      canvas.drawPath(path, p);
      canvas.drawCircle(112, 150, 2.5f, p);

      boolean night = (context.getResources().getConfiguration().uiMode
          & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
          == android.content.res.Configuration.UI_MODE_NIGHT_YES;
      p.setColor(night ? 0x29FFFFFF : 0x2E0F172A);
      p.setStrokeWidth(1.3f);
      path.reset();
      path.moveTo(115, 112);
      path.cubicTo(208, 74, 330, 72, 435, 88);
      canvas.drawPath(path, p);
      path.reset();
      path.moveTo(435, 88);
      path.lineTo(427, 84);
      path.moveTo(435, 88);
      path.lineTo(428, 93);
      canvas.drawPath(path, p);

      p.setColor(0x337F8C9C);
      p.setStrokeWidth(1);
      for (int i = 0; i < 7; i++) {
        float y = 206 + i * 7;
        canvas.drawLine(18 + (i % 2 == 0 ? 0 : 4), y, 34, y, p);
        canvas.drawLine(586, y, 602 - (i % 2 == 0 ? 0 : 4), y, p);
      }

      p.setColor(0x226E7F91);
      p.setStrokeWidth(1.4f);
      path.reset();
      path.moveTo(468, 78);
      path.lineTo(483, 62);
      path.lineTo(520, 57);
      path.lineTo(551, 60);
      path.lineTo(576, 72);
      path.lineTo(590, 75);
      path.lineTo(590, 83);
      path.lineTo(570, 83);
      path.moveTo(485, 83);
      path.lineTo(468, 83);
      canvas.drawPath(path, p);
      canvas.drawCircle(486, 83, 7, p);
      canvas.drawCircle(559, 83, 7, p);
      canvas.restore();
    }
    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {}
    @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
  }

  static class ThermalBar extends View {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    ThermalBar(Context context) { super(context); }
    @Override protected void onDraw(Canvas canvas) {
      float gap = px(6), half = (getWidth() - gap) / 2f, h = getHeight();
      p.setColor(0xFF222B36);
      canvas.drawRoundRect(0, 0, half, h, h / 2, h / 2, p);
      canvas.drawRoundRect(half + gap, 0, getWidth(), h, h / 2, h / 2, p);
      p.setColor(0xFFE62434);
      canvas.drawRoundRect(0, 0, half * 0.78f, h, h / 2, h / 2, p);
      p.setColor(0xFF18C5E8);
      canvas.drawRoundRect(half + gap, 0, half + gap + half * 0.45f, h, h / 2, h / 2, p);
    }
    int px(float value) { return Math.round(value * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }

  static class SpeedSparklineView extends View {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Path path = new Path();
    SpeedSparklineView(Context context) { super(context); }
    @Override protected void onDraw(Canvas canvas) {
      float w = getWidth(), h = getHeight();
      if (w <= 0 || h <= 0) return;
      float[] xs = {0.02f, 0.24f, 0.43f, 0.62f, 0.82f, 0.98f};
      float[] ys = {0.83f, 0.69f, 0.74f, 0.48f, 0.22f, 0.31f};
      path.reset();
      path.moveTo(xs[0] * w, ys[0] * h);
      for (int i = 1; i < xs.length; i++) path.lineTo(xs[i] * w, ys[i] * h);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(px(1.5f));
      p.setStrokeCap(Paint.Cap.ROUND);
      p.setStrokeJoin(Paint.Join.ROUND);
      p.setColor(0xFFE62434);
      canvas.drawPath(path, p);
      path.lineTo(w * 0.98f, h);
      path.lineTo(w * 0.02f, h);
      path.close();
      p.setStyle(Paint.Style.FILL);
      p.setColor(0x33E62434);
      canvas.drawPath(path, p);
    }
    int px(float value) { return Math.round(value * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }

  /** "+" for an empty slot. */
  static class Plus extends Shape {
    @Override public void draw(Canvas c) {
      float w = getBounds().width(), h = getBounds().height(), x = getBounds().left, y = getBounds().top;
      p.setStyle(Paint.Style.STROKE);
      p.setColor(0xCCFFFFFF);
      p.setStrokeWidth(w * 0.07f);
      p.setStrokeCap(Paint.Cap.ROUND);
      c.drawLine(x + w * 0.5f, y + h * 0.28f, x + w * 0.5f, y + h * 0.72f, p);
      c.drawLine(x + w * 0.28f, y + h * 0.5f, x + w * 0.72f, y + h * 0.5f, p);
    }
  }

  /** Settings cog. */
  static class Gear extends Shape {
    @Override public void draw(Canvas c) {
      float w = getBounds().width(), x = getBounds().left + w / 2, y = getBounds().top + getBounds().height() / 2f;
      p.setStyle(Paint.Style.FILL);
      p.setColor(0xFF334155);
      for (int i = 0; i < 8; i++) {
        c.save();
        c.rotate(i * 45, x, y);
        c.drawRoundRect(x - w * 0.08f, y - w * 0.48f, x + w * 0.08f, y - w * 0.25f, w * 0.03f, w * 0.03f, p);
        c.restore();
      }
      c.drawCircle(x, y, w * 0.33f, p);
      p.setColor(Color.WHITE);
      c.drawCircle(x, y, w * 0.13f, p);
    }
  }

  /** "Re-center on the car" crosshair. */
  static class Target extends Shape {
    @Override public void draw(Canvas c) {
      float w = getBounds().width(), x = getBounds().left + w / 2, y = getBounds().top + getBounds().height() / 2f;
      p.setColor(0xFF2563EB);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(w * 0.1f);
      c.drawCircle(x, y, w * 0.3f, p);
      p.setStyle(Paint.Style.FILL);
      c.drawCircle(x, y, w * 0.12f, p);
      p.setStyle(Paint.Style.STROKE);
      c.drawLine(x, y - w * 0.5f, x, y - w * 0.32f, p);
      c.drawLine(x, y + w * 0.32f, x, y + w * 0.5f, p);
      c.drawLine(x - w * 0.5f, y, x - w * 0.32f, y, p);
      c.drawLine(x + w * 0.32f, y, x + w * 0.5f, y, p);
    }
  }

  /** Music note for when there is no artwork. */
  static class Note extends Shape {
    @Override public void draw(Canvas c) {
      float w = getBounds().width(), h = getBounds().height(), x = getBounds().left, y = getBounds().top;
      p.setColor(0xCCFFFFFF);
      c.drawCircle(x + w * 0.36f, y + h * 0.7f, w * 0.14f, p);
      c.drawRect(x + w * 0.46f, y + h * 0.2f, x + w * 0.5f, y + h * 0.7f, p);
      Path t = new Path();
      t.moveTo(x + w * 0.46f, y + h * 0.2f);
      t.lineTo(x + w * 0.74f, y + h * 0.28f);
      t.lineTo(x + w * 0.74f, y + h * 0.4f);
      t.lineTo(x + w * 0.5f, y + h * 0.33f);
      t.close();
      c.drawPath(t, p);
    }
  }

  class ShiftHousingDrawable extends Drawable {
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Path shape = new Path();
    @Override public void draw(Canvas canvas) {
      android.graphics.Rect b = getBounds();
      float left = b.left, top = b.top, right = b.right, bottom = b.bottom;
      float inset = hud(9), radius = hud(9);
      shape.reset();
      shape.moveTo(left + inset, top);
      shape.lineTo(right - inset, top);
      shape.lineTo(right, bottom - radius);
      shape.quadTo(right, bottom, right - radius, bottom);
      shape.lineTo(left + radius, bottom);
      shape.quadTo(left, bottom, left, bottom - radius);
      shape.close();
      paint.setStyle(Paint.Style.FILL);
      paint.setColor(0xFF141920);
      canvas.drawPath(shape, paint);

      shape.reset();
      shape.moveTo(left + inset, top);
      shape.lineTo(left, bottom - radius);
      shape.quadTo(left, bottom, left + radius, bottom);
      shape.lineTo(right - radius, bottom);
      shape.quadTo(right, bottom, right, bottom - radius);
      shape.lineTo(right - inset, top);
      paint.setStyle(Paint.Style.STROKE);
      paint.setStrokeWidth(hud(1.5f));
      paint.setColor(0xFF262F3C);
      canvas.drawPath(shape, paint);
    }
    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(android.graphics.ColorFilter colorFilter) {}
    @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
  }

  static class AudioWaveformView extends View {
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    final float[] heights = {12, 20, 28, 38, 25, 16};
    AudioWaveformView(Context context) { super(context); }
    @Override protected void onDraw(Canvas canvas) {
      float width = getWidth(), centerY = getHeight() / 2f;
      if (width <= 0 || getHeight() <= 0) return;
      paint.setColor(contextColor());
      float barWidth = px(2.5f), gap = px(3);
      float total = heights.length * barWidth + (heights.length - 1) * gap;
      float start = Math.max(0, (width - total) / 2f);
      for (int i = 0; i < heights.length; i++) {
        float height = px(heights[i]);
        float left = start + i * (barWidth + gap);
        canvas.drawRoundRect(left, centerY - height / 2f, left + barWidth,
            centerY + height / 2f, barWidth / 2f, barWidth / 2f, paint);
      }
    }
    int contextColor() { return getResources().getColor(R.color.text_secondary); }
    int px(float value) { return Math.round(value * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }

  static class ProgressHandleView extends View {
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    ProgressHandleView(Context context) {
      super(context);
      setLayerType(View.LAYER_TYPE_SOFTWARE, null);
    }
    @Override protected void onDraw(Canvas canvas) {
      float radius = Math.min(getWidth(), getHeight()) / 2f - px(1);
      paint.setColor(0x99E62434);
      paint.setShadowLayer(px(4), 0, 0, 0xFFE62434);
      canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, radius, paint);
      paint.clearShadowLayer();
      paint.setColor(0xFFFFF1F2);
      canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, Math.max(px(1.5f), radius * 0.45f), paint);
    }
    int px(float value) { return Math.round(value * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }

  static class ThermalTrack extends LinearLayout {
    ThermalTrack(Context context, int accent, float fraction) {
      super(context);
      setOrientation(LinearLayout.HORIZONTAL);
      setGravity(Gravity.CENTER_VERTICAL);
      ProgressTrackView track = new ProgressTrackView(context, accent, fraction);
      addView(track, new LinearLayout.LayoutParams(0, -1, 1));
      ImageView thermometer = new ImageView(context);
      thermometer.setImageResource(R.drawable.ic_dock_temp);
      thermometer.setColorFilter(accent, android.graphics.PorterDuff.Mode.SRC_IN);
      thermometer.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
      addView(thermometer, new LinearLayout.LayoutParams(px(9), px(9)));
    }
    int px(float value) { return Math.round(value * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }

  static class ProgressTrackView extends View {
    final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    final int accent;
    final float fraction;
    ProgressTrackView(Context context, int accent, float fraction) {
      super(context);
      this.accent = accent;
      this.fraction = Math.max(0, Math.min(1, fraction));
    }
    @Override protected void onDraw(Canvas canvas) {
      float h = getHeight(), trackRight = getWidth();
      float thickness = px(4), top = (h - thickness) / 2f;
      paint.setStyle(Paint.Style.FILL);
      paint.setColor(0xFF1E2631);
      canvas.drawRoundRect(0, top, trackRight, top + thickness, thickness / 2, thickness / 2, paint);
      paint.setColor(accent);
      canvas.drawRoundRect(0, top, trackRight * fraction, top + thickness, thickness / 2, thickness / 2, paint);
    }
    int px(float value) { return Math.round(value * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }

  static class SpeedZoneLightsView extends View {
    int count = -1;
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    SpeedZoneLightsView(Context c) { super(c); }
    void setCount(int value) {
      if (count != value) {
        count = value;
        setContentDescription(value == 0 ? "GPS speed unavailable"
            : value <= 3 ? "Economy estimate, " + value + " LEDs"
            : value <= 6 ? "Moderate estimate, " + value + " LEDs"
            : "High consumption estimate, " + value + " LEDs");
        invalidate();
      }
    }
    @Override protected void onDraw(Canvas canvas) {
      float w = getWidth(), h = getHeight();
      if (w <= 0 || h <= 0) return;
      float gap = px(5), ledW = (w - gap * 8) / 9f;
      for (int i = 0; i < 9; i++) {
        float x = i * (ledW + gap);
        int color = i < 3 ? 0xFF22C55E : i < 6 ? 0xFFEAB308 : 0xFFEF4444;
        p.setColor(i < count ? color : 0x33262F3C);
        canvas.drawRoundRect(x, 0, x + ledW, h, px(4), px(4), p);
      }
    }
    int px(float v) { return Math.round(v * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }

  static class MiniGaugeView extends View {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    MiniGaugeView(Context c) { super(c); }
    @Override protected void onDraw(Canvas canvas) {
      float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f - px(4);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(px(1));
      p.setColor(0x665A687A);
      canvas.drawArc(cx - r, cy - r, cx + r, cy + r, 145, 250, false, p);
      for (int i = 0; i <= 12; i++) {
        double angle = Math.toRadians(145 + i * (250f / 12));
        float inner = r - px(i % 4 == 0 ? 5 : 3);
        canvas.drawLine(cx + (float) Math.cos(angle) * inner,
            cy + (float) Math.sin(angle) * inner,
            cx + (float) Math.cos(angle) * r,
            cy + (float) Math.sin(angle) * r, p);
      }
      p.setStyle(Paint.Style.FILL);
      p.setTextAlign(Paint.Align.CENTER);
      p.setTextSize(px(5.5f));
      p.setColor(0xFF8B9BB0);
      int[] values = {0, 4, 8, 12};
      for (int i = 0; i < values.length; i++) {
        double angle = Math.toRadians(145 + i * (250f / 3));
        float labelR = r - px(8);
        canvas.drawText(Integer.toString(values[i]),
            cx + (float) Math.cos(angle) * labelR,
            cy + (float) Math.sin(angle) * labelR + px(2), p);
      }
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(px(1));
      p.setColor(0x334A5568);
      canvas.drawCircle(cx, cy, r, p);
      p.setColor(0xFFEF4444);
      p.setStrokeWidth(px(1.5f));
      p.setStrokeCap(Paint.Cap.ROUND);
      double a = Math.toRadians(210);
      Path needle = new Path();
      needle.moveTo(cx - (float) Math.cos(a) * px(3), cy - (float) Math.sin(a) * px(3));
      needle.lineTo(cx + (float) Math.cos(a) * r * 0.72f, cy + (float) Math.sin(a) * r * 0.72f);
      canvas.drawPath(needle, p);
      p.setStyle(Paint.Style.FILL);
      canvas.drawCircle(cx, cy, px(2), p);
    }
    int px(float value) { return Math.round(value * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }

  static class GForceRadarView extends View {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    float g = 0.4f;
    GForceRadarView(Context c) { super(c); }
    void setG(float value) { g = Math.max(0, Math.min(1, value)); invalidate(); }
    @Override protected void onDraw(Canvas canvas) {
      float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, r = Math.min(w, h) / 2f - px(4);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(px(2));
      p.setColor(0xFF2A3442);
      canvas.drawCircle(cx, cy, r, p);
      canvas.drawCircle(cx, cy, r * 0.5f, p);
      canvas.drawLine(cx - r, cy, cx + r, cy, p);
      canvas.drawLine(cx, cy - r, cx, cy + r, p);
      p.setStyle(Paint.Style.FILL);
      p.setTextSize(px(5));
      p.setTextAlign(Paint.Align.CENTER);
      p.setColor(0xFF64748B);
      canvas.drawText("G", cx, cy - r + px(5), p);
      canvas.drawText("G", cx, cy + r - px(1), p);
      p.setTextAlign(Paint.Align.LEFT);
      canvas.drawText("G", cx - r + px(1), cy + px(2), p);
      p.setTextAlign(Paint.Align.RIGHT);
      canvas.drawText("G", cx + r - px(1), cy + px(2), p);
      p.setStyle(Paint.Style.FILL);
      p.setColor(0xFF18C5E8);
      canvas.drawCircle(cx + r * Math.min(0.75f, g * 0.55f), cy - r * Math.min(0.55f, g * 0.3f), px(4), p);
    }
    int px(float value) { return Math.round(value * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }

  static class CivicFd1View extends View {
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Path path = new Path();
    CivicFd1View(Context c) { super(c); }
    @Override protected void onDraw(Canvas canvas) {
      float w = getWidth(), h = getHeight();
      if (w <= 0 || h <= 0) return;
      p.setStyle(Paint.Style.FILL);
      p.setColor(0x0EFFFFFF);
      p.setTextSize(h * 0.45f);
      p.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
      canvas.drawText("FD1", w * 0.15f, h * 0.55f, p);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(1);
      p.setColor(0x15FFFFFF);
      for (int i = 1; i < 8; i++) {
        canvas.drawLine(w * i / 8f, h * 0.1f, w * i / 8f, h * 0.9f, p);
        canvas.drawLine(w * 0.05f, h * i / 8f, w * 0.95f, h * i / 8f, p);
      }
      p.setColor(0xEEF8FAFC);
      p.setStrokeWidth(3);
      path.reset();
      float y0 = h * 0.65f;
      path.moveTo(w * 0.12f, y0);
      path.lineTo(w * 0.18f, y0 - h * 0.12f);
      path.lineTo(w * 0.35f, y0 - h * 0.15f);
      path.cubicTo(w * 0.45f, y0 - h * 0.35f, w * 0.55f, y0 - h * 0.35f, w * 0.62f, y0 - h * 0.20f);
      path.lineTo(w * 0.78f, y0 - h * 0.08f);
      path.lineTo(w * 0.88f, y0);
      path.lineTo(w * 0.12f, y0);
      canvas.drawPath(path, p);
      p.setStyle(Paint.Style.FILL);
      p.setColor(0xFF1E293B);
      canvas.drawCircle(w * 0.28f, y0, h * 0.10f, p);
      canvas.drawCircle(w * 0.72f, y0, h * 0.10f, p);
      p.setStyle(Paint.Style.STROKE);
      p.setColor(0xFF06B6D4);
      p.setStrokeWidth(2);
      canvas.drawCircle(w * 0.28f, y0, h * 0.10f, p);
      canvas.drawCircle(w * 0.72f, y0, h * 0.10f, p);
      p.setColor(0xFF06B6D4);
      canvas.drawLine(w * 0.52f, y0 - h * 0.30f, w * 0.60f, y0 - h * 0.42f, p);
      canvas.drawLine(w * 0.60f, y0 - h * 0.42f, w * 0.75f, y0 - h * 0.42f, p);
      canvas.drawCircle(w * 0.52f, y0 - h * 0.30f, 4, p);
    }
  }

  // ---------- now playing ----------

  String twTitle, twArtist, twAlbum;
  boolean twPlaying = true;
  final BroadcastReceiver twBtReceiver = new BroadcastReceiver() {
    @Override public void onReceive(Context c, Intent i) {
      if (i == null) return;
      String title = i.getStringExtra("title");
      if (title == null) title = i.getStringExtra("song");
      if (title == null) title = i.getStringExtra("name");
      String artist = i.getStringExtra("artist");
      String album = i.getStringExtra("album");
      if (title != null) twTitle = title;
      if (artist != null) twArtist = artist;
      if (album != null) twAlbum = album;
      if (i.hasExtra("playing")) twPlaying = i.getBooleanExtra("playing", true);
      else if (i.hasExtra("playState")) twPlaying = i.getIntExtra("playState", 1) == 1;
      else if (i.hasExtra("state")) twPlaying = i.getIntExtra("state", 1) == 1;
      showMedia();
    }
  };

  final MediaSessionManager.OnActiveSessionsChangedListener sessions = this::pickSession;

  final MediaController.Callback ctlCb = new MediaController.Callback() {
    @Override public void onPlaybackStateChanged(PlaybackState s) { showMedia(); }
    @Override public void onMetadataChanged(MediaMetadata m) { showMedia(); }
    @Override public void onSessionDestroyed() { setCtl(null); }
  };

  /** Notification access not granted yet: the music card asks for it instead. */
  boolean noMediaAccess;

  void startMedia() {
    noMediaAccess = false;
    try {
      msm.addOnActiveSessionsChangedListener(sessions, listener, ui);
      pickSession(msm.getActiveSessions(listener));
    } catch (SecurityException e) {
      noMediaAccess = true;
      setCtl(null);
    }
    IntentFilter twFilter = new IntentFilter();
    twFilter.addAction("com.tw.bt.music.info");
    twFilter.addAction("com.tw.bt.single.info");
    twFilter.addAction("com.tw.bt.avrcp.info");
    twFilter.addAction("com.tw.bt.playstate");
    try { registerReceiver(twBtReceiver, twFilter); } catch (Exception ignored) {}
    ui.post(progress);
    if (ctl == null) wakeLastPlayer();
  }

  /**
   * Car started and no music app is running: wakes up the last one through its MediaBrowserService (apps that
   * support playback resumption restore their queue and it shows on the card). If it was playing when the car was
   * turned off, sends "play" like the steering-wheel button does, so it continues where it stopped.
   */
  void wakeLastPlayer() {
    android.content.SharedPreferences sp = getSharedPreferences("home", MODE_PRIVATE);
    final String pkg = sp.getString("last_pkg", null);
    ComponentName svc = pkg == null ? null : browserService(pkg);
    if (svc == null) return;
    long off = System.currentTimeMillis() - sp.getLong("stopped_at", 0);
    final boolean autoplay = sp.getBoolean("last_playing", false) && (off > 60_000 || SystemClock.elapsedRealtime() < 5 * 60_000);
    if (browser != null) try { browser.disconnect(); } catch (Exception ignored) {}
    browser = new android.media.browse.MediaBrowser(this, svc, new android.media.browse.MediaBrowser.ConnectionCallback() {
      @Override public void onConnected() {
        try {
          MediaController c = new MediaController(Home.this, browser.getSessionToken());
          if (ctl == null) setCtl(c);
        } catch (Exception ignored) {}
        if (autoplay) ui.postDelayed(() -> {
          if (ctl != null && ctl.getPlaybackState() != null && ctl.getPlaybackState().getState() == PlaybackState.STATE_PLAYING) return;
          mediaButton(pkg, android.view.KeyEvent.KEYCODE_MEDIA_PLAY);
        }, 1500);
      }
      @Override public void onConnectionFailed() {}
    }, null);
    try { browser.connect(); } catch (Exception ignored) {}
  }

  /** Same path as the steering-wheel button: the app resumes its saved queue even with an empty player. */
  void mediaButton(String pkg, int code) {
    for (int action : new int[]{android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP}) {
      Intent i = new Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(pkg)
          .putExtra(Intent.EXTRA_KEY_EVENT, new android.view.KeyEvent(action, code));
      List<ResolveInfo> r = getPackageManager().queryBroadcastReceivers(i, 0);
      if (r != null && !r.isEmpty()) {
        i.setComponent(new ComponentName(pkg, r.get(0).activityInfo.name));
        sendBroadcast(i);
      } else if (ctl != null) {
        ctl.getTransportControls().play();
        return;
      }
    }
  }

  /** True while the head unit is routing Bluetooth (A2DP) audio, e.g. a phone streaming music. */
  @SuppressWarnings("deprecation")
  boolean btAudio() {
    try { return ((android.media.AudioManager) getSystemService(AUDIO_SERVICE)).isBluetoothA2dpOn(); }
    catch (Exception e) { return false; }
  }

  /**
   * No media session to control (typical for the head unit's own Bluetooth music app, which does not publish one):
   * sends the system media key, the same path as the steering-wheel buttons, so the Bluetooth player reacts.
   */
  void systemKey(int code) {
    android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
    try {
      am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code));
      am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code));
    } catch (Exception ignored) {}
    mediaButton("com.tw.bt", code);
  }

  void stopMedia() {
    try { msm.removeOnActiveSessionsChangedListener(sessions); } catch (Exception ignored) {}
    try { unregisterReceiver(twBtReceiver); } catch (Exception ignored) {}
    if (ctl != null) ctl.unregisterCallback(ctlCb);
    ctl = null;
    ui.removeCallbacks(progress);
  }

  void pickSession(List<MediaController> list) {
    MediaController best = null;
    if (list != null) {
      for (MediaController c : list) {
        PlaybackState s = c.getPlaybackState();
        if (s != null && s.getState() == PlaybackState.STATE_PLAYING) { best = c; break; }
      }
      if (best == null && !list.isEmpty()) best = list.get(0);
    }
    setCtl(best);
  }

  void setCtl(MediaController c) {
    if (ctl != null) ctl.unregisterCallback(ctlCb);
    ctl = c;
    if (ctl != null) ctl.registerCallback(ctlCb, ui);
    showMedia();
  }

  String shownKey;

  /** setText only when it changes (setText always requests a new layout). */
  static void setIfChanged(TextView t, CharSequence v) {
    if (!TextUtils.equals(t.getText(), v)) t.setText(v);
  }

  void showMedia() {
    if (mTitle == null) return;
    MediaMetadata m = ctl == null ? null : ctl.getMetadata();
    PlaybackState s = ctl == null ? null : ctl.getPlaybackState();
    boolean playing = s != null && s.getState() == PlaybackState.STATE_PLAYING;
    if (ctl != null && s != null && s.getState() != PlaybackState.STATE_BUFFERING && s.getState() != PlaybackState.STATE_CONNECTING) {
      android.content.SharedPreferences sp = getSharedPreferences("home", MODE_PRIVATE);
      if (sp.getBoolean("last_playing", false) != playing) sp.edit().putBoolean("last_playing", playing).apply();
    }
    bPlay.setKind(playing ? Btn.PAUSE : Btn.PLAY);
    if (ctl == null || m == null) {
      setProgress(0);
      lastArt = null;
      shownKey = null;
      if (twTitle != null && !twTitle.isEmpty()) {
        setIfChanged(mApp, getString(twPlaying ? R.string.media_playing : R.string.media_paused, "BLUETOOTH"));
        setIfChanged(mTitle, twTitle);
        setIfChanged(mArtist, TextUtils.isEmpty(twArtist) ? getString(R.string.media_bluetooth) : twArtist);
        bPlay.setKind(twPlaying ? Btn.PAUSE : Btn.PLAY);
        mArt.setImageDrawable(new Note());
        mArt.setPadding(hud(50), hud(50), hud(50), hud(50));
        mBg.setImageDrawable(null);
        return;
      }
      if (!noMediaAccess && showSaved()) return;
      mApp.setText(R.string.media_music);
      boolean bt = !noMediaAccess && btAudio();
      mTitle.setText(noMediaAccess ? R.string.media_need_access : bt ? R.string.media_bluetooth : R.string.media_nothing_playing);
      mArtist.setText(noMediaAccess ? R.string.media_tap_to_allow : bt ? R.string.media_bluetooth_hint : R.string.media_tap_to_open);
      mArt.setImageDrawable(new Note());
      mArt.setPadding(hud(50), hud(50), hud(50), hud(50));
      mBg.setImageDrawable(null);
      return;
    }
    String app = appLabel(ctl.getPackageName());
    setIfChanged(mApp, getString(playing ? R.string.media_playing : R.string.media_paused, app.toUpperCase(Locale.getDefault())));
    CharSequence title = m.getText(MediaMetadata.METADATA_KEY_TITLE);
    if (TextUtils.isEmpty(title)) title = m.getText(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
    CharSequence artist = m.getText(MediaMetadata.METADATA_KEY_ARTIST);
    if (TextUtils.isEmpty(artist)) artist = m.getText(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
    if (TextUtils.isEmpty(artist)) artist = m.getText(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
    setIfChanged(mTitle, TextUtils.isEmpty(title) ? app : title);
    setIfChanged(mArtist, TextUtils.isEmpty(artist) ? "" : artist);
    Bitmap art = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
    if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
    if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
    art = trimBars(art);
    // The artwork is set on every update (cheap); blurring the background and saving the artwork only when it changes
    String key = ctl.getPackageName() + "|" + title + "|" + artist + "|" + (art == null ? 0 : art.getWidth() * 10000 + art.getHeight());
    boolean changed = !key.equals(shownKey);
    shownKey = key;
    if (art != null) {
      mArt.setPadding(0, 0, 0, 0);
      mArt.setImageBitmap(art);
      if (changed) {
        mBg.setImageBitmap(blur(art));
        saveLast(ctl.getPackageName(), title, artist, art);
      }
      lastArt = art;
      return;
    }
    if (!changed) return;
    // No artwork (still loading or offline): use the saved one if it is the same track
    Bitmap saved = TextUtils.equals(title, getSharedPreferences("home", MODE_PRIVATE).getString("last_title", null))
        ? android.graphics.BitmapFactory.decodeFile(new File(getFilesDir(), "last_art.jpg").getPath()) : null;
    if (saved != null) {
      mArt.setPadding(0, 0, 0, 0);
      mArt.setImageBitmap(saved);
      mBg.setImageBitmap(blur(saved));
    } else {
      mArt.setPadding(hud(40), hud(40), hud(40), hud(40));
      try { mArt.setImageDrawable(getPackageManager().getApplicationIcon(ctl.getPackageName())); } catch (Exception e) { mArt.setImageDrawable(new Note()); }
      mBg.setImageDrawable(null);
      saveLast(ctl.getPackageName(), title, artist, null);
    }
    lastArt = null;
  }

  CharSequence savedTitle;

  void saveLast(String pkg, CharSequence title, CharSequence artist, Bitmap art) {
    savedTitle = title;
    getSharedPreferences("home", MODE_PRIVATE).edit()
        .putString("last_pkg", pkg)
        .putString("last_title", title == null ? "" : title.toString())
        .putString("last_artist", artist == null ? "" : artist.toString()).apply();
    final Bitmap a = art;
    new Thread(() -> {
      File f = new File(getFilesDir(), "last_art.jpg");
      if (a == null) { f.delete(); return; }
      try (java.io.FileOutputStream o = new java.io.FileOutputStream(f)) {
        Bitmap small = a.getWidth() > 400 ? Bitmap.createScaledBitmap(a, 400, 400 * a.getHeight() / a.getWidth(), true) : a;
        small.compress(Bitmap.CompressFormat.JPEG, 88, o);
      } catch (Exception ignored) {}
    }).start();
  }

  boolean showSaved() {
    android.content.SharedPreferences sp = getSharedPreferences("home", MODE_PRIVATE);
    String pkg = sp.getString("last_pkg", null), title = sp.getString("last_title", "");
    if (pkg == null || title.isEmpty() || launchIntent(pkg, null) == null) return false;
    mApp.setText(getString(R.string.media_last_played, appLabel(pkg).toUpperCase(Locale.getDefault())));
    mTitle.setText(title);
    mArtist.setText(sp.getString("last_artist", ""));
    Bitmap art = BitmapFactory.decodeFile(new File(getFilesDir(), "last_art.jpg").getPath());
    if (art != null) {
      mArt.setPadding(0, 0, 0, 0);
      mArt.setImageBitmap(art);
      mBg.setImageBitmap(blur(art));
    } else {
      mArt.setPadding(hud(40), hud(40), hud(40), hud(40));
      try { mArt.setImageDrawable(getPackageManager().getApplicationIcon(pkg)); }
      catch (Exception e) { mArt.setImageDrawable(new Note()); }
      mBg.setImageDrawable(null);
    }
    return true;
  }

  android.media.browse.MediaBrowser browser;

  void resumeLast() {
    String pkg = getSharedPreferences("home", MODE_PRIVATE).getString("last_pkg", null);
    ComponentName svc = pkg == null ? null : browserService(pkg);
    if (svc == null) { openPlayer(); return; }
    if (browser != null) try { browser.disconnect(); } catch (Exception ignored) {}
    final Runnable fallback = () -> {
      if (ctl == null || ctl.getPlaybackState() == null || ctl.getPlaybackState().getState() != PlaybackState.STATE_PLAYING)
        openPlayer();
    };
    browser = new android.media.browse.MediaBrowser(this, svc, new android.media.browse.MediaBrowser.ConnectionCallback() {
      @Override public void onConnected() {
        try {
          MediaController c = new MediaController(Home.this, browser.getSessionToken());
          setCtl(c);
          if (c.getMetadata() != null) c.getTransportControls().play();
          else mediaButton(pkg, android.view.KeyEvent.KEYCODE_MEDIA_PLAY);
        } catch (Exception ignored) {}
        ui.postDelayed(fallback, 6000);
      }
      @Override public void onConnectionFailed() { openPlayer(); }
    }, null);
    try { browser.connect(); } catch (Exception e) { openPlayer(); }
  }

  ComponentName browserService(String pkg) {
    Intent i = new Intent("android.media.browse.MediaBrowserService").setPackage(pkg);
    List<ResolveInfo> r = getPackageManager().queryIntentServices(i, 0);
    if (r == null || r.isEmpty()) return null;
    return new ComponentName(pkg, r.get(0).serviceInfo.name);
  }

  Bitmap trimSrc, trimOut;

  Bitmap trimBars(Bitmap b) {
    if (b == null) return null;
    if (b == trimSrc) return trimOut;
    trimSrc = b;
    trimOut = b;
    try {
      int w = b.getWidth(), h = b.getHeight(), top = 0, bot = h - 1;
      while (top < h / 3 && darkRow(b, top, w)) top++;
      while (bot > h * 2 / 3 && darkRow(b, bot, w)) bot--;
      if (top > h / 20 || h - 1 - bot > h / 20) trimOut = Bitmap.createBitmap(b, 0, top, w, bot - top + 1);
    } catch (Exception ignored) {}
    return trimOut;
  }

  static boolean darkRow(Bitmap b, int y, int w) {
    for (int i = 0; i < 16; i++) {
      int c = b.getPixel(w * (2 * i + 1) / 32, y);
      if (Color.red(c) + Color.green(c) + Color.blue(c) > 60) return false;
    }
    return true;
  }

  static Bitmap blur(Bitmap b) {
    try {
      Bitmap small = Bitmap.createScaledBitmap(b, 12, 12, true);
      return Bitmap.createScaledBitmap(small, 96, 96, true);
    } catch (Exception e) { return null; }
  }

  final Runnable progress = new Runnable() {
    @Override public void run() {
      float f = 0;
      long shownPos = -1, shownDur = -1;
      if (ctl != null && ctl.getMetadata() != null && ctl.getPlaybackState() != null) {
        long dur = ctl.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION);
        PlaybackState s = ctl.getPlaybackState();
        long pos = s.getPosition();
        if (s.getState() == PlaybackState.STATE_PLAYING && s.getLastPositionUpdateTime() > 0)
          pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
        if (dur > 0) { f = Math.max(0, Math.min(1, pos / (float) dur)); shownPos = Math.min(pos, dur); shownDur = dur; }
      }
      setProgress(f);
      if (mPos != null) {
        setIfChanged(mPos, shownDur > 0 ? mmss(shownPos) : "");
        setIfChanged(mDur, shownDur > 0 ? mmss(shownDur) : "");
      }
      boolean playing = ctl != null && ctl.getPlaybackState() != null
          && ctl.getPlaybackState().getState() == PlaybackState.STATE_PLAYING;
      ui.postDelayed(this, playing ? 1000 : 3000);
    }
  };

  static String mmss(long ms) {
    long t = Math.max(0, ms / 1000);
    return t >= 3600 ? String.format(Locale.US, "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60)
        : String.format(Locale.US, "%d:%02d", t / 60, t % 60);
  }

  void setProgress(float f) {
    if (mBar == null) return;
    f = Math.max(0, Math.min(1, f));
    if (Math.abs(mBar.getScaleX() - f) > 0.001f) mBar.setScaleX(f);
    updateProgressHandle();
  }

  void updateProgressHandle() {
    if (mBarBox == null || mBar == null || mProgressHandle == null || mBarBox.getWidth() == 0) return;
    float fraction = Math.max(0, Math.min(1, mBar.getScaleX()));
    mProgressHandle.setTranslationX((mBarBox.getWidth() - mProgressHandle.getWidth()) * fraction);
  }

  void openPlayer() {
    if (noMediaAccess && start(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))) return;
    if (ctl != null) {
      if (ctl.getSessionActivity() != null) {
        try { ctl.getSessionActivity().send(); return; } catch (Exception ignored) {}
      }
      if (open(ctl.getPackageName(), null)) return;
    }
    if (twTitle != null) {
      if (!open("com.tw.bt", null)) Toast.makeText(this, "Bluetooth audio (" + twTitle + ")", Toast.LENGTH_SHORT).show();
      return;
    }
    if (open("com.tw.bt", null)) return;
    if (!start(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC)))
      open("com.jancar.music", "com.jancar.music.activity.MainActivity");
  }

  // ---------- helpers ----------

  Intent launchIntent(String pkg, String act) {
    PackageManager pm = getPackageManager();
    try {
      if (!pm.getApplicationInfo(pkg, 0).enabled) return null;
    } catch (Exception e) { return null; }
    if (act != null && pm.resolveActivity(new Intent(Intent.ACTION_MAIN).setClassName(pkg, act), 0) == null) act = null;
    if (act != null) return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(pkg, act);
    return pm.getLaunchIntentForPackage(pkg);
  }

  boolean open(String pkg, String act) {
    Intent i = launchIntent(pkg, act);
    return i != null && start(i);
  }

  boolean start(Intent i) {
    try {
      i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
      startActivity(i);
      return true;
    } catch (Exception e) { return false; }
  }

  String appLabel(String pkg) {
    for (String[] f : loadFavs()) if (f != null && f[1].equals(pkg)) return f[0];
    return pmLabel(pkg);
  }

  String pmLabel(String pkg) {
    try {
      PackageManager pm = getPackageManager();
      return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
    } catch (Exception e) { return pkg; }
  }

  int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

  float hudScale() { return getResources().getDisplayMetrics().widthPixels / 1024f; }

  int hud(float px) { return Math.round(px * hudScale()); }

  TextView text(float sp, int color, String family) {
    TextView t = new TextView(this);
    t.setTextSize(sp);
    t.setTextColor(color);
    t.setTypeface(Typeface.create(family, Typeface.NORMAL));
    return t;
  }

  TextView dashboardText(float px, int color, String family) {
    TextView t = new TextView(this);
    float fontScale = getResources().getDisplayMetrics().scaledDensity / getResources().getDisplayMetrics().density;
    t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px * hudScale() * fontScale);
    t.setTextColor(color);
    t.setTypeface(Typeface.create(family, Typeface.NORMAL));
    return t;
  }

  LinearLayout glassBg(int radius) {
    LinearLayout c = new LinearLayout(this);
    c.setOrientation(LinearLayout.VERTICAL);
    GradientDrawable d = new GradientDrawable();
    d.setColor(GLASS);
    d.setCornerRadius(radius);
    d.setStroke(1, LINE);
    c.setBackground(d);
    return c;
  }

  LinearLayout panelBg(int radius) {
    LinearLayout c = new LinearLayout(this);
    c.setOrientation(LinearLayout.VERTICAL);
    c.setBackground(panelDrawable(radius));
    return c;
  }

  GradientDrawable panelDrawable(int radius) {
    GradientDrawable d = new GradientDrawable(
        GradientDrawable.Orientation.TL_BR, new int[]{0xFF161B22, 0xFF0C0F14});
    d.setCornerRadius(radius);
    d.setStroke(hud(1), 0xFF252D38);
    return d;
  }

  void clip(View v, int radius) {
    v.setOutlineProvider(new ViewOutlineProvider() {
      @Override public void getOutline(View x, Outline o) { o.setRoundRect(0, 0, x.getWidth(), x.getHeight(), radius); }
    });
    v.setClipToOutline(true);
  }

  View glow(int color, int size) {
    View g = new View(this);
    GradientDrawable d = new GradientDrawable();
    d.setGradientType(GradientDrawable.RADIAL_GRADIENT);
    d.setColors(new int[]{color, color & 0x00FFFFFF});
    d.setGradientRadius(dp(size / 2f));
    g.setBackground(d);
    return g;
  }

  FrameLayout.LayoutParams glowLp(int size, int gravity, int dx, int dy) {
    FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(size), dp(size), gravity);
    if ((gravity & Gravity.END) == Gravity.END) lp.rightMargin = -dp(dx); else lp.leftMargin = dp(dx);
    if ((gravity & Gravity.BOTTOM) == Gravity.BOTTOM) lp.bottomMargin = -dp(dy); else lp.topMargin = dp(dy);
    return lp;
  }

  /** Touch feedback: shrinks a little. */
  void press(View v) {
    v.setOnTouchListener((x, e) -> {
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN: x.animate().scaleX(0.92f).scaleY(0.92f).setDuration(70).start(); break;
        case MotionEvent.ACTION_UP:
        case MotionEvent.ACTION_CANCEL: x.animate().scaleX(1f).scaleY(1f).setDuration(110).start(); break;
      }
 return false;
    });
 }

  // ---------- drawings (no bitmaps in the APK) ----------

  /** Current position on the map: blue arrow rotated to the heading. */
  class Me extends Overlay {
    GeoPoint at;
    float bearing;
    boolean hasBearing;
    final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Point pt = new Point();
    final Path arrow = new Path();
    Me() {
      halo.setColor(0x333B82F6);
      ring.setColor(Color.WHITE);
      ring.setShadowLayer(dp(4), 0, dp(1), 0x66000000);
      fill.setColor(0xFF2563EB);
    }
    void set(Location l, float b) {
      at = new GeoPoint(l);
      if (!Float.isNaN(b)) { bearing = b; hasBearing = true; }
    }
    @Override public void draw(Canvas c, MapView mv, boolean shadow) {
      if (shadow || at == null) return;
      mv.getProjection().toPixels(at, pt);
      float r = dp(13);
      c.drawCircle(pt.x, pt.y, r * 2.6f, halo);
      c.drawCircle(pt.x, pt.y, r * 1.35f, ring);
      if (!hasBearing) { c.drawCircle(pt.x, pt.y, r, fill); return; }
      c.save();
      c.rotate(bearing, pt.x, pt.y);
      arrow.reset();
      arrow.moveTo(pt.x, pt.y - r * 1.05f);
      arrow.lineTo(pt.x + r * 0.8f, pt.y + r * 0.8f);
      arrow.lineTo(pt.x, pt.y + r * 0.35f);
      arrow.lineTo(pt.x - r * 0.8f, pt.y + r * 0.8f);
      arrow.close();
      c.drawPath(arrow, fill);
      c.restore();
    }
  }

  /** Round media button drawn in code. */
  static class Btn extends View {
    static final int PREV = 0, PLAY = 1, PAUSE = 2, NEXT = 3;
    int kind;
    final boolean playButton;
    final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    final Path path = new Path();
    Btn(Context c, int kind, boolean filled) {
      super(c);
      this.kind = kind;
      playButton = filled;
      p.setColor(filled ? 0xFFE62434 : Color.WHITE);
      bg.setColor(0xFF232B36);
      setClickable(true);
    }
    void setKind(int k) { if (k != kind) { kind = k; invalidate(); } }
    @Override protected void onDraw(Canvas c) {
      float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2;
      p.setColor(Color.WHITE);
      bg.setStyle(Paint.Style.FILL);
      bg.setColor(playButton ? 0xFFE62434 : 0xFF232B36);
      c.drawCircle(w / 2, h / 2, r - px(1), bg);
      bg.setStyle(Paint.Style.STROKE);
      bg.setStrokeWidth(px(playButton ? 2 : 1));
      bg.setColor(playButton ? 0xFFE62434 : 0xFF35404D);
      c.drawCircle(w / 2, h / 2, r - px(playButton ? 1 : 0.5f), bg);
      bg.setStyle(Paint.Style.FILL);
      c.save();
      c.translate(r * 0.5f, r * 0.5f);
      if (kind == PREV) {
        p.setStyle(Paint.Style.FILL);
        c.drawRect(r * 0.15f, r * 0.25f, r * 0.25f, r * 0.75f, p);
        path.reset();
        path.moveTo(r * 0.75f, r * 0.2f);
        path.lineTo(r * 0.35f, r * 0.5f);
        path.lineTo(r * 0.75f, r * 0.8f);
        path.close();
        c.drawPath(path, p);
      } else if (kind == NEXT) {
        p.setStyle(Paint.Style.FILL);
        c.drawRect(r * 0.75f, r * 0.25f, r * 0.85f, r * 0.75f, p);
        path.reset();
        path.moveTo(r * 0.25f, r * 0.2f);
        path.lineTo(r * 0.65f, r * 0.5f);
        path.lineTo(r * 0.25f, r * 0.8f);
        path.close();
        c.drawPath(path, p);
      } else if (kind == PLAY) {
        p.setStyle(Paint.Style.FILL);
        path.reset();
        path.moveTo(r * 0.3f, r * 0.2f);
        path.lineTo(r * 0.3f, r * 0.8f);
        path.lineTo(r * 0.7f, r * 0.5f);
        path.close();
        c.drawPath(path, p);
      } else if (kind == PAUSE) {
        p.setStyle(Paint.Style.FILL);
        c.drawRect(r * 0.3f, r * 0.3f, r * 0.4f, r * 0.7f, p);
        c.drawRect(r * 0.6f, r * 0.3f, r * 0.7f, r * 0.7f, p);
      }
      c.restore();
    }
    int px(float value) { return Math.round(value * getResources().getDisplayMetrics().widthPixels / 1024f); }
  }
}