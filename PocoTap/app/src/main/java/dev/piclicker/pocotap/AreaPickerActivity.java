package dev.piclicker.pocotap;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class AreaPickerActivity extends Activity {
    private static final int PICK_IMAGE = 1;
    private ScreenMap map;
    private int width, height;
    private Uri screenshot;
    private final ExecutorService loader = Executors.newSingleThreadExecutor();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.area_picker);
        width = getIntent().getIntExtra("width", 0);
        height = getIntent().getIntExtra("height", 0);
        if (width <= 0 || height <= 0) { finish(); return; }
        int[] bounds = state == null ? getIntent().getIntArrayExtra("bounds") : state.getIntArray("bounds");
        map = findViewById(R.id.map);
        map.configure(width, height, bounds == null ? null : TapArea.from(bounds), this::showCoordinates);
        showCoordinates();
        findViewById(R.id.load).setOnClickListener(v -> startActivityForResult(
                new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), PICK_IMAGE));
        findViewById(R.id.back).setOnClickListener(v -> finish());
        findViewById(R.id.apply).setOnClickListener(v -> {
            setResult(RESULT_OK, new Intent().putExtra("bounds", map.selection().bounds())
                    .putExtra("width", width).putExtra("height", height));
            finish();
        });
        if (state != null && state.getString("image") != null) load(Uri.parse(state.getString("image")));
    }

    private void showCoordinates() {
        TapArea area = map.selection();
        String text = area == null ? "Choose an area" : "X  " + area.left + "–" + area.right
                + "     Y  " + area.top + "–" + area.bottom;
        ((TextView) findViewById(R.id.coordinates)).setText(text + "   ·   " + width + " × " + height + " px");
        findViewById(R.id.apply).setEnabled(area != null);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_IMAGE && result == RESULT_OK && data != null && data.getData() != null) load(data.getData());
    }

    private void load(Uri uri) {
        Button button = findViewById(R.id.load);
        button.setEnabled(false);
        loader.execute(() -> {
            try {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                try (InputStream stream = getContentResolver().openInputStream(uri)) {
                    BitmapFactory.decodeStream(stream, null, opts);
                }
                if (opts.outWidth < 1 || opts.outHeight < 1
                        || Math.abs((double) opts.outWidth * height / ((double) opts.outHeight * width) - 1) > 0.002) {
                    throw new IOException("Choose a full-screen screenshot with this phone’s aspect ratio.");
                }
                opts.inJustDecodeBounds = false;
                opts.inSampleSize = 1;
                while (Math.max(opts.outWidth, opts.outHeight) / opts.inSampleSize > 2400) opts.inSampleSize *= 2;
                Bitmap image;
                try (InputStream stream = getContentResolver().openInputStream(uri)) {
                    image = BitmapFactory.decodeStream(stream, null, opts);
                }
                if (image == null) throw new IOException("Could not open this image.");
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    screenshot = uri;
                    map.setScreenshot(image);
                    button.setEnabled(true);
                });
            } catch (IOException | RuntimeException e) {
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing()) return;
                    button.setEnabled(true);
                    Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (map != null && map.selection() != null) out.putIntArray("bounds", map.selection().bounds());
        if (screenshot != null) out.putString("image", screenshot.toString());
    }

    @Override protected void onDestroy() { loader.shutdownNow(); super.onDestroy(); }
}
