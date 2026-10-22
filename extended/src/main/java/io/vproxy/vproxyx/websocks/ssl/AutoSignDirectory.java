package io.vproxy.vproxyx.websocks.ssl;

import io.vproxy.base.util.LogType;
import io.vproxy.base.util.Logger;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;

public final class AutoSignDirectory {
    private AutoSignDirectory() {
    }

    /** Delete a directory created for this run. walkFileTree does not follow symbolic links. */
    public static void clean(Path directory) {
        try {
            Files.walkFileTree(directory, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                    if (error != null) throw error;
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            Logger.error(LogType.FILE_ERROR, "cleaning auto-sign directory " + directory + " failed", e);
        }
    }
}
