package pro.sketchware.utility;

import android.content.Context;
import android.content.Intent;
import android.os.Environment;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.view.View;

import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import mod.hey.studios.code.SrcCodeEditor;
import mod.hey.studios.util.CompileLogHelper;

public final class CompileErrorNavigator {

    private static final Pattern ECJ_PATTERN = Pattern.compile(
            "(?m)(?:^\\d+\\.\\s+)?(?:ERROR|WARNING) in (.+?) \\(at line (\\d+)\\)");
    private static final Pattern PATH_PATTERN = Pattern.compile(
            "(?m)([^\\s:]+\\.(?:java|kt|xml)):(\\d+):");

    private CompileErrorNavigator() {
    }

    public static SpannableString style(Context context, String logs, String scId) {
        SpannableString spannable = CompileLogHelper.getColoredLogs(context, logs);
        applyLinks(context, spannable, logs, scId, ECJ_PATTERN, 1, 2);
        applyLinks(context, spannable, logs, scId, PATH_PATTERN, 1, 2);
        return spannable;
    }

    private static void applyLinks(Context context, SpannableString spannable, String logs, String scId,
                                   Pattern pattern, int fileGroup, int lineGroup) {
        Matcher matcher = pattern.matcher(logs);
        while (matcher.find()) {
            String rawPath = matcher.group(fileGroup);
            int line;
            try {
                line = Integer.parseInt(matcher.group(lineGroup));
            } catch (NumberFormatException e) {
                continue;
            }
            File file = resolveFile(rawPath, scId);
            if (file == null) continue;

            int start = matcher.start(fileGroup);
            int end = matcher.end(lineGroup);
            if (start < 0 || end > spannable.length() || start >= end) continue;
            if (spannable.getSpans(start, end, LinkSpan.class).length > 0) continue;

            spannable.setSpan(new LinkSpan(context, file, line, scId), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static File resolveFile(String rawPath, String scId) {
        String path = rawPath.replace('\\', '/').trim();
        File direct = new File(path);
        File projectData = new File(Environment.getExternalStorageDirectory(),
                ".sketchware" + File.separator + "data" + File.separator + scId);

        if (path.equals("AndroidManifest.xml") || path.endsWith("/AndroidManifest.xml")) {
            File override = new File(projectData, "Injection/androidmanifest/AndroidManifest.xml");
            if (override.isFile()) return override;
            if (direct.isFile()) return direct;
        }

        int javaIndex = path.indexOf("app/src/main/java/");
        if (javaIndex >= 0) {
            String name = path.substring(javaIndex + "app/src/main/java/".length());
            File mapped = new File(projectData, "files/java/" + name);
            if (mapped.isFile()) return mapped;
        }

        int resIndex = path.indexOf("app/src/main/res/");
        if (resIndex >= 0) {
            String name = path.substring(resIndex + "app/src/main/res/".length());
            File mapped = new File(projectData, "files/resource/" + name);
            if (mapped.isFile()) return mapped;
        }

        if (direct.isFile()) return direct;

        File relative = new File(projectData, path);
        return relative.isFile() ? relative : null;
    }

    private static final class LinkSpan extends ClickableSpan {
        private final Context context;
        private final File file;
        private final int line;
        private final String scId;

        private LinkSpan(Context context, File file, int line, String scId) {
            this.context = context;
            this.file = file;
            this.line = line;
            this.scId = scId;
        }

        @Override
        public void onClick(View widget) {
            Intent intent = new Intent(context, SrcCodeEditor.class);
            intent.putExtra("content", file.getAbsolutePath());
            intent.putExtra("title", file.getName());
            intent.putExtra("sc_id", scId);
            intent.putExtra("goto_line", line);
            if (file.getName().endsWith(".xml")) {
                intent.putExtra("xml", "");
            } else if (file.getName().endsWith(".java")) {
                intent.putExtra("java", "");
            }
            context.startActivity(intent);
        }

        @Override
        public void updateDrawState(TextPaint ds) {
            ds.setUnderlineText(false);
        }
    }
}
