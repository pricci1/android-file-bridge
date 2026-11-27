package dev.uribridge;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LayoutTest {
    @Test public void compactLayoutKeepsTheInputAndActionsVisible() throws Exception {
        render("light");
    }

    @Test @Config(qualifiers = "w360dp-h800dp-night-mdpi")
    public void darkLayoutKeepsTheInputAndActionsVisible() throws Exception {
        render("dark");
    }

    @Test public void largeSystemTypeRemainsReachable() throws Exception {
        org.robolectric.RuntimeEnvironment.setFontScale(2f);
        try { render("large-type"); }
        finally { org.robolectric.RuntimeEnvironment.setFontScale(1f); }
    }

    private void render(String name) throws Exception {
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity activity = controller.get();
            BridgeModel model = org.robolectric.util.ReflectionHelpers.getField(activity, "model");
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (model.busy && System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle();
                Thread.sleep(10);
            }
            shadowOf(Looper.getMainLooper()).idle();
            View root = activity.getWindow().getDecorView();
            root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, 360, 800);
            EditText input = activity.findViewById(R.id.uri_input);
            assertNotNull(input);
            assertTrue(input.isShown());
            assertTrue(activity.findViewById(R.id.import_uri).isShown());
            assertTrue(input.getWidth() > 0);
            Bitmap bitmap = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888);
            root.draw(new Canvas(bitmap));
            File directory = new File(System.getProperty("uribridge.screenshots"));
            assertTrue(directory.isDirectory() || directory.mkdirs());
            try (FileOutputStream output = new FileOutputStream(new File(directory, name + ".png"))) {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output));
            }
            bitmap.recycle();
        }
    }
}
