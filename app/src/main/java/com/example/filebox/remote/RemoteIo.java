package com.example.filebox.remote;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** 流复制 + 进度回调（每 64KB 左右一次，结束时保证回调到最终值）。 */
final class RemoteIo {
    static final int BUFFER_SIZE = 64 * 1024;

    private RemoteIo() {
    }

    static long copy(InputStream in, OutputStream out, long total,
                     RemoteFs.ProgressListener listener) throws IOException {
        byte[] buf = new byte[BUFFER_SIZE];
        long done = 0;
        long last = 0;
        boolean reported = false;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (n == 0) continue;
            out.write(buf, 0, n);
            done += n;
            if (listener != null && done - last >= BUFFER_SIZE) {
                last = done;
                reported = true;
                listener.onProgress(done, total);
            }
        }
        if (listener != null && (!reported || last != done)) {
            listener.onProgress(done, total);
        }
        return done;
    }
}
