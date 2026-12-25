package com.jiadaoz22.pdfwatermark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;
import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.text.PDFTextStripper;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * On-device checks for the watermark engine. Outputs are copied to the app's
 * external files dir so they can be pulled and inspected after the run.
 */
@RunWith(AndroidJUnit4.class)
public class PdfEngineInstrumentedTest {

    private static final String TEXT = "仅供本人保租房申请";

    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    private File copyAsset(String name, File dstDir) throws IOException {
        File dst = new File(dstDir, name);
        // Test APK assets, not the target app's assets. Use the raw stream from
        // the asset path resolved by the test context.
        try (InputStream in = InstrumentationRegistry.getInstrumentation()
                .getContext().getAssets().open(name);
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
        }
        return dst;
    }

    @Test
    public void watermarksCjkTextOnSamplePdfs() throws Exception {
        Context ctx = context();
        PDFBoxResourceLoader.init(ctx);
        File outDir = new File(ctx.getExternalFilesDir(null), "pdfwm-test");
        assertTrue(outDir.isDirectory() || outDir.mkdirs());
        String[] names = {"report.pdf", "cjk.pdf", "rotated.pdf"};
        for (String name : names) {
            File in = copyAsset(name, ctx.getCacheDir());
            File out = new File(outDir, name.replace(".pdf", "-wm.pdf"));
            if (out.exists() && !out.delete()) {
                throw new IOException("cannot clear " + out);
            }
            int pages = PdfEngine.watermark(in, out, TEXT, null);
            assertTrue(name + ": expected at least one page", pages >= 1);
            try (PDDocument doc = PDDocument.load(out)) {
                assertEquals(name + ": page count changed", pages, doc.getNumberOfPages());
                PDFTextStripper stripper = new PDFTextStripper();
                String text = stripper.getText(doc);
                assertTrue(name + ": body text lost", text.contains("Quarterly Report"));
            }
            assertTrue(name + ": output too small", out.length() > 1000);
        }
    }

    @Test
    public void cancellationStopsBeforeWritingOutput() throws Exception {
        Context ctx = context();
        PDFBoxResourceLoader.init(ctx);
        File in = copyAsset("report.pdf", ctx.getCacheDir());
        File out = new File(ctx.getCacheDir(), "should-not-exist.pdf");
        if (out.exists()) {
            assertTrue(out.delete());
        }
        PdfEngine.Callback cancelImmediately = new PdfEngine.Callback() {
            @Override
            public boolean isCancelled() {
                return true;
            }

            @Override
            public void onProgress(int pageDone, int pageTotal) {
            }
        };
        try {
            PdfEngine.watermark(in, out, TEXT, cancelImmediately);
            fail("cancelled job must throw");
        } catch (PdfEngine.CancelledException expected) {
            assertFalse("no output should be written when cancelled", out.exists());
        }
    }
}
