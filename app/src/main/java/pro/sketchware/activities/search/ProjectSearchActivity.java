package pro.sketchware.activities.search;

import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.appbar.MaterialToolbar;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import mod.hey.studios.code.SrcCodeEditor;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.ManifestOverride;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

public class ProjectSearchActivity extends BaseAppCompatActivity {

    private static final int MAX_RESULTS = 500;
    private static final long MAX_FILE_SIZE = 2 * 1024 * 1024;
    private static final Set<String> TEXT_EXTENSIONS = new HashSet<>(Arrays.asList(
            "java", "kt", "xml", "json", "txt", "html", "css", "js", "gradle",
            "pro", "properties", "md", "yml", "yaml"));

    private String scId;
    private TextInputEditText searchInput;
    private TextInputEditText replaceInput;
    private MaterialButton searchButton;
    private MaterialButton replaceButton;
    private TextView status;
    private LinearLayout resultsContainer;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_project_search);

        scId = getIntent().getStringExtra("sc_id");
        if (scId == null) {
            finish();
            return;
        }

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationOnClickListener(Helper.getBackPressedClickListener(this));
        UI.addSystemWindowInsetToPadding(findViewById(R.id.toolbar), true, true, true, false);

        searchInput = findViewById(R.id.search_input);
        replaceInput = findViewById(R.id.replace_input);
        searchButton = findViewById(R.id.search_button);
        replaceButton = findViewById(R.id.replace_button);
        status = findViewById(R.id.status);
        resultsContainer = findViewById(R.id.results_container);

        searchButton.setOnClickListener(v -> startSearch());
        replaceButton.setOnClickListener(v -> confirmReplace());
    }

    private void startSearch() {
        String query = text(searchInput);
        if (query.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.project_search_empty_query));
            return;
        }
        setBusy(true);
        status.setText(R.string.project_search_searching);
        resultsContainer.removeAllViews();
        new Thread(() -> {
            List<Result> results = findMatches(query);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                setBusy(false);
                renderResults(query, results);
            });
        }).start();
    }

    private void confirmReplace() {
        String query = text(searchInput);
        String replacement = text(replaceInput);
        if (query.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.project_search_empty_query));
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.project_search_action_replace_all)
                .setMessage(getString(R.string.project_search_replace_confirm, query))
                .setPositiveButton(R.string.project_search_action_replace, (dialog, which) -> replaceAll(query, replacement))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void replaceAll(String query, String replacement) {
        setBusy(true);
        status.setText(R.string.project_search_replacing);
        new Thread(() -> {
            int changedFiles = 0;
            int replaced = 0;
            for (File file : collectFiles()) {
                String content = read(file);
                if (content == null || !content.contains(query)) continue;
                int count = 0;
                int index = 0;
                while ((index = content.indexOf(query, index)) >= 0) {
                    count++;
                    index += query.length();
                }
                FileUtil.writeFile(file.getAbsolutePath(), content.replace(query, replacement));
                changedFiles++;
                replaced += count;
            }
            int finalChangedFiles = changedFiles;
            int finalReplaced = replaced;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                setBusy(false);
                SketchwareUtil.toast(getString(R.string.project_search_replaced_count, finalReplaced, finalChangedFiles));
                startSearch();
            });
        }).start();
    }

    private List<Result> findMatches(String query) {
        List<Result> results = new ArrayList<>();
        for (File file : collectFiles()) {
            String content = read(file);
            if (content == null) continue;
            String[] lines = content.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i];
                int index = 0;
                while ((index = line.indexOf(query, index)) >= 0) {
                    results.add(new Result(file, i + 1, preview(line, index)));
                    index += Math.max(1, query.length());
                    if (results.size() >= MAX_RESULTS) return results;
                }
            }
        }
        return results;
    }

    private List<File> collectFiles() {
        List<File> files = new ArrayList<>();
        File dataDir = new File(android.os.Environment.getExternalStorageDirectory(),
                ".sketchware/data/" + scId);
        collect(new File(dataDir, "files"), files);
        collect(new File(dataDir, "Injection"), files);
        File manifest = ManifestOverride.getFile(scId);
        if (manifest.isFile()) files.add(manifest);
        return files;
    }

    private void collect(File file, List<File> out) {
        if (file.isFile()) {
            if (isTextFile(file)) out.add(file);
            return;
        }
        File[] children = file.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                collect(child, out);
            } else if (isTextFile(child)) {
                out.add(child);
            }
        }
    }

    private boolean isTextFile(File file) {
        if (file.length() > MAX_FILE_SIZE) return false;
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        return dot >= 0 && TEXT_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.US));
    }

    private String read(File file) {
        try {
            return FileUtil.readFile(file.getAbsolutePath());
        } catch (Exception e) {
            return null;
        }
    }

    private void renderResults(String query, List<Result> results) {
        resultsContainer.removeAllViews();
        if (results.isEmpty()) {
            status.setText(R.string.project_search_no_results);
            return;
        }
        status.setText(getString(R.string.project_search_results_count, results.size()));
        int padding = (int) SketchwareUtil.getDip(12);
        for (Result result : results) {
            TextView item = new TextView(this);
            item.setText(result.relativePath + ":" + result.line + "\n" + result.preview);
            item.setTextSize(12);
            item.setTypeface(Typeface.MONOSPACE);
            item.setPadding(padding, padding, padding, padding);
            item.setBackgroundResource(android.R.drawable.list_selector_background);
            item.setOnClickListener(v -> openResult(result));
            resultsContainer.addView(item);
        }
    }

    private void openResult(Result result) {
        Intent intent = new Intent(this, SrcCodeEditor.class);
        intent.putExtra("content", result.file.getAbsolutePath());
        intent.putExtra("title", result.file.getName());
        intent.putExtra("sc_id", scId);
        intent.putExtra("goto_line", result.line);
        if (result.file.getName().endsWith(".xml")) {
            intent.putExtra("xml", "");
        } else if (result.file.getName().endsWith(".java")) {
            intent.putExtra("java", "");
        }
        startActivity(intent);
    }

    private void setBusy(boolean busy) {
        searchButton.setEnabled(!busy);
        replaceButton.setEnabled(!busy);
    }

    private String text(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString();
    }

    private String preview(String line, int index) {
        String trimmed = line.trim();
        int from = Math.max(0, index - 40);
        if (from > 0) trimmed = "..." + line.substring(from).trim();
        if (trimmed.length() > 160) trimmed = trimmed.substring(0, 160) + "...";
        return trimmed;
    }

    private final class Result {
        private final File file;
        private final int line;
        private final String preview;
        private final String relativePath;

        private Result(File file, int line, String preview) {
            this.file = file;
            this.line = line;
            this.preview = preview;
            String path = file.getAbsolutePath().replace('\\', '/');
            int marker = path.indexOf("/.sketchware/data/" + scId + "/");
            this.relativePath = marker >= 0 ? path.substring(marker + ("/.sketchware/data/" + scId + "/").length()) : path;
        }
    }
}
