package dev.uribridge;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;

/** Reclaims expired copies even when no activity or picker is open. */
public final class CleanupJob extends JobService {
    private final Handler main = new Handler(Looper.getMainLooper());
    private CancellationSignal active;

    @Override public boolean onStartJob(JobParameters params) {
        CancellationSignal stop = new CancellationSignal();
        active = stop;
        new Thread(() -> {
            try { new FileStore(this).list(stop); }
            finally {
                main.post(() -> {
                    if (active != stop) return;
                    active = null;
                    jobFinished(params, false);
                });
            }
        }, "file-bridge-cleanup").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (active != null) active.cancel();
        active = null;
        return false;
    }
}
