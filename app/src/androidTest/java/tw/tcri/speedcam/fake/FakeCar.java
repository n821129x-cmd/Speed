package tw.tcri.speedcam.fake;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;

/** 測試用的車機連線狀態。獨立行程執行，不能用 Kotlin 函式庫，所以用 Java 寫 */
public class FakeCar extends ContentProvider {
    private static volatile int state = 0;

    @Override public boolean onCreate() { return true; }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
        MatrixCursor c = new MatrixCursor(new String[]{"CarConnectionState"});
        c.addRow(new Object[]{state});
        return c;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        state = Integer.parseInt(arg);
        Bundle b = new Bundle();
        b.putInt("state", state);
        return b;
    }

    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
