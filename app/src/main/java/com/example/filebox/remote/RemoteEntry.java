package com.example.filebox.remote;

/** 远程目录列表条目。 */
public class RemoteEntry {
    public final String name;
    public final String path;
    public final boolean isDir;
    public final long size;
    public final long mtime;

    public RemoteEntry(String name, String path, boolean isDir, long size, long mtime) {
        this.name = name == null ? "" : name;
        this.path = path == null ? "" : path;
        this.isDir = isDir;
        this.size = size;
        this.mtime = mtime;
    }

    public String getName() {
        return name;
    }

    public String getPath() {
        return path;
    }

    public boolean isDir() {
        return isDir;
    }

    public long getSize() {
        return size;
    }

    public long getMtime() {
        return mtime;
    }

    @Override
    public String toString() {
        return "RemoteEntry{name='" + name + "', path='" + path + "', isDir=" + isDir
                + ", size=" + size + ", mtime=" + mtime + '}';
    }
}
