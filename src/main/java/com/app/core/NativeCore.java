package com.app.core;

import com.app.Config;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * JNI-мост к нативному C++ ядру симуляции (logiccore.dll / liblogiccore.so).
 * Библиотека лежит ресурсом в jar и извлекается в data/native при первом запуске.
 * Если библиотека недоступна — SimulationEngine прозрачно использует Java-ядро.
 */
final class NativeCore {
    private static final boolean LOADED;
    private static final String LOAD_ERROR;

    static {
        boolean ok = false;
        String err = "";
        try {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
            boolean x64 = arch.contains("amd64") || arch.contains("x86_64");
            String resource = null;
            String devRelative = null;
            String extension = null;
            if (os.contains("win") && x64) {
                resource = "/native/windows-x64/logiccore.dll";
                devRelative = "src/main/resources/native/windows-x64/logiccore.dll";
                extension = ".dll";
            } else if (os.contains("linux") && x64) {
                resource = "/native/linux-x64/liblogiccore.so";
                devRelative = "src/main/resources/native/linux-x64/liblogiccore.so";
                extension = ".so";
            }
            if (resource == null) {
                err = "native core is not available for " + os + "/" + arch;
            } else {
                byte[] bytes = readResource(resource);
                if (bytes == null) {
                    Path dev = Config.getBaseDir().resolve(devRelative);
                    if (Files.exists(dev)) bytes = Files.readAllBytes(dev);
                }
                if (bytes == null) {
                    err = "native resource not found in classpath: " + resource;
                } else {
                    Path dir;
                    try {
                        dir = Config.getDataDir().resolve("native");
                        Files.createDirectories(dir);
                        if (!Files.isWritable(dir)) throw new java.io.IOException("not writable");
                    } catch (Exception ex) {
                        dir = java.nio.file.Paths.get(System.getProperty("java.io.tmpdir", "."), "logica-sandbox-native");
                        Files.createDirectories(dir);
                    }
                    long hash = 1125899906842597L;
                    for (byte b : bytes) hash = 31L * hash + (b & 0xFF);
                    String name = "logiccore-" + Integer.toHexString((int) (hash ^ (hash >>> 32))) + extension;
                    Path lib = dir.resolve(name);
                    if (!Files.exists(lib) || Files.size(lib) != bytes.length) {
                        Path tmp = dir.resolve(name + ".tmp");
                        Files.write(tmp, bytes);
                        try {
                            Files.move(tmp, lib, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                        } catch (Exception ex) {
                            Files.move(tmp, lib, StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                    System.load(lib.toAbsolutePath().toString());
                    ok = true;
                }
            }
        } catch (Throwable t) {
            err = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        LOADED = ok;
        LOAD_ERROR = err;
    }

    private NativeCore() {
    }

    private static byte[] readResource(String path) {
        try (InputStream in = NativeCore.class.getResourceAsStream(path)) {
            if (in == null) return null;
            return in.readAllBytes();
        } catch (Exception e) {
            return null;
        }
    }

    static boolean isAvailable() {
        return LOADED && !Boolean.getBoolean("logiccore.disable");
    }

    static String loadError() {
        return LOAD_ERROR;
    }

    static native long create(int size, int layers,
                              int[] types, int[] dirs, boolean[] signals, boolean[] states,
                              int speed, boolean unlimited,
                              int circuitCount, int[] circuitMeta, int[] circuitCells, int[] circuitPorts,
                              long[] circuitFastTables);

    static native void destroy(long handle);

    static native void rebuild(long handle,
                               int[] types, int[] dirs, boolean[] signals, boolean[] states,
                               int circuitCount, int[] circuitMeta, int[] circuitCells, int[] circuitPorts,
                               long[] circuitFastTables);

    static native void cellChanged(long handle, int layer, int x, int y,
                                   int type, int dir, boolean sig, boolean state);

    static native void start(long handle);
    static native void pause(long handle);
    static native void stop(long handle);
    static native void setUnlimited(long handle, boolean unlimited);
    static native void setSpeed(long handle, int speed);
    static native void step(long handle);

    static native int getActualTps(long handle);
    static native long getPublishedTicks(long handle);
    static native int getActiveCells(long handle);
    static native long getSignalRevision(long handle);
    static native int getCircuitSignalVersion(long handle, int instanceId);
    static native int syncCircuitSignals(long handle, int instanceId, boolean[] out);
    static native void syncWorld(long handle, boolean[] signals, boolean[] states);
}
