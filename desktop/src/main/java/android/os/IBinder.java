package android.os;

/** Android passes objects between processes through these; here there is one process. */
public interface IBinder {
    default boolean transact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        return false;
    }

    static int getSuggestedMaxIpcSizeBytes() {
        return 65536;
    }
}
