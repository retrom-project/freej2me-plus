package org.recompile.mobile;

import java.util.ArrayList;
import java.util.List;
import java.util.Vector;

import javax.microedition.media.Control;
import javax.microedition.media.Player;
import javax.microedition.media.PlayerListener;
import javax.microedition.media.TimeBase;
import javax.microedition.media.control.VolumeControl;
import javax.microedition.media.control.ToneControl;

/** Lightweight MIDP player that avoids loading desktop Java Sound on miniJVM. */
public final class MiniJvmPlatformPlayer implements Player {
    private static final Object WATCHER_LOCK = new Object();
    private static final List<MiniJvmPlatformPlayer> WATCHED_PLAYERS = new ArrayList<MiniJvmPlatformPlayer>();
    private static boolean watcherStarted = false;

    private MiniJvmAudioBackend.Handle handle;
    private int loopCount = 1;
    private final ToneControl toneControl = new ToneControl() {
        public void setSequence(byte[] sequence) { replaceTone(sequence); }
    };
    private final Vector<PlayerListener> listeners = new Vector<PlayerListener>();
    private final MiniJvmVolumeControl volumeControl = new MiniJvmVolumeControl();
    private final String contentType;
    private int state = Player.UNREALIZED;

    public MiniJvmPlatformPlayer(byte[] data, String contentType) throws Exception {
        if (MobilePlatform.miniJvmAudioBackend == null) {
            throw new IllegalStateException("miniJVM audio backend is not installed");
        }
        this.contentType = contentType == null ? "" : contentType;
        handle = MobilePlatform.miniJvmAudioBackend.create(data);
    }

    public synchronized void addPlayerListener(PlayerListener listener) {
        requireOpen();
        if (listener != null && !listeners.contains(listener)) {
            listeners.addElement(listener);
            if (state == Player.STARTED && loopCount >= 0) {
                registerWatcher(this);
            }
        }
    }

    public synchronized void close() {
        if (state == Player.CLOSED) return;
        unregisterWatcher(this);
        handle.close();
        state = Player.CLOSED;
        notifyListeners(PlayerListener.CLOSED, null);
        listeners.removeAllElements();
    }

    public synchronized void deallocate() {
        requireOpen();
        syncPlaybackState();
        if (state == Player.STARTED) {
            unregisterWatcher(this);
            handle.stop();
        }
        if (state >= Player.PREFETCHED) state = Player.REALIZED;
    }

    public synchronized String getContentType() {
        if (state == Player.UNREALIZED || state == Player.CLOSED) {
            throw new IllegalStateException("Player is not realized");
        }
        return contentType;
    }

    public synchronized long getDuration() {
        requireOpen();
        return state >= Player.PREFETCHED ? handle.getDuration() : Player.TIME_UNKNOWN;
    }

    public synchronized long getMediaTime() {
        requireOpen();
        syncPlaybackState();
        return state >= Player.PREFETCHED ? handle.getMediaTime() : Player.TIME_UNKNOWN;
    }

    public TimeBase getTimeBase() { return null; }
    public synchronized int getState() {
        syncPlaybackState();
        return state;
    }

    public synchronized void prefetch() {
        requireOpen();
        if (state == Player.UNREALIZED) realize();
        if (state == Player.REALIZED) state = Player.PREFETCHED;
    }

    public synchronized void realize() {
        requireOpen();
        if (state == Player.UNREALIZED) state = Player.REALIZED;
    }

    public synchronized void removePlayerListener(PlayerListener listener) {
        requireOpen();
        listeners.removeElement(listener);
        if (listeners.isEmpty()) unregisterWatcher(this);
    }

    public synchronized void setLoopCount(int count) {
        requireOpen();
        syncPlaybackState();
        if (count == 0 || state == Player.STARTED) throw new IllegalStateException("Invalid loop count state");
        handle.setLoopCount(count);
        loopCount = count;
    }

    public synchronized long setMediaTime(long now) {
        requireOpen();
        syncPlaybackState();
        if (state == Player.UNREALIZED) throw new IllegalStateException("Player is not realized");
        return handle.setMediaTime(now);
    }

    public void setTimeBase(TimeBase master) { }

    public synchronized void start() {
        requireOpen();
        syncPlaybackState();
        if (state == Player.UNREALIZED) realize();
        if (state == Player.REALIZED) prefetch();
        if (state == Player.PREFETCHED) {
            handle.start();
            state = Player.STARTED;
            if (loopCount >= 0 && !listeners.isEmpty()) {
                registerWatcher(this);
            }
            notifyListeners(PlayerListener.STARTED, Long.valueOf(handle.getMediaTime()));
        }
    }

    public synchronized void stop() {
        requireOpen();
        syncPlaybackState();
        if (state == Player.STARTED) {
            unregisterWatcher(this);
            handle.stop();
            state = Player.PREFETCHED;
            notifyListeners(PlayerListener.STOPPED, Long.valueOf(handle.getMediaTime()));
        }
    }

    public Control getControl(String controlType) {
        if (controlType == null) return null;
        if (controlType.endsWith("VolumeControl")) return volumeControl;
        if (controlType.endsWith("ToneControl") && contentType.toLowerCase().contains("tone")) return toneControl;
        return null;
    }

    public Control[] getControls() {
        return contentType.toLowerCase().contains("tone") ? new Control[] {volumeControl, toneControl} : new Control[] {volumeControl};
    }

    private synchronized void replaceTone(byte[] sequence) {
        requireOpen();
        syncPlaybackState();
        if (state == Player.PREFETCHED || state == Player.STARTED) throw new IllegalStateException("Tone player is prefetched");
        byte[] midi = MiniJvmToneSequence.toMidi(sequence);
        try {
            MiniJvmAudioBackend.Handle replacement = MobilePlatform.miniJvmAudioBackend.create(midi);
            replacement.setLoopCount(loopCount);
            replacement.setVolume(volumeControl.isMuted() ? 0 : volumeControl.getLevel());
            handle.close();
            handle = replacement;
        } catch (Exception error) { throw new IllegalArgumentException("Cannot replace tone: " + error); }
    }

    private void syncPlaybackState() {
        if (state != Player.STARTED) return;
        if (handle.isRunning()) return;
        state = Player.PREFETCHED;
        unregisterWatcher(this);
        notifyListeners(PlayerListener.END_OF_MEDIA, Long.valueOf(handle.getMediaTime()));
    }

    private void pollEndOfMedia() {
        PlayerListener[] snapshot = null;
        Long mediaTime = null;
        synchronized (this) {
            if (state != Player.STARTED || handle.isRunning()) return;
            state = Player.PREFETCHED;
            unregisterWatcher(this);
            mediaTime = Long.valueOf(handle.getMediaTime());
            if (!listeners.isEmpty()) {
                snapshot = new PlayerListener[listeners.size()];
                listeners.copyInto(snapshot);
            }
        }
        if (snapshot != null) {
            for (int i = 0; i < snapshot.length; i++) {
                try { snapshot[i].playerUpdate(this, PlayerListener.END_OF_MEDIA, mediaTime); }
                catch (Throwable ignored) { }
            }
        }
    }

    private static void registerWatcher(MiniJvmPlatformPlayer player) {
        synchronized (WATCHER_LOCK) {
            if (!WATCHED_PLAYERS.contains(player)) {
                WATCHED_PLAYERS.add(player);
            }
            if (!watcherStarted) {
                Thread thread = new Thread(new Runnable() {
                    public void run() { watchEndOfMediaLoop(); }
                }, "j2me-audio-eom");
                try { thread.setDaemon(true); } catch (Throwable ignored) { }
                thread.start();
                watcherStarted = true;
            }
            WATCHER_LOCK.notifyAll();
        }
    }

    private static void unregisterWatcher(MiniJvmPlatformPlayer player) {
        synchronized (WATCHER_LOCK) {
            WATCHED_PLAYERS.remove(player);
        }
    }

    private static void watchEndOfMediaLoop() {
        while (true) {
            MiniJvmPlatformPlayer[] snapshot;
            synchronized (WATCHER_LOCK) {
                while (WATCHED_PLAYERS.isEmpty()) {
                    try { WATCHER_LOCK.wait(); }
                    catch (InterruptedException ignored) { return; }
                }
                snapshot = WATCHED_PLAYERS.toArray(new MiniJvmPlatformPlayer[WATCHED_PLAYERS.size()]);
            }
            for (int i = 0; i < snapshot.length; i++) {
                try {
                    snapshot[i].pollEndOfMedia();
                } catch (Throwable ignored) { }
            }
            try { Thread.sleep(50L); }
            catch (InterruptedException ignored) { return; }
        }
    }

    private void requireOpen() {
        if (state == Player.CLOSED) throw new IllegalStateException("Player is closed");
    }

    private void notifyListeners(String event, Object value) {
        PlayerListener[] snapshot = new PlayerListener[listeners.size()];
        listeners.copyInto(snapshot);
        for (int index = 0; index < snapshot.length; index++) {
            try { snapshot[index].playerUpdate(this, event, value); }
            catch (Throwable ignored) { }
        }
    }

    private final class MiniJvmVolumeControl implements VolumeControl {
        private int level = 100;
        private boolean muted;

        public int getLevel() { return level; }
        public boolean isMuted() { return muted; }

        public int setLevel(int value) {
            level = Math.max(0, Math.min(100, value));
            handle.setVolume(muted ? 0 : level);
            notifyListeners(PlayerListener.VOLUME_CHANGED, this);
            return level;
        }

        public void setMute(boolean value) {
            muted = value;
            handle.setVolume(muted ? 0 : level);
            notifyListeners(PlayerListener.VOLUME_CHANGED, this);
        }
    }
}
