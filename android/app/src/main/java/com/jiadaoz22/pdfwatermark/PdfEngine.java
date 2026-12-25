package com.jiadaoz22.pdfwatermark;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.util.Log;

import com.tom_roush.pdfbox.pdmodel.PDDocument;
import com.tom_roush.pdfbox.pdmodel.PDPage;
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream;
import com.tom_roush.pdfbox.pdmodel.PDPageTree;
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle;
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException;
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Renders the tiled, rotated watermark text with Android's own Canvas (so any
 * CJK text uses the system font) and stamps it as a transparent PNG over every
 * page of an existing PDF with PDFBox-Android. Vector fonts are never embedded
 * into the output, which keeps arbitrary user text working offline.
 */
public final class PdfEngine {

    private static final String TAG = "PdfEngine";
    public static final float ANGLE_DEG = 45f;
    public static final float OPACITY = 0.16f;
    private static final int WATERMARK_RGB = 0x808080;

    private PdfEngine() {
    }

    /** Thrown when work is cancelled by the user or because the task is gone. */
    public static final class CancelledException extends IOException {
        public CancelledException() {
            super("cancelled");
        }
    }

    /** Thrown when the source PDF needs a password. */
    public static final class EncryptedPdfException extends IOException {
        public EncryptedPdfException(Throwable cause) {
            super("password-protected PDF", cause);
        }
    }

    public interface Callback {
        boolean isCancelled();

        void onProgress(int pageDone, int pageTotal);
    }

    /**
     * Watermarks {@code input} into {@code output}. Returns the page count.
     * The caller owns both files; this method never touches any other path.
     */
    public static int watermark(File input, File output, String rawText, Callback callback)
            throws IOException {
        String text = rawText == null ? "" : rawText.replace('\n', ' ').replace('\r', ' ').trim();
        if (text.isEmpty()) {
            throw new IOException("empty watermark text");
        }
        PDDocument doc;
        try {
            doc = PDDocument.load(input);
        } catch (InvalidPasswordException e) {
            throw new EncryptedPdfException(e);
        }
        try {
            PDPageTree pages = doc.getPages();
            int total = pages.getCount();
            for (int i = 0; i < total; i++) {
                checkCancelled(callback);
                PDPage page = pages.get(i);
                addWatermarkToPage(doc, page, text);
                if (callback != null) {
                    callback.onProgress(i + 1, total);
                }
            }
            doc.save(output);
            return total;
        } finally {
            try {
                doc.close();
            } catch (IOException e) {
                Log.w(TAG, "close failed", e);
            }
        }
    }

    private static void checkCancelled(Callback callback) throws CancelledException {
        if ((callback != null && callback.isCancelled())
                || Thread.currentThread().isInterrupted()) {
            throw new CancelledException();
        }
    }

    private static void addWatermarkToPage(PDDocument doc, PDPage page, String text)
            throws IOException {
        PDRectangle box = page.getCropBox();
        if (box == null) {
            box = page.getMediaBox();
        }
        float rawW = box.getWidth();
        float rawH = box.getHeight();
        if (rawW <= 1f || rawH <= 1f) {
            return;
        }
        int rot = ((page.getRotation() % 360) + 360) % 360;
        boolean swap = rot == 90 || rot == 270;
        float visualW = swap ? rawH : rawW;
        float visualH = swap ? rawW : rawH;

        float scale = Math.min(2.0f, 1600f / Math.max(visualW, visualH));
        int pw = Math.max(8, Math.round(visualW * scale));
        int ph = Math.max(8, Math.round(visualH * scale));

        Bitmap overlay = buildOverlay(pw, ph, text);
        try {
            if (rot != 0) {
                Matrix matrix = new Matrix();
                matrix.postRotate(-rot);
                Bitmap rotated = Bitmap.createBitmap(overlay, 0, 0, pw, ph, matrix, true);
                if (rotated != overlay) {
                    overlay.recycle();
                    overlay = rotated;
                }
            }
            if (overlay.getWidth() * overlay.getHeight() > 8000 * 8000) {
                throw new IOException("page is too large to watermark");
            }
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            if (!overlay.compress(Bitmap.CompressFormat.PNG, 100, png)) {
                throw new IOException("could not encode watermark image");
            }
            PDImageXObject image =
                    PDImageXObject.createFromByteArray(doc, png.toByteArray(), "watermark");
            try (PDPageContentStream stream = new PDPageContentStream(
                    doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
                stream.drawImage(image, box.getLowerLeftX(), box.getLowerLeftY(), rawW, rawH);
            }
        } finally {
            if (!overlay.isRecycled()) {
                overlay.recycle();
            }
        }
    }

    /**
     * Draws the tiled watermark on a transparent ARGB bitmap sized pw x ph.
     * Negative rotation is "up-right" on screen; the PDF is y-up, but the bitmap
     * is drawn image-upright, so the same orientation is preserved in the PDF.
     */
    static Bitmap buildOverlay(int pw, int ph, String text) {
        Bitmap bitmap = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(Color.TRANSPARENT);
        Canvas canvas = new Canvas(bitmap);

        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(Typeface.DEFAULT);
        paint.setColor(WATERMARK_RGB);
        paint.setAlpha(Math.round(OPACITY * 255f));
        paint.setTextAlign(Paint.Align.LEFT);
        float fontSize = Math.max(10f, Math.min(pw, ph) * 0.09f);
        paint.setTextSize(fontSize);

        float textWidth = paint.measureText(text);
        float stepX = Math.max(textWidth + fontSize * 1.6f, fontSize * 3.0f);
        float stepY = fontSize * 2.4f;
        float radius = (float) Math.hypot(pw, ph) / 2f + stepX;

        canvas.save();
        canvas.translate(pw / 2f, ph / 2f);
        canvas.rotate(-ANGLE_DEG);
        int row = 0;
        for (float y = -radius; y <= radius; y += stepY) {
            float offset = (row % 2 == 0) ? 0f : stepX / 2f;
            for (float x = -radius - offset; x <= radius; x += stepX) {
                canvas.drawText(text, x, y, paint);
            }
            row++;
        }
        canvas.restore();
        return bitmap;
    }
}
