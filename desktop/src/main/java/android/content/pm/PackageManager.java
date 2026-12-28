package android.content.pm;

/** There are no installed Android packages to ask about, only this app. */
public class PackageManager {
    public static class NameNotFoundException extends Exception {
        public NameNotFoundException() {}

        public NameNotFoundException(String name) {
            super(name);
        }
    }

    public static final int PERMISSION_GRANTED = 0;
    public static final int PERMISSION_DENIED = -1;

    public PackageInfo getPackageInfo(String name, int flags) throws NameNotFoundException {
        if (!name.equals("dev.lelonio.square")) throw new NameNotFoundException(name);
        return new PackageInfo();
    }

    public boolean hasSystemFeature(String feature) {
        return false;
    }
}
