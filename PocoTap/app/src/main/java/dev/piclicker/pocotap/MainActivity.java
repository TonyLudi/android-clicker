package dev.piclicker.pocotap;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Point;
import android.graphics.Rect;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Switch;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.MotionEvent;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.time.format.DateTimeParseException;

public class MainActivity extends Activity {
    private static final String DEFAULT_TIME = "06:59:59.900";
    private static final int PICK_AREA = 1;
    private static final int CONSENT = 2;
    private Bundle requestedClip;
    private Switch recordClip;
    private LinearLayout tools;
    private EditText x, y, right, bottom, time;
    private TextView status;
    private Button timingTest;
    private long testTarget;
    private long downOffset;
    private String testResult = "";
    private SharedPreferences values;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            TapService service = TapService.connected;
            String state = service == null ? "Enable " + getString(R.string.app_name) + " in Accessibility to begin." : service.status;
            if (testTarget != 0 && (service == null || !service.waitingOrSending())) {
                if (service == null || !service.submitted(testTarget)) {
                    testTarget = 0;
                    testResult = "";
                } else if (System.currentTimeMillis() - testTarget > 6_000) {
                    testTarget = 0;
                    testResult = "\nNo touch recorded on the test button.";
                }
            }
            String clip = ClipService.status;
            if (clip.isEmpty()) clip = values.getString("lastClip", "");
            status.setText(state + testResult + (clip.isEmpty() ? "" : "\n" + clip));
            handler.postDelayed(this, 400);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        values = getSharedPreferences("coordinates", MODE_PRIVATE);
        // Build 12 already ran the .650 migration, but could retain a saved .700.
        if (!values.getBoolean("migratedTime16", false)) {
            SharedPreferences.Editor update = values.edit().putBoolean("migratedTime16", true);
            String saved = values.getString("time", "");
            if ("06:59:59.700".equals(saved) || "06:59:59.650".equals(saved)) update.remove("time");
            update.apply();
        }
        setContentView(R.layout.main);
        requestedClip = state == null ? null : state.getBundle("requestedClip");
        recordClip = findViewById(R.id.record_clip);
        recordClip.setChecked(values.getBoolean("recordClip", false));
        recordClip.setOnCheckedChangeListener((button, enabled) -> {
            values.edit().putBoolean("recordClip", enabled).apply();
            if (!enabled) ClipService.cancel();
        });
        time = findViewById(R.id.time);
        time.setText(values.getString("time", DEFAULT_TIME));
        x = findViewById(R.id.left);
        right = findViewById(R.id.right);
        y = findViewById(R.id.top);
        bottom = findViewById(R.id.bottom);
        Point size = screen();
        TapArea preset = TapArea.continuePreset(size.x, size.y);
        // Start with Continue on upgrade. Keep subsequent choices per screen orientation.
        String key = areaKey();
        setArea(new TapArea(values.getInt(key + "left", preset.left), values.getInt(key + "top", preset.top),
                values.getInt(key + "right", preset.right), values.getInt(key + "bottom", preset.bottom)));
        tools = findViewById(R.id.tools);
        timingTest = findViewById(R.id.measure);
        status = findViewById(R.id.status);
        setToolsOpen(state != null && state.getBoolean("toolsOpen"));
        findViewById(R.id.disclosure).setOnClickListener(v -> {
            if (testTarget != 0 && tools.getVisibility() == View.VISIBLE) {
                tell("Finish or cancel the timing test first.");
                return;
            }
            setToolsOpen(tools.getVisibility() != View.VISIBLE);
        });
        findViewById(R.id.accessibility).setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        findViewById(R.id.preset).setOnClickListener(v -> {
            Point current = screen();
            if (current.x >= current.y) {
                tell("Use portrait orientation for the SmartPLAY Continue preset.");
                return;
            }
            TapArea area = TapArea.continuePreset(current.x, current.y);
            setArea(area);
            saveArea(area);
        });
        findViewById(R.id.picker).setOnClickListener(v -> openPicker());
        findViewById(R.id.rehearse).setOnClickListener(v -> arm(true));
        findViewById(R.id.arm).setOnClickListener(v -> arm(false));
        findViewById(R.id.cancel).setOnClickListener(v -> {
            if (TapService.connected != null) TapService.connected.cancel("Timer cancelled.");
            testTarget = 0;
            testResult = "";
        });
        timingTest.setOnClickListener(view -> startTimingTest());
        timingTest.setOnTouchListener((view, event) -> recordTimingTest(event));
    }

    private void setToolsOpen(boolean open) {
        tools.setVisibility(open ? View.VISIBLE : View.GONE);
        ((Button) findViewById(R.id.disclosure)).setText(open ? "Setup and tests  ▴" : "Setup and tests  ▾");
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBundle("requestedClip", requestedClip);
        out.putBoolean("toolsOpen", tools.getVisibility() == View.VISIBLE);
    }

    private Point screen() {
        Point size = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(size);
        return size;
    }

    private String areaKey() {
        Point size = screen();
        return "area." + size.x + "x" + size.y + ".";
    }

    private void setArea(TapArea area) {
        x.setText(Integer.toString(area.left));
        right.setText(Integer.toString(area.right));
        y.setText(Integer.toString(area.top));
        bottom.setText(Integer.toString(area.bottom));
    }

    private void saveArea(TapArea area) {
        String key = areaKey();
        values.edit().putInt(key + "left", area.left).putInt(key + "right", area.right)
                .putInt(key + "top", area.top).putInt(key + "bottom", area.bottom).apply();
    }

    private TapArea readArea() {
        int left = Integer.parseInt(x.getText().toString().trim());
        int top = Integer.parseInt(y.getText().toString().trim());
        String lastX = right.getText().toString().trim();
        String lastY = bottom.getText().toString().trim();
        TapArea area = new TapArea(left, top, lastX.isEmpty() ? left : Integer.parseInt(lastX),
                lastY.isEmpty() ? top : Integer.parseInt(lastY));
        Point size = screen();
        area.validate(size.x, size.y);
        return area;
    }

    private void openPicker() {
        Point size = screen();
        Intent intent = new Intent(this, AreaPickerActivity.class)
                .putExtra("width", size.x).putExtra("height", size.y);
        try {
            intent.putExtra("bounds", readArea().bounds());
        } catch (IllegalArgumentException ignored) {
            // An incomplete manual entry can be replaced by drawing a new area.
        }
        startActivityForResult(intent, PICK_AREA);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == CONSENT) {
            Bundle pending = requestedClip;
            requestedClip = null;
            if (pending == null) return;
            if (result != RESULT_OK || data == null || !recordClip.isChecked()) {
                tell("Recording declined. No new tap was armed.");
                return;
            }
            boolean rehearsal = pending.getBoolean("rehearsal");
            long target = rehearsal ? System.currentTimeMillis() + 15_000 : pending.getLong("target");
            if (target - System.currentTimeMillis() < ClipWindow.BEFORE) {
                tell("Too close to capture the full lead-in. Choose a later time and arm again.");
                return;
            }
            try {
                armValidated(TapArea.from(pending.getIntArray("bounds")), pending.getString("clock"),
                        target, rehearsal, data);
            } catch (RuntimeException e) {
                tell("Could not arm: " + e.getMessage());
            }
            return;
        }
        if (request == PICK_AREA && result == RESULT_OK && data != null) {
            Point size = screen();
            if (size.x != data.getIntExtra("width", 0) || size.y != data.getIntExtra("height", 0)) {
                tell("Display size changed. Please select the area again.");
                return;
            }
            TapArea area = TapArea.from(data.getIntArrayExtra("bounds"));
            setArea(area);
            saveArea(area);
        }
    }

    private void startTimingTest() {
        Rect visible = new Rect();
        if (!timingTest.getLocalVisibleRect(visible)) return;
        int[] origin = new int[2];
        timingTest.getLocationOnScreen(origin);
        long target = System.currentTimeMillis() + 15_000;
        TapService service = TapService.connected;
        if (service == null) {
            tell("Enable " + getString(R.string.app_name) + " in Accessibility, then return here.");
            return;
        }
        try {
            int centerX = origin[0] + visible.centerX();
            int centerY = origin[1] + visible.centerY();
            service.arm(centerX, centerY, centerX, centerY, target, true);
            testTarget = target;
            testResult = "\nLeave this screen open and the button untouched.";
        } catch (IllegalArgumentException | IllegalStateException e) {
            tell(e.getMessage());
        }
    }

    private boolean recordTimingTest(MotionEvent event) {
        if (testTarget == 0) return false;
        // MotionEvent timestamps use uptime. Convert to local wall time at delivery.
        long offset = System.currentTimeMillis() - testTarget
                - (SystemClock.uptimeMillis() - event.getEventTime());
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (TapService.connected == null || !TapService.connected.submitted(testTarget)) {
                if (TapService.connected != null) TapService.connected.cancel("Timing test cancelled.");
                testResult = "\nButton touched before the test tap. Start another measurement.";
                testTarget = 0;
                return true;
            }
            downOffset = offset;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            testResult = "\nTouch down: " + downOffset + " ms, touch up: " + offset
                    + " ms from target.";
            testTarget = 0;
        }
        return true;
    }

    private void arm(boolean rehearsal) {
        TapService service = TapService.connected;
        if (service == null) {
            tell("Enable " + getString(R.string.app_name) + " in Accessibility, then return here.");
            return;
        }
        try {
            TapArea area = readArea();
            String clock = time.getText().toString().trim();
            long now = System.currentTimeMillis();
            long target = rehearsal ? now + 15_000 : TapTime.next(clock, now);
            if (recordClip.isChecked()) {
                if (requestedClip != null) return;
                if (!rehearsal && target - now < ClipWindow.BEFORE) {
                    tell("Choose a later time for the five-second recording lead-in.");
                    return;
                }
                MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
                Intent capture = Build.VERSION.SDK_INT >= 34
                        ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                        : manager.createScreenCaptureIntent();
                requestedClip = new Bundle();
                requestedClip.putIntArray("bounds", area.bounds());
                requestedClip.putString("clock", clock);
                requestedClip.putLong("target", target);
                requestedClip.putBoolean("rehearsal", rehearsal);
                try {
                    startActivityForResult(capture, CONSENT);
                } catch (RuntimeException e) {
                    requestedClip = null;
                    tell("Android could not open screen recording consent.");
                }
            } else {
                armValidated(area, clock, target, rehearsal, null);
            }
        } catch (DateTimeParseException e) {
            tell("Use 24-hour time with milliseconds, for example " + DEFAULT_TIME + ".");
        } catch (NumberFormatException e) {
            tell("Enter whole numbers for X and Y.");
        } catch (IllegalArgumentException | IllegalStateException e) {
            tell(e.getMessage());
        }
    }

    private void armValidated(TapArea area, String clock, long target, boolean rehearsal, Intent consent) {
        TapService service = TapService.connected;
        if (service == null) throw new IllegalStateException("Enable Smarter Player in Accessibility.");
        service.arm(area.left, area.top, area.right, area.bottom, target, rehearsal);
        if (consent != null) {
            try {
                ClipService.schedule(this, target, consent);
            } catch (RuntimeException e) {
                service.cancel("Tap cancelled. Recording could not be scheduled.");
                throw new IllegalStateException(service.status, e);
            }
        }
        testTarget = 0;
        testResult = "";
        saveArea(area);
        if (!rehearsal) values.edit().putString("time", clock).apply();
        ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(time.getWindowToken(), 0);
        tell(service.status);
    }

    private void tell(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
    @Override protected void onResume() {
        super.onResume();
        refresh.run();
    }
    @Override protected void onPause() {
        if (testTarget != 0) {
            if (TapService.connected != null) TapService.connected.cancel("Timing test closed.");
            testTarget = 0;
            testResult = "";
        }
        handler.removeCallbacks(refresh);
        super.onPause();
    }
}
