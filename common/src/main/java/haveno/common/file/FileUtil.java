/*
 * This file is part of Bisq.
 *
 * Bisq is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at
 * your option) any later version.
 *
 * Bisq is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU Affero General Public
 * License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with Bisq. If not, see <http://www.gnu.org/licenses/>.
 */

package haveno.common.file;

import com.google.common.io.Files;
import haveno.common.util.Utilities;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;

import javax.annotation.Nullable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Scanner;
import java.util.UUID;

@Slf4j
public class FileUtil {

    // Where corrupted store files are preserved for recovery; referenced by the
    // popup.warning.incompatibleDB resource string shown to the user.
    public static final String CORRUPTED_BACKUP_FOLDER = "backup_of_corrupted_data";

    private static final String BACKUP_DIR = "backup";

    // restricts access where POSIX permissions are supported, without blocking access to existing data on failure
    public static void setOwnerOnlyPermissions(Path path) {
        try {
            if (!java.nio.file.Files.getFileStore(path).supportsFileAttributeView(PosixFileAttributeView.class))
                return;
            var attributes = java.nio.file.Files.readAttributes(path, PosixFileAttributes.class);
            var permissions = PosixFilePermissions.fromString(attributes.isDirectory() ? "rwx------" : "rw-------");
            if (!attributes.permissions().equals(permissions))
                java.nio.file.Files.setPosixFilePermissions(path, permissions);
        } catch (IOException e) {
            log.warn("Could not restrict permissions on {}: {}", path, e.getMessage());
        }
    }

    // returns false if a backup copy could not be created, true otherwise (including when there is no file to back up)
    public static boolean rollingBackup(File dir, String fileName, int numMaxBackupFiles) {
        if (numMaxBackupFiles <= 0) return true;
        if (dir.exists()) {
            File backupDir = new File(Paths.get(dir.getAbsolutePath(), BACKUP_DIR).toString());
            if (!backupDir.exists())
                if (!backupDir.mkdir())
                    log.warn("make dir failed.\nBackupDir=" + backupDir.getAbsolutePath());
            if (backupDir.isDirectory()) setOwnerOnlyPermissions(backupDir.toPath());

            File origFile = new File(Paths.get(dir.getAbsolutePath(), fileName).toString());
            if (origFile.exists()) {
                String dirName = "backups_" + fileName;
                if (dirName.contains("."))
                    dirName = dirName.replace(".", "_");
                File backupFileDir = new File(Paths.get(backupDir.getAbsolutePath(), dirName).toString());
                if (!backupFileDir.exists())
                    if (!backupFileDir.mkdir())
                        log.warn("make backupFileDir failed.\nBackupFileDir=" + backupFileDir.getAbsolutePath());
                if (backupFileDir.isDirectory()) setOwnerOnlyPermissions(backupFileDir.toPath());

                File backupFile = new File(Paths.get(backupFileDir.getAbsolutePath(), new Date().getTime() + "_" + fileName).toString());

                try {
                    // restrict the empty destination before copying sensitive data
                    backupFile.createNewFile();
                    setOwnerOnlyPermissions(backupFile.toPath());
                    Files.copy(origFile, backupFile);

                    pruneBackup(backupFileDir, numMaxBackupFiles);
                } catch (IOException e) {
                    log.error("Backup key failed: {}\n", e.getMessage(), e);
                    if (backupFile.exists() && !backupFile.delete())
                        log.error("Failed to delete partial backup file: {}", backupFile.getAbsolutePath());
                    return false;
                }
            }
        }
        return true;
    }

    public static List<File> getBackupFiles(File dir, String fileName) {
        File backupDir = new File(Paths.get(dir.getAbsolutePath(), BACKUP_DIR).toString());
        if (!backupDir.exists()) return new ArrayList<File>();
        String dirName = "backups_" + fileName;
        if (dirName.contains(".")) dirName = dirName.replace(".", "_");
        File backupFileDir = new File(Paths.get(backupDir.getAbsolutePath(), dirName).toString());
        if (!backupFileDir.exists()) return new ArrayList<File>();
        File[] files = backupFileDir.listFiles();
        return Arrays.asList(files);
    }

    public static File getLatestBackupFile(File dir, String fileName) {
        List<File> files = getBackupFiles(dir, fileName);
        if (files.isEmpty()) return null;
        files.sort(Comparator.comparing(File::getName));
        return files.get(files.size() - 1);
    }

    public static void deleteRollingBackup(File dir, String fileName) {
        File backupDir = new File(Paths.get(dir.getAbsolutePath(), BACKUP_DIR).toString());
        if (!backupDir.exists()) return;
        String dirName = "backups_" + fileName;
        if (dirName.contains(".")) dirName = dirName.replace(".", "_");
        File backupFileDir = new File(Paths.get(backupDir.getAbsolutePath(), dirName).toString());
        try {
            FileUtils.deleteDirectory(backupFileDir);
        } catch (IOException e) {
            log.error("Delete backup key failed: {}\n", e.getMessage(), e);
        }
    }

    private static void pruneBackup(File backupDir, int numMaxBackupFiles) {
        if (backupDir.isDirectory()) {
            File[] files = backupDir.listFiles();
            if (files != null) {
                List<File> filesList = Arrays.asList(files);
                if (filesList.size() > numMaxBackupFiles) {
                    filesList.sort(Comparator.comparing(File::getName));
                    File file = filesList.get(0);
                    if (file.isFile()) {
                        if (!file.delete())
                            log.error("Failed to delete file: " + file);
                        else
                            pruneBackup(backupDir, numMaxBackupFiles);

                    } else {
                        pruneBackup(new File(Paths.get(backupDir.getAbsolutePath(), file.getName()).toString()), numMaxBackupFiles);
                    }
                }
            }
        }
    }

    public static void deleteDirectory(File file) throws IOException {
        deleteDirectory(file, null, true);
    }

    // Returns false if the file was kept because it is the excluded file or contains it.
    public static boolean deleteDirectory(File file,
                                          @Nullable File exclude,
                                          boolean ignoreLockedFiles) throws IOException {
        if (exclude != null && file.getAbsolutePath().equals(exclude.getAbsolutePath())) return false;
        boolean keep = false;
        if (file.isDirectory()) {
            File[] files = file.listFiles();
            if (files != null)
                for (File f : files)
                    keep |= !deleteDirectory(f, exclude, ignoreLockedFiles);
        }
        if (keep) return false;
        try {
            deleteFileIfExists(file, ignoreLockedFiles);
        } catch (Throwable t) {
            log.error("Could not delete file. Error=" + t.toString());
            throw new IOException(t);
        }
        return true;
    }

    public static void deleteFileIfExists(File file) throws IOException {
        deleteFileIfExists(file, true);
    }

    public static void deleteFileIfExists(File file, boolean ignoreLockedFiles) throws IOException {
        try {
            if (Utilities.isWindows())
                file = file.getCanonicalFile();

            if (file.exists() && !file.delete()) {
                if (ignoreLockedFiles) {
                    // We check if file is locked. On Windows all open files are locked by the OS, so we
                    if (isFileLocked(file))
                        log.info("Failed to delete locked file: " + file.getAbsolutePath());
                } else {
                    final String message = "Failed to delete file: " + file.getAbsolutePath();
                    log.error(message);
                    throw new IOException(message);
                }
            }
        } catch (Throwable t) {
            log.error("Could not delete file, error={}\n", t.getMessage(), t);
            throw new IOException(t);
        }
    }

    private static boolean isFileLocked(File file) {
        return !file.canWrite();
    }

    public static void resourceToFile(String resourcePath,
                                      File destinationFile) throws ResourceNotFoundException, IOException {
        try (InputStream inputStream = ClassLoader.getSystemClassLoader().getResourceAsStream(resourcePath)) {
            if (inputStream == null) {
                throw new ResourceNotFoundException(resourcePath);
            }
            try (FileOutputStream fileOutputStream = new FileOutputStream(destinationFile)) {
                IOUtils.copy(inputStream, fileOutputStream);
            }
        }
    }

    public static boolean resourceEqualToFile(String resourcePath,
                                      File destinationFile) throws ResourceNotFoundException, IOException {
        try (InputStream inputStream = ClassLoader.getSystemClassLoader().getResourceAsStream(resourcePath)) {
            if (inputStream == null) {
                throw new ResourceNotFoundException(resourcePath);
            }
            return IOUtils.contentEquals(inputStream, new FileInputStream(destinationFile));
        }
    }

    public static void renameFile(File oldFile, File newFile) throws IOException {
        if (Utilities.isWindows()) {
            // Work around an issue on Windows whereby you can't rename over existing files.
            final File canonical = newFile.getCanonicalFile();
            if (canonical.exists() && !canonical.delete()) {
                throw new IOException("Failed to delete canonical file for replacement with save");
            }
            if (!oldFile.renameTo(canonical)) {
                throw new IOException("Failed to rename " + oldFile + " to " + canonical);
            }
        } else if (!oldFile.renameTo(newFile)) {
            throw new IOException("Failed to rename " + oldFile + " to " + newFile);
        }
    }

    /**
     * Replaces target with source atomically where the filesystem supports it, so no crash window
     * exists with neither file in place ({@link #renameFile} deletes the target first on Windows).
     */
    public static void atomicReplace(File source, File target) throws IOException {
        try {
            java.nio.file.Files.move(source.toPath(), target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            renameFile(source, target);
        }
    }

    // Flush the replacement before touching the current file, then persist the rename.
    public static void writeAtomically(Path target, byte[] bytes) throws IOException {
        Path temp = java.nio.file.Files.createTempFile(target.toAbsolutePath().getParent(), "." + target.getFileName() + ".haveno-write-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            java.nio.file.Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            syncFileAndDirectory(target);
        } finally {
            java.nio.file.Files.deleteIfExists(temp);
        }
    }

    // Only use for files without a live native wallet lock; closing a descriptor can release POSIX locks.
    public static void syncFileAndDirectory(Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
        syncDirectory(path.toAbsolutePath().getParent());
    }

    public static void syncDirectory(Path path) throws IOException {
        // Windows cannot open directory channels; flushing the renamed file also flushes its NTFS metadata.
        if (Utilities.isWindows()) return;
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    public static void copyFile(File origin, File target) throws IOException {
        if (!origin.exists()) {
            return;
        }

        try {
            Files.copy(origin, target);
        } catch (IOException e) {
            log.error("Copy file failed", e);
            throw new IOException("Failed to copy " + origin + " to " + target);
        }

    }

    // Copies the directory without the excluded files and directories.
    public static void copyDirectory(File source, File destination, Collection<File> excludedFiles) throws IOException {
        FileUtils.copyDirectory(source, destination, file -> !excludedFiles.contains(file));
    }

    public static File createNewFile(Path path) throws IOException {
        File file = path.toFile();
        if (!file.createNewFile()) {
            throw new IOException("There already exists a file with path: " + path);
        }
        return file;
    }

    public static void removeAndBackupFile(File dbDir, File storageFile, String fileName, String backupFolderName)
            throws IOException {
        File corruptedBackupDir = new File(Paths.get(dbDir.getAbsolutePath(), backupFolderName).toString());
        if (!corruptedBackupDir.exists() && !corruptedBackupDir.mkdir()) {
            log.warn("make dir failed");
        }

        File corruptedFile = new File(corruptedBackupDir, fileName);
        if (storageFile.exists()) {
            // Keep the first backup at its original path for existing recovery tools.
            try {
                java.nio.file.Files.move(storageFile.toPath(), corruptedFile.toPath());
            } catch (FileAlreadyExistsException e) {
                File additionalBackup = new File(corruptedBackupDir, fileName + "." + UUID.randomUUID());
                java.nio.file.Files.move(storageFile.toPath(), additionalBackup.toPath());
            }
        }
    }

    public static boolean doesFileContainKeyword(File file, String keyword) throws FileNotFoundException {
        Scanner s = new Scanner(file);
        while (s.hasNextLine()) {
            if (s.nextLine().contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
