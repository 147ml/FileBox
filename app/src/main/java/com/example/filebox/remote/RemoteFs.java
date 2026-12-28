package com.example.filebox.remote;

import java.io.File;
import java.util.List;

/** 远程文件系统统一接口。所有方法非线程安全，由调用方串行调用。 */
public interface RemoteFs {
    List<RemoteEntry> list(String path) throws RemoteException;

    void mkdir(String path) throws RemoteException;

    void delete(String path, boolean isDir) throws RemoteException;

    void rename(String from, String to) throws RemoteException;

    void download(String path, File localOut, ProgressListener listener) throws RemoteException;

    void upload(File localIn, String path, ProgressListener listener) throws RemoteException;

    void close();

    /** 进度回调：total &lt;= 0 表示总大小未知；回调线程不保证是主线程。 */
    interface ProgressListener {
        void onProgress(long done, long total);
    }

    /**
     * 兼容别名：RemoteFs.RemoteException 是顶层 RemoteException 的子类，
     * 因此调用方 catch 顶层 com.example.filebox.remote.RemoteException 或 RemoteFs.RemoteException 都能捕获。
     */
    class RemoteException extends com.example.filebox.remote.RemoteException {
        private static final long serialVersionUID = 1L;

        public RemoteException(String message) {
            super(message);
        }

        public RemoteException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
