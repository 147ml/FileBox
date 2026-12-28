package com.example.filebox.remote;

/**
 * 远程操作异常：getMessage() 始终是用户可读的中文提示，不含堆栈/原始技术信息。
 * cause 仅用于内部排查，UI 不应展示。
 */
public class RemoteException extends Exception {
    private static final long serialVersionUID = 1L;

    public RemoteException(String message) {
        super(normalize(message));
    }

    public RemoteException(String message, Throwable cause) {
        super(normalize(message), cause);
    }

    private static String normalize(String message) {
        if (message == null || message.trim().isEmpty()) return "操作失败";
        return message;
    }
}
