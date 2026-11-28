package com.droiddeck.launcher.audio;

import android.os.Process;
import android.util.Log;

import com.droiddeck.launcher.core.FileUtils;
import com.droiddeck.launcher.core.SessionPart;
import com.droiddeck.launcher.core.HostProcess;

import java.io.File;
import java.util.ArrayList;

public class DirectAudioRelayComponent extends SessionPart {
    private static final String TAG = "DirectAudioRelay";
    public static final String BINARY = "libdirectaudiorelay.so";

    private final File socketPath;
    private File logFile;
    private final File micFifoPath;
    private volatile int pid = -1;
    private final Object micLock = new Object();
    private boolean micHot;
    private final File micControl;
    public java.util.function.Consumer<Boolean> onMicEnabled;
    // LIFE-3: supervise the relay helper so a mid-session crash is restarted (with backoff) and
    // the microphone wait is released, instead of silently losing audio/mic for the rest of the session.
    private volatile long generation;
    private volatile int fastFailures;
    private volatile long lastLaunchMs;
    private final java.util.concurrent.ScheduledExecutorService restarter =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "da-relay-restart");
                t.setDaemon(true);
                return t;
            });

    public DirectAudioRelayComponent(File socketPath, File micFifoPath) {
        this.socketPath = socketPath;
        this.micFifoPath = micFifoPath;
        this.micControl = micFifoPath == null ? null : new File(micFifoPath.getParentFile(), "mic-enabled");
    }

    public void setLogFile(File file) {
        this.logFile = file;
    }

    @Override
    public void start() {
        stop();
        synchronized (micLock) {
            micHot = false;
        }
        File binary = new File(app().getApplicationInfo().nativeLibraryDir, BINARY);
        if (!binary.isFile()) {
            Log.w(TAG, "helper missing at " + binary + "; DirectAudio will report itself unavailable");
            return;
        }
        File parent = socketPath.getParentFile();
        if (parent != null) {
            parent.mkdirs();
        }
        socketPath.delete();

        if (micFifoPath != null) {
            long deadline = System.currentTimeMillis() + 3000L;
            while (!micFifoPath.exists() && System.currentTimeMillis() < deadline) {
                try {
                    Thread.sleep(50L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            Log.i(TAG, micFifoPath.exists() ? "microphone pipe made by the daemon; starting helper"
                    : "daemon did not make the microphone pipe in 3 s; helper will make it");
        }

        StringBuilder command = new StringBuilder(binary.getAbsolutePath());
        command.append(" --socket ").append(socketPath.getAbsolutePath());
        command.append(" --log");
        final boolean withMic = micFifoPath != null && setMicEnabled(true);
        if (withMic) {
            command.append(" --mic-fifo ").append(micFifoPath.getAbsolutePath());
            command.append(" --mic-control ").append(micControl.getAbsolutePath());
        } else if (micFifoPath != null) {
            Log.w(TAG, "microphone control unavailable; starting with capture disabled");
            command.append(" --mic-control /dev/null");
        }
        ArrayList<String> env = new ArrayList<>();
        env.add("HOME=" + app().getFilesDir());
        java.io.PrintWriter out = null;
        if (logFile != null) {
            try {
                out = new java.io.PrintWriter(new java.io.FileWriter(logFile, true));
                out.println("== DirectAudio relay helper starting"
                        + (withMic ? " with the microphone" : " (no microphone)"));
                out.flush();
            } catch (Exception e) {
                Log.w(TAG, "could not open " + logFile, e);
            }
        }
        final java.io.PrintWriter log = out;
        final long gen = generation;
        lastLaunchMs = android.os.SystemClock.elapsedRealtime();
        pid = HostProcess.start(command.toString(), env.toArray(new String[0]),
                app().getFilesDir(),
                status -> {
                    if (gen != generation) return;   // a newer start (or stop) owns the helper now
                    pid = -1;   // A05: the helper is gone; a later stop() must not kill a reused pid
                    Log.w(TAG, "relay helper exited: " + status);
                    if (log != null) synchronized (log) { log.println("== relay helper exited: " + status); log.flush(); }
                    synchronized (micLock) { micHot = false; micLock.notifyAll(); }   // release awaitMicReleased()
                    try {
                        com.droiddeck.launcher.session.SessionEvents.INSTANCE.record("audio.relay_exited",
                                java.util.Collections.singletonMap("status", (Object) status), null);
                    } catch (Throwable ignored) { }
                    long ranMs = android.os.SystemClock.elapsedRealtime() - lastLaunchMs;
                    fastFailures = ranMs < 5000L ? fastFailures + 1 : 0;
                    if (fastFailures > 5) {
                        Log.e(TAG, "relay helper failed repeatedly; giving up");
                        return;
                    }
                    long delay = Math.min(250L << fastFailures, 8000L);
                    // A05: a restart queued before the session stopped must not respawn an orphan helper.
                    try { restarter.schedule(() -> { if (gen == generation) start(); }, delay, java.util.concurrent.TimeUnit.MILLISECONDS); }
                    catch (java.util.concurrent.RejectedExecutionException ignored) { }
                },
                line -> {
                    Log.i(TAG, line);
                    if (withMic) trackMic(line);
                    if (log != null) synchronized (log) { log.println(line); log.flush(); }
                },
                null,
                // RES-1: close this launch's log writer when its output stream ends.
                () -> { if (log != null) synchronized (log) { log.close(); } });
        Log.i(TAG, "started pid=" + pid + " socket=" + socketPath
                + (withMic ? " mic=" + micFifoPath : " (no microphone)"));
    }

    public synchronized boolean setMicEnabled(boolean enabled) {
        if (micControl == null) return false;
        File next = new File(micControl.getPath() + ".new");
        return FileUtils.writeString(next, enabled ? "1" : "0") && next.renameTo(micControl);
    }

    private void trackMic(String line) {
        if (line.startsWith("DA-Relay: mic enabled=") && onMicEnabled != null) {
            onMicEnabled.accept(line.equals("DA-Relay: mic enabled=1"));
        }
        boolean start = line.startsWith("DA-Relay: mic start ");
        if (!start && !line.startsWith("DA-Relay: mic stop ")) return;
        synchronized (micLock) {
            micHot = start;
            micLock.notifyAll();
        }
    }

    public boolean awaitMicReleased(long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (micLock) {
            while (micHot) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) return false;
                try {
                    micLock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

    @Override
    public void stop() {
        generation++;   // cancel supervision before killing, so the exit callback won't respawn
        if (pid != -1) {
            Process.killProcess(pid);
            pid = -1;
        }
        synchronized (micLock) {   // don't leave awaitMicReleased() blocked after a stop
            micHot = false;
            micLock.notifyAll();
        }
    }

    @Override
    public int suspendPid() {
        return pid;
    }
}
