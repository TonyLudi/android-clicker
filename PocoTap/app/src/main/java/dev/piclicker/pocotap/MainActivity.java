package dev.piclicker.pocotap;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.time.format.DateTimeParseException;

public class MainActivity extends Activity {
    private static final String DEFAULT_TIME = "06:59:59.900";
    private LinearLayout form;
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
            status.setText(state + testResult);
            handler.postDelayed(this, 400);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        values = getSharedPreferences("coordinates", MODE_PRIVATE);
        if (!values.getBoolean("updatedDefaultTime", false)) {
            SharedPreferences.Editor update = values.edit().putBoolean("updatedDefaultTime", true);
            if ("06:59:59.650".equals(values.getString("time", null))) {
                update.remove("time");
            }
            update.apply();
        }
        ScrollView scroll = new ScrollView(this);
        form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setFocusableInTouchMode(true);
        int pad = Math.round(18 * getResources().getDisplayMetrics().density);
        form.setPadding(pad, pad, pad, pad);
        scroll.addView(form);
        setContentView(scroll);
        button("Open accessibility settings", () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        button("Use SmartPLAY Continue area", this::fillContinueArea);
        x = field("Left X (pixels)", "x", "", InputType.TYPE_CLASS_NUMBER);
        y = field("Top Y (pixels)", "y", "", InputType.TYPE_CLASS_NUMBER);
        right = field("Right X (blank uses left X)", "right", "", InputType.TYPE_CLASS_NUMBER);
        bottom = field("Bottom Y (blank uses top Y)", "bottom", "", InputType.TYPE_CLASS_NUMBER);
        time = field("Hong Kong time (HH:mm:ss.SSS)", "time", DEFAULT_TIME,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        button("Rehearse in 15 seconds", () -> arm(true));
        button("Arm next scheduled tap", () -> arm(false));
        button("Cancel timer", () -> {
            if (TapService.connected != null) TapService.connected.cancel("Timer cancelled.");
            testTarget = 0;
            testResult = "";
        });
        timingTest = new Button(this);
        timingTest.setText("Measure a tap on this button in 15 seconds");
        form.addView(timingTest);
        timingTest.setOnClickListener(view -> startTimingTest());
        timingTest.setOnTouchListener((view, event) -> recordTimingTest(event));
        status = new TextView(this);
        form.addView(status);
    }

    private void fillContinueArea() {
        Point screen = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(screen);
        if (screen.x >= screen.y) {
            tell("Use portrait orientation for the SmartPLAY preset.");
            return;
        }
        // Inset from the button edges in the supplied 720 x 1600 screenshot.
        x.setText(String.valueOf(Math.round(screen.x * (80f / 720))));
        right.setText(String.valueOf(Math.round(screen.x * (640f / 720))));
        y.setText(String.valueOf(Math.round(screen.y * (1435f / 1600))));
        bottom.setText(String.valueOf(Math.round(screen.y * (1490f / 1600))));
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

    private EditText field(String label, String key, String fallback, int inputType) {
        TextView title = new TextView(this);
        title.setText(label);
        form.addView(title);
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setInputType(inputType);
        input.setText(values.getString(key, fallback));
        form.addView(input);
        return input;
    }

    private void button(String title, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setOnClickListener(view -> action.run());
        form.addView(button);
    }

    private void arm(boolean rehearsal) {
        TapService service = TapService.connected;
        if (service == null) {
            tell("Enable " + getString(R.string.app_name) + " in Accessibility, then return here.");
            return;
        }
        try {
            String sx = x.getText().toString().trim();
            String sy = y.getText().toString().trim();
            String clock = time.getText().toString().trim();
            long now = System.currentTimeMillis();
            long target = rehearsal ? now + 15_000 : TapTime.next(clock, now);
            String sr = right.getText().toString().trim();
            String sb = bottom.getText().toString().trim();
            int leftX = Integer.parseInt(sx);
            int topY = Integer.parseInt(sy);
            service.arm(leftX, topY, sr.isEmpty() ? leftX : Integer.parseInt(sr),
                    sb.isEmpty() ? topY : Integer.parseInt(sb), target, rehearsal);
            testTarget = 0;
            testResult = "";
            values.edit().putString("x", sx).putString("y", sy).putString("right", sr)
                    .putString("bottom", sb).putString("time", clock).apply();
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(time.getWindowToken(), 0);
            tell(service.status);
        } catch (DateTimeParseException e) {
            tell("Use 24-hour time with milliseconds, for example " + DEFAULT_TIME + ".");
        } catch (NumberFormatException e) {
            tell("Enter whole numbers for X and Y.");
        } catch (IllegalArgumentException | IllegalStateException e) {
            tell(e.getMessage());
        }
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
