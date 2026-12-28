package android.os;

import javax.swing.SwingUtilities;

/** The one looper there is: the window's own thread. */
public final class Looper {
    private static final Looper MAIN = new Looper();
    private static volatile Thread thread;

    private Looper() {}

    public static Looper getMainLooper() {
        return MAIN;
    }

    public static Looper myLooper() {
        return SwingUtilities.isEventDispatchThread() ? MAIN : null;
    }

    public Thread getThread() {
        if (SwingUtilities.isEventDispatchThread()) return thread = Thread.currentThread();
        if (thread == null) {
            try {
                SwingUtilities.invokeAndWait(() -> thread = Thread.currentThread());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return thread;
    }
}
