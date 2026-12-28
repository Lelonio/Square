package android.os;

import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/** Runs work and messages on the window's thread. */
public class Handler {
    public interface Callback {
        boolean handleMessage(Message message);
    }

    /** One thing waiting: a message, or a plain piece of work. */
    private static final class Waiting {
        Runnable work;
        Message message;
        Timer timer;
        boolean cancelled;
    }

    private final Looper looper;
    private final Callback callback;
    private final List<Waiting> waiting = new ArrayList<>();

    public Handler(Looper looper) {
        this(looper, null);
    }

    public Handler(Looper looper, Callback callback) {
        this.looper = looper;
        this.callback = callback;
    }

    public final Looper getLooper() {
        return looper;
    }

    public void handleMessage(Message message) {}

    private boolean schedule(Runnable work, Message message, long delayMillis) {
        Waiting entry = new Waiting();
        entry.work = work;
        entry.message = message;
        synchronized (waiting) {
            waiting.add(entry);
        }
        Runnable run = () -> {
            synchronized (waiting) {
                if (entry.cancelled) return;
                waiting.remove(entry);
            }
            if (entry.work != null) {
                entry.work.run();
            } else if (callback == null || !callback.handleMessage(entry.message)) {
                handleMessage(entry.message);
            }
        };
        if (delayMillis <= 0) {
            SwingUtilities.invokeLater(run);
        } else {
            entry.timer = new Timer((int) Math.min(delayMillis, Integer.MAX_VALUE), event -> run.run());
            entry.timer.setRepeats(false);
            entry.timer.start();
        }
        return true;
    }

    private interface Match {
        boolean test(Waiting entry);
    }

    private void cancel(Match match) {
        synchronized (waiting) {
            waiting.removeIf(entry -> {
                if (!match.test(entry)) return false;
                entry.cancelled = true;
                if (entry.timer != null) entry.timer.stop();
                return true;
            });
        }
    }

    public final boolean post(Runnable work) {
        return schedule(work, null, 0);
    }

    public final boolean postAtFrontOfQueue(Runnable work) {
        return schedule(work, null, 0);
    }

    public final boolean postDelayed(Runnable work, long delayMillis) {
        return schedule(work, null, delayMillis);
    }

    public final void removeCallbacks(Runnable work) {
        cancel(entry -> entry.work == work);
    }

    public final void removeCallbacksAndMessages(Object token) {
        cancel(entry -> token == null || (entry.message != null && entry.message.obj == token));
    }

    public final Message obtainMessage(int what) {
        return obtainMessage(what, 0, 0, null);
    }

    public final Message obtainMessage(int what, Object obj) {
        return obtainMessage(what, 0, 0, obj);
    }

    public final Message obtainMessage(int what, int arg1, int arg2) {
        return obtainMessage(what, arg1, arg2, null);
    }

    public final Message obtainMessage(int what, int arg1, int arg2, Object obj) {
        Message message = new Message();
        message.what = what;
        message.arg1 = arg1;
        message.arg2 = arg2;
        message.obj = obj;
        message.target = this;
        return message;
    }

    public final boolean sendMessage(Message message) {
        return schedule(null, message, 0);
    }

    public final boolean sendMessageAtFrontOfQueue(Message message) {
        return schedule(null, message, 0);
    }

    public final boolean sendEmptyMessage(int what) {
        return sendMessage(obtainMessage(what));
    }

    public final boolean sendEmptyMessageDelayed(int what, long delayMillis) {
        return schedule(null, obtainMessage(what), delayMillis);
    }

    public final boolean sendEmptyMessageAtTime(int what, long uptimeMillis) {
        return sendEmptyMessageDelayed(what, uptimeMillis - SystemClock.uptimeMillis());
    }

    public final void removeMessages(int what) {
        cancel(entry -> entry.message != null && entry.message.what == what);
    }

    public final boolean hasMessages(int what) {
        synchronized (waiting) {
            return waiting.stream().anyMatch(entry -> entry.message != null && entry.message.what == what);
        }
    }
}
