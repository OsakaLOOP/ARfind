package com.arfind.lab;

import android.content.Context;
import android.graphics.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.arfind.lab.spatial.Transform;
import com.arfind.lab.vision.LightGlueEngine;
import com.arfind.lab.vision.model.Features;
import com.arfind.lab.vision.model.Observation;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.opencv.android.OpenCVLoader;
import java.io.InputStream;
import java.util.List;
import static org.junit.Assert.*;

/** 现行架构下的多后端推理诊断测试，检查 CPU 与 XNNPACK 一致性与耗时。 */
@RunWith(AndroidJUnit4.class)
public final class InferenceDiagnosticTest {
    @Test
    public void cpuAndXnnpackProduceConsistentFeatures() throws Exception {
        assertTrue(OpenCVLoader.initLocal());
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context tests = InstrumentationRegistry.getInstrumentation().getContext();
        Bitmap bitmap;
        try (InputStream in = tests.getAssets().open("scene.jpg")) {
            bitmap = BitmapFactory.decodeStream(in);
        }
        assertNotNull(bitmap);
        Bitmap small = Bitmap.createScaledBitmap(bitmap, 640, 480, true);
        int[] pixels = new int[640 * 480];
        small.getPixels(pixels, 0, 640, 0, 0, 640, 480);
        byte[] gray = new byte[pixels.length];
        for (int i = 0; i < pixels.length; i++) gray[i] = (byte) Color.red(pixels[i]);
        Observation sample = new Observation(1_000_000_000L, 640, 480, gray, 500, 500, 320, 240, Transform.identity());

        Features cpuFeatures;
        try (LightGlueEngine cpu = new LightGlueEngine(context, LightGlueEngine.Backend.CPU)) {
            cpuFeatures = cpu.extract(sample);
            assertTrue(cpuFeatures.keypoints.length >= 100);
        }
        try (LightGlueEngine xnn = new LightGlueEngine(context, LightGlueEngine.Backend.XNNPACK)) {
            Features xnnFeatures = xnn.extract(sample);
            List<LightGlueEngine.Match> matches = xnn.match(cpuFeatures, xnnFeatures);
            assertTrue("CPU 与 XNNPACK 特征匹配数过低: " + matches.size(), matches.size() > cpuFeatures.keypoints.length * 0.7);
        }
        bitmap.recycle();
        small.recycle();
    }
}
