package pro.sketchware.utility;

import android.os.Environment;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import mod.hey.studios.project.backup.BackupFactory;

public final class ProjectSnapshot {

    private static final String TAG = "ProjectSnapshot";
    private static final int MAX_SNAPSHOTS = 8;

    private ProjectSnapshot() {
    }

    public static File getSnapshotDir(String scId) {
        return new File(Environment.getExternalStorageDirectory(),
                ".sketchware" + File.separator + "backups" + File.separator + "auto" + File.separator + scId);
    }

    public static File getProjectDataDir(String scId) {
        return new File(Environment.getExternalStorageDirectory(),
                ".sketchware" + File.separator + "data" + File.separator + scId);
    }

    public static File snapshot(String scId) {
        File dataDir = getProjectDataDir(scId);
        if (!dataDir.isDirectory()) return null;

        File dir = getSnapshotDir(scId);
        if (!dir.isDirectory() && !dir.mkdirs()) return null;

        String name = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".zip";
        File zip = new File(dir, name);
        try {
            BackupFactory.zipFolder(dataDir, zip);
            prune(scId);
            return zip;
        } catch (Exception e) {
            Log.w(TAG, "Failed to create snapshot", e);
            FileUtil.deleteFile(zip.getAbsolutePath());
            return null;
        }
    }

    public static List<File> list(String scId) {
        File[] files = getSnapshotDir(scId).listFiles((dir, name) -> name.endsWith(".zip"));
        if (files == null) return new ArrayList<>();
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        return new ArrayList<>(Arrays.asList(files));
    }

    public static boolean restore(String scId, File zip) {
        File dataDir = getProjectDataDir(scId);
        File tempDir = new File(getSnapshotDir(scId), "restore_temp");
        File oldDir = new File(dataDir.getParentFile(), scId + ".before_restore");

        FileUtil.deleteFile(tempDir.getAbsolutePath());
        FileUtil.deleteFile(oldDir.getAbsolutePath());

        try {
            if (!tempDir.mkdirs()) return false;
            unzip(zip, tempDir);

            if (dataDir.exists() && !dataDir.renameTo(oldDir)) return false;
            if (!tempDir.renameTo(dataDir)) {
                if (oldDir.exists()) oldDir.renameTo(dataDir);
                return false;
            }
            FileUtil.deleteFile(oldDir.getAbsolutePath());
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Failed to restore snapshot", e);
            FileUtil.deleteFile(tempDir.getAbsolutePath());
            if (!dataDir.exists() && oldDir.exists()) oldDir.renameTo(dataDir);
            return false;
        }
    }

    private static void prune(String scId) {
        List<File> files = list(scId);
        for (int i = MAX_SNAPSHOTS; i < files.size(); i++) {
            FileUtil.deleteFile(files.get(i).getAbsolutePath());
        }
    }

    private static void unzip(File zip, File targetDir) throws Exception {
        try (InputStream input = new BufferedInputStream(new FileInputStream(zip));
             ZipInputStream zin = new ZipInputStream(input)) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zin.getNextEntry()) != null) {
                File out = new File(targetDir, entry.getName());
                String targetPath = targetDir.getCanonicalPath();
                if (!out.getCanonicalPath().startsWith(targetPath + File.separator)) {
                    throw new SecurityException("Invalid zip entry: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    if (!out.isDirectory() && !out.mkdirs()) throw new Exception("Cannot create " + out);
                } else {
                    File parent = out.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                        throw new Exception("Cannot create " + parent);
                    }
                    try (OutputStream output = new BufferedOutputStream(new FileOutputStream(out))) {
                        int read;
                        while ((read = zin.read(buffer)) != -1) {
                            output.write(buffer, 0, read);
                        }
                    }
                }
                zin.closeEntry();
            }
        }
    }
}
