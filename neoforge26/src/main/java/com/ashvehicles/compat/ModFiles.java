package com.ashvehicles.compat;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;

import net.neoforged.neoforgespi.locating.IModFile;

/** 1.21.1's {@code IModFile.findResource}: a folder inside the mod, as a path that can be listed. */
public final class ModFiles {
    public static Path find(IModFile file, String resource) throws IOException {
        for (Path root : file.getContents().getContentRoots()) {
            // shortcut: a jar is opened once per call and stays open; cache it if this is ever called often.
            Path base = Files.isDirectory(root) ? root : FileSystems.newFileSystem(root).getPath("/");
            Path path = base.resolve(resource);

            if (Files.isDirectory(path)) {
                return path;
            }
        }

        return Path.of("/nonexistent-ashvehicles");
    }

    private ModFiles() {
    }
}
