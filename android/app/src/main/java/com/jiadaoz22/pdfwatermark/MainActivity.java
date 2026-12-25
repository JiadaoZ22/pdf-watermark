package com.jiadaoz22.pdfwatermark;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.documentfile.provider.DocumentFile;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single-screen, permission-free PDF watermarker.
 *
 * <p>Design rules enforced here:
 * <ul>
 *   <li>No storage permissions: inputs come from the system document picker's
 *       per-item grant, or from the single folder tree the user explicitly picked.</li>
 *   <li>No INTERNET permission and no network code.</li>
 *   <li>No Service / JobScheduler / WorkManager: every job lives only in this
 *       Activity's executor, is cancelled in {@link #onDestroy()} and its temp
 *       files are removed. Swiping the app from Recents therefore leaves no
 *       background work running.</li>
 * </ul>
 */
public class MainActivity extends AppCompatActivity {

    private static final String TAG = "PdfWatermark";
    private static final String OUT_SUBDIR = "PDF-Watermark";
    private static final String OUT_REL_PATH = Environment.DIRECTORY_DOWNLOADS + "/" + OUT_SUBDIR;
    private static final String FOLDER_OUTPUT_NAME = "watermarked";

    private TextInputEditText textInput;
    private MaterialButton pickFilesButton;
    private MaterialButton pickFolderButton;
    private MaterialButton cancelButton;
    private LinearProgressIndicator progress;
    private TextView statusView;

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private ExecutorService executor;
    private Future<?> runningTask;

    private final ActivityResultLauncher<String[]> filePicker =
            registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(),
                    this::onFilesPicked);
    private final ActivityResultLauncher<Uri> treePicker =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(),
                    this::onTreePicked);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PDFBoxResourceLoader.init(getApplicationContext());
        setContentView(R.layout.activity_main);

        textInput = findViewById(R.id.wm_text);
        pickFilesButton = findViewById(R.id.pick_files);
        pickFolderButton = findViewById(R.id.pick_folder);
        cancelButton = findViewById(R.id.cancel);
        progress = findViewById(R.id.progress);
        statusView = findViewById(R.id.status);

        View root = findViewById(R.id.root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        boolean darkTheme = (getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightStatusBars(!darkTheme);
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightNavigationBars(!darkTheme);

        pickFilesButton.setOnClickListener(v -> {
            if (!hasWatermarkText()) {
                return;
            }
            filePicker.launch(new String[]{"application/pdf"});
        });
        pickFolderButton.setOnClickListener(v -> {
            if (!hasWatermarkText()) {
                return;
            }
            treePicker.launch(null);
        });
        cancelButton.setOnClickListener(v -> {
            cancelled.set(true);
            cancelButton.setEnabled(false);
            statusView.setText(R.string.cancelling);
        });
    }

    private boolean hasWatermarkText() {
        CharSequence cs = textInput.getText();
        if (cs == null || TextUtils.isEmpty(cs.toString().trim())) {
            statusView.setText(R.string.empty_text);
            return false;
        }
        return true;
    }

    private void onFilesPicked(List<Uri> uris) {
        if (uris == null || uris.isEmpty()) {
            return;
        }
        final List<Uri> copy = new ArrayList<>(uris);
        startJob(() -> processFiles(copy));
    }

    private void onTreePicked(Uri uri) {
        if (uri == null) {
            return;
        }
        startJob(() -> processTree(uri));
    }

    // ---------------------------------------------------------------------
    // Job plumbing
    // ---------------------------------------------------------------------

    private interface Job {
        int[] run() throws Exception;
    }

    private void startJob(Job job) {
        if (runningTask != null && !runningTask.isDone()) {
            return;
        }
        final String watermark = textInput.getText() == null
                ? "" : textInput.getText().toString().trim();
        cancelled.set(false);
        setRunning(true);
        progress.setIndeterminate(true);
        progress.setVisibility(View.VISIBLE);
        statusView.setText(R.string.working);

        executor = Executors.newSingleThreadExecutor();
        runningTask = executor.submit(() -> {
            int[] result = new int[]{0, 0, 0};
            String failureText = "";
            boolean wasCancelled = false;
            try {
                result = job.run();
            } catch (PdfEngine.CancelledException e) {
                wasCancelled = true;
            } catch (Exception e) {
                Log.e(TAG, "job failed", e);
                failureText = e.getMessage() == null ? e.toString() : e.getMessage();
                wasCancelled = cancelled.get();
            }
            final int[] r = result;
            final String failures = failureText;
            final boolean stopped = wasCancelled || cancelled.get();
            runOnUiThread(() -> {
                if (isDestroyed()) {
                    return;
                }
                setRunning(false);
                if (stopped) {
                    statusView.setText(R.string.cancelled);
                } else {
                    StringBuilder text = new StringBuilder(
                            getString(R.string.done_summary, r[0], r[1], r[2]));
                    if (!failures.isEmpty()) {
                        text.append("\n").append(getString(R.string.failed_prefix))
                                .append(failures);
                    }
                    statusView.setText(text);
                }
            });
            cleanupTempFiles();
            if (executor != null) {
                executor.shutdown();
            }
        });
    }

    private void setRunning(boolean running) {
        pickFilesButton.setEnabled(!running);
        pickFolderButton.setEnabled(!running);
        cancelButton.setVisibility(running ? View.VISIBLE : View.GONE);
        cancelButton.setEnabled(running);
        if (!running) {
            progress.setVisibility(View.GONE);
        }
    }

    private void checkCancelled() throws PdfEngine.CancelledException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) {
            throw new PdfEngine.CancelledException();
        }
    }

    private void showStatusFromWorker(int resId, Object... args) {
        final String message = args.length == 0
                ? getString(resId) : getString(resId, args);
        runOnUiThread(() -> {
            if (!isDestroyed()) {
                statusView.setText(message);
            }
        });
    }

    private void showProgressFromWorker(String name, int done, int total) {
        final String message = getString(R.string.page_progress, name, done, total);
        runOnUiThread(() -> {
            if (!isDestroyed()) {
                statusView.setText(message);
            }
        });
    }

    // ---------------------------------------------------------------------
    // Mode 1: user-picked PDF files -> Download/PDF-Watermark
    // ---------------------------------------------------------------------

    private int[] processFiles(List<Uri> uris) throws Exception {
        final String watermark = currentText();
        int written = 0;
        int skipped = 0;
        int failed = 0;
        StringBuilder failures = new StringBuilder();
        for (int i = 0; i < uris.size(); i++) {
            checkCancelled();
            Uri src = uris.get(i);
            String name = displayName(src);
            File inTmp = null;
            File outTmp = null;
            Uri outUri = null;
            try {
                inTmp = File.createTempFile("in-", ".pdf", getCacheDir());
                outTmp = File.createTempFile("out-", ".pdf", getCacheDir());
                copyUriToFile(src, inTmp, "Reading " + name);
                PdfEngine.watermark(inTmp, outTmp, watermark, new Progress(name));
                checkCancelled();
                outUri = createPendingDownload(uniqueDownloadsName(watermarkedName(name)));
                try (OutputStream os = getContentResolver().openOutputStream(outUri)) {
                    if (os == null) {
                        throw new IOException("cannot open output");
                    }
                    copyFileToStream(outTmp, os);
                }
                publishDownload(outUri);
                written++;
            } catch (PdfEngine.CancelledException e) {
                if (outUri != null) {
                    getContentResolver().delete(outUri, null, null);
                }
                throw e;
            } catch (Exception e) {
                failed++;
                if (outUri != null) {
                    getContentResolver().delete(outUri, null, null);
                }
                appendFailure(failures, name, friendlyError(e));
            } finally {
                deleteQuietly(inTmp);
                deleteQuietly(outTmp);
            }
        }
        return finishResult(written, skipped, failed, getString(R.string.files_output_note),
                failures.length() > 0 ? failures.toString() : "");
    }

    // ---------------------------------------------------------------------
    // Mode 2: user-picked folder tree -> <tree>/watermarked/...
    // ---------------------------------------------------------------------

    private static final class TreeItem {
        final DocumentFile file;
        final String relativeDir; // "" or "a/b/" (ending slash)

        TreeItem(DocumentFile file, String relativeDir) {
            this.file = file;
            this.relativeDir = relativeDir;
        }
    }

    private int[] processTree(Uri treeUri) throws Exception {
        final String watermark = currentText();
        DocumentFile root = DocumentFile.fromTreeUri(this, treeUri);
        if (root == null || !root.isDirectory() || !root.canRead()) {
            throw new IOException("selected folder cannot be read");
        }
        List<TreeItem> items = new ArrayList<>();
        collectPdfs(root, "", items);
        if (items.isEmpty()) {
            return finishResult(0, 0, 0, getString(R.string.err_no_pdf_folder), "");
        }
        DocumentFile outRoot = root.findFile(FOLDER_OUTPUT_NAME);
        if (outRoot == null || !outRoot.isDirectory()) {
            outRoot = root.createDirectory(FOLDER_OUTPUT_NAME);
        }
        if (outRoot == null) {
            throw new IOException(getString(R.string.err_write_folder));
        }

        Map<String, DocumentFile> dirCache = new HashMap<>();
        dirCache.put("", outRoot);
        int written = 0;
        int skipped = 0;
        int failed = 0;
        StringBuilder failures = new StringBuilder();

        for (int i = 0; i < items.size(); i++) {
            checkCancelled();
            TreeItem item = items.get(i);
            String name = item.file.getName() == null ? "document.pdf" : item.file.getName();
            showStatusFromWorker(R.string.working);
            File inTmp = null;
            File outTmp = null;
            DocumentFile outDoc = null;
            try {
                DocumentFile dir = ensureDir(dirCache, outRoot, item.relativeDir);
                if (dir == null) {
                    throw new IOException("cannot create output folder");
                }
                String outName = watermarkedName(name);
                if (dir.findFile(outName) != null) {
                    skipped++;
                    continue;
                }
                inTmp = File.createTempFile("in-", ".pdf", getCacheDir());
                outTmp = File.createTempFile("out-", ".pdf", getCacheDir());
                copyUriToFile(item.file.getUri(), inTmp, "Reading " + name);
                PdfEngine.watermark(inTmp, outTmp, watermark, new Progress(name));
                checkCancelled();
                outDoc = dir.createFile("application/pdf", outName);
                if (outDoc == null) {
                    throw new IOException("cannot create " + outName);
                }
                try (OutputStream os = getContentResolver().openOutputStream(outDoc.getUri(), "w")) {
                    if (os == null) {
                        throw new IOException("cannot open output");
                    }
                    copyFileToStream(outTmp, os);
                }
                written++;
            } catch (PdfEngine.CancelledException e) {
                if (outDoc != null) {
                    outDoc.delete();
                }
                throw e;
            } catch (Exception e) {
                failed++;
                if (outDoc != null) {
                    outDoc.delete();
                }
                appendFailure(failures, name, friendlyError(e));
            } finally {
                deleteQuietly(inTmp);
                deleteQuietly(outTmp);
            }
        }
        return finishResult(written, skipped, failed, getString(R.string.folder_output_note),
                failures.length() > 0 ? failures.toString() : "");
    }

    private void collectPdfs(DocumentFile dir, String relativeDir, List<TreeItem> out) {
        DocumentFile[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (DocumentFile child : children) {
            if (cancelled.get()) {
                return;
            }
            String name = child.getName();
            if (name == null) {
                continue;
            }
            if (child.isDirectory()) {
                if (FOLDER_OUTPUT_NAME.equals(name)) {
                    continue; // never re-process our own outputs
                }
                collectPdfs(child, relativeDir + name + "/", out);
            } else if (name.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                out.add(new TreeItem(child, relativeDir));
            }
        }
    }

    private DocumentFile ensureDir(Map<String, DocumentFile> cache, DocumentFile outRoot,
                                   String relativeDir) {
        DocumentFile cached = cache.get(relativeDir);
        if (cached != null) {
            return cached;
        }
        String[] parts = relativeDir.split("/");
        DocumentFile current = outRoot;
        StringBuilder key = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            key.append(part).append('/');
            String k = key.toString();
            DocumentFile next = cache.get(k);
            if (next == null) {
                next = current.findFile(part);
                if (next == null || !next.isDirectory()) {
                    next = current.createDirectory(part);
                }
                if (next == null) {
                    return null;
                }
                cache.put(k, next);
            }
            current = next;
        }
        cache.put(relativeDir, current);
        return current;
    }

    // ---------------------------------------------------------------------
    // Small helpers
    // ---------------------------------------------------------------------

    private String currentText() {
        CharSequence cs = textInput.getText();
        return cs == null ? "" : cs.toString().trim();
    }

    private final class Progress implements PdfEngine.Callback {
        private final String name;

        Progress(String name) {
            this.name = name;
        }

        @Override
        public boolean isCancelled() {
            return cancelled.get() || Thread.currentThread().isInterrupted();
        }

        @Override
        public void onProgress(int pageDone, int pageTotal) {
            showProgressFromWorker(name, pageDone, pageTotal);
        }
    }

    private String friendlyError(Exception e) {
        if (e instanceof PdfEngine.EncryptedPdfException) {
            return getString(R.string.err_encrypted);
        }
        String msg = e.getMessage();
        return (msg == null || msg.isEmpty()) ? e.getClass().getSimpleName() : msg;
    }

    private void appendFailure(StringBuilder sb, String name, String reason) {
        if (sb.length() > 0) {
            sb.append("; ");
        }
        sb.append(name).append(" (").append(reason).append(")");
    }

    private int[] finishResult(int written, int skipped, int failed, String note,
                               String failures) {
        final int[] result = new int[]{written, skipped, failed};
        final String noteText = note;
        final String failureText = failures;
        runOnUiThread(() -> {
            if (isDestroyed()) {
                return;
            }
            progress.setVisibility(View.GONE);
            StringBuilder text = new StringBuilder(
                    getString(R.string.done_summary, result[0], result[1], result[2]));
            if (!noteText.isEmpty()) {
                text.append("\n").append(noteText);
            }
            if (!failureText.isEmpty()) {
                text.append("\n").append(getString(R.string.failed_prefix)).append(failureText);
            }
            statusView.setText(text);
        });
        return result;
    }

    private String displayName(Uri uri) {
        String result = null;
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri,
                    new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    result = cursor.getString(idx);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "display name query failed", e);
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        if (result == null || result.isEmpty()) {
            String last = uri.getLastPathSegment();
            result = last == null ? "document.pdf" : last;
        }
        return result;
    }

    private static String watermarkedName(String original) {
        String name = original == null ? "document.pdf" : original;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        String stem = name;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".pdf")) {
            stem = name.substring(0, name.length() - 4);
        }
        if (stem.isEmpty()) {
            stem = "document";
        }
        return stem + "-watermarked.pdf";
    }

    private void copyUriToFile(Uri uri, File dst, String label) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(dst)) {
            if (in == null) {
                throw new IOException("cannot open input");
            }
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                checkCancelled();
                out.write(buffer, 0, n);
            }
        }
    }

    private void copyFileToStream(File src, OutputStream out) throws IOException {
        try (FileInputStream in = new FileInputStream(src)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                checkCancelled();
                out.write(buffer, 0, n);
            }
            out.flush();
        }
    }

    // --- MediaStore Downloads (scoped storage; no permission on API 29+) ---

    private Uri createPendingDownload(String displayName) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, displayName);
        values.put(MediaStore.Downloads.MIME_TYPE, "application/pdf");
        values.put(MediaStore.Downloads.RELATIVE_PATH, OUT_REL_PATH);
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            throw new IOException("cannot create download entry");
        }
        return uri;
    }

    private void publishDownload(Uri uri) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.IS_PENDING, 0);
        getContentResolver().update(uri, values, null, null);
    }

    private String uniqueDownloadsName(String name) {
        String stem = name.endsWith(".pdf") ? name.substring(0, name.length() - 4) : name;
        String candidate = name;
        for (int n = 2; n < 1000; n++) {
            if (!downloadExists(candidate)) {
                return candidate;
            }
            candidate = stem + "-" + n + ".pdf";
        }
        return stem + "-" + System.currentTimeMillis() + ".pdf";
    }

    private boolean downloadExists(String displayName) {
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID},
                    MediaStore.Downloads.RELATIVE_PATH + "=? AND "
                            + MediaStore.Downloads.DISPLAY_NAME + "=?",
                    new String[]{OUT_REL_PATH, displayName}, null);
            return cursor != null && cursor.getCount() > 0;
        } catch (Exception e) {
            return false;
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    // --- temp-file hygiene ---

    private void cleanupTempFiles() {
        File dir = getCacheDir();
        File[] files = dir == null ? null : dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            String n = f.getName();
            if (n.startsWith("in-") || n.startsWith("out-")) {
                deleteQuietly(f);
            }
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    @Override
    protected void onDestroy() {
        // Swipe-from-Recents / back / finish all land here: stop work and drop
        // every temporary file. There is no Service or queued job to survive us.
        cancelled.set(true);
        if (runningTask != null) {
            runningTask.cancel(true);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
        cleanupTempFiles();
        super.onDestroy();
    }
}
